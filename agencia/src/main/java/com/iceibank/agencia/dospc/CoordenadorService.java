package com.iceibank.agencia.dospc;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.config.ConfigAgencias;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.nuvem.EventosNuvem;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.service.OperacoesContaService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class CoordenadorService {

    private static final long TIMEOUT_MS = 2_000L;
    private static final long INTERVALO_REENTREGA_MS = 3_000L;

    private final int idAgencia;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final EstadoDuravel estado;
    private final OperacoesContaService operacoes;
    private final RestTemplate restTemplateInterno;
    private final EventosNuvem eventosNuvem;

    private final AtomicBoolean reentregando = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "2pc-reentrega");
        t.setDaemon(true);
        return t;
    });

    public CoordenadorService(
            int idAgencia,
            RelogioVetorial relogio,
            RegistroEventos registro,
            EstadoDuravel estado,
            OperacoesContaService operacoes,
            RestTemplate restTemplateInterno,
            EventosNuvem eventosNuvem
    ) {
        this.idAgencia = idAgencia;
        this.relogio = relogio;
        this.registro = registro;
        this.estado = estado;
        this.operacoes = operacoes;
        this.restTemplateInterno = restTemplateInterno;
        this.eventosNuvem = eventosNuvem;
    }

    @PostConstruct
    public void recuperar() throws IOException {
        synchronized (operacoes.monitor()) {
            boolean mudou = false;
            for (Coordenacao coord : estado.getCoordenacoes().values()) {
                if ("PREPARANDO".equals(coord.getEstado())) {
                    coord.setDecisao("ABORT");
                    coord.setEstado("DECIDIDA");
                    mudou = true;
                    registro.registrar("2PC_ABORTO_PRESUMIDO", relogio.eventoLocal(), Map.of("txId", coord.getTxId()));
                }
            }
            if (mudou) {
                estado.salvar();
            }
        }
        scheduler.scheduleWithFixedDelay(
                this::reentregarPendentes,
                INTERVALO_REENTREGA_MS,
                INTERVALO_REENTREGA_MS,
                TimeUnit.MILLISECONDS
        );
    }

    public Map<String, Object> coordenar(int idOrigem, int idDestino, double valor) throws IOException {
        return coordenar(null, idOrigem, idDestino, valor);
    }

    /**
     * @param txIdSolicitado txId escolhido pela agência de entrada (permite ao cliente consultar o
     *                       resultado se a resposta se perder); null gera um novo.
     */
    public Map<String, Object> coordenar(String txIdSolicitado, int idOrigem, int idDestino, double valor) throws IOException {
        String txId = txIdSolicitado == null ? UUID.randomUUID().toString() : txIdSolicitado;
        synchronized (operacoes.monitor()) {
            Coordenacao existente = estado.getCoordenacoes().get(txId);
            if (existente != null) {
                return resumo(existente);
            }
        }
        Coordenacao coord = new Coordenacao();
        coord.setTxId(txId);
        coord.setEstado("PREPARANDO");
        coord.setDecisao(null);
        List<ParticipanteCoord> participantes = new ArrayList<>();
        participantes.add(new ParticipanteCoord(
                ConfigAgencias.agenciaResponsavel(idOrigem),
                new Operacao("DEBITO", idOrigem, valor)
        ));
        participantes.add(new ParticipanteCoord(
                ConfigAgencias.agenciaResponsavel(idDestino),
                new Operacao("CREDITO", idDestino, valor)
        ));
        coord.setParticipantes(participantes);

        synchronized (operacoes.monitor()) {
            if (estado.getCoordenacoes().containsKey(txId)) {
                return resumo(estado.getCoordenacoes().get(txId));
            }
            estado.getCoordenacoes().put(txId, coord);
            estado.salvar();
            registro.registrar("2PC_INICIO", relogio.eventoLocal(), Map.of(
                    "txId", txId,
                    "idOrigem", idOrigem,
                    "idDestino", idDestino,
                    "valor", valor
            ));
        }

        List<CompletableFuture<Void>> votos = coord.getParticipantes().stream()
                .map(p -> CompletableFuture.runAsync(() -> pedirVoto(txId, p)))
                .toList();
        CompletableFuture.allOf(votos.toArray(CompletableFuture[]::new)).join();

        Falhas.falhar("coordenador-antes-de-decidir");

        // statusDe lê sob o mesmo monitor e salvar() desfaz a mudança se a gravação falhar:
        // nenhum participante enxerga uma decisão que ainda não está no disco.
        synchronized (operacoes.monitor()) {
            boolean todosSim = coord.getParticipantes().stream().allMatch(p -> "SIM".equals(p.getVoto()));
            coord.setDecisao(todosSim ? "COMMIT" : "ABORT");
            coord.setEstado("DECIDIDA");
            estado.salvar();
            registro.registrar("2PC_DECISAO_" + coord.getDecisao(), relogio.eventoLocal(), Map.of("txId", txId));
        }

        Falhas.falhar("coordenador-apos-decidir");
        eventosNuvem.publicarDecisao(coord);

        List<CompletableFuture<Void>> entregas = coord.getParticipantes().stream()
                .map(p -> CompletableFuture.runAsync(() -> entregarDecisao(txId, coord, p)))
                .toList();
        CompletableFuture.allOf(entregas.toArray(CompletableFuture[]::new)).join();
        concluirSeTudoConfirmado(coord);
        return resumo(coord);
    }

    private void pedirVoto(String txId, ParticipanteCoord p) {
        try {
            int[] vetorEnvio;
            synchronized (operacoes.monitor()) {
                vetorEnvio = relogio.aoEnviar();
                registro.registrar("2PC_PREPARAR_ENVIADO", vetorEnvio, Map.of(
                        "txId", txId,
                        "para", p.getAgencia(),
                        "operacao", Map.of(
                                "tipo", p.getOperacao().getTipo(),
                                "idConta", p.getOperacao().getIdConta(),
                                "valor", p.getOperacao().getValor()
                        )
                ));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("txId", txId);
            body.put("operacao", Map.of(
                    "tipo", p.getOperacao().getTipo(),
                    "idConta", p.getOperacao().getIdConta(),
                    "valor", p.getOperacao().getValor()
            ));
            body.put("coordenador", idAgencia);
            body.put("vetorEnvio", Arrays.stream(vetorEnvio).boxed().toList());

            @SuppressWarnings("unchecked")
            Map<String, Object> resp = restTemplateInterno.postForObject(
                    ConfigAgencias.agenciaPorId(p.getAgencia()).url() + "/2pc/preparar",
                    body,
                    Map.class
            );
            if (resp != null) {
                Object vetor = resp.get("vetorEnvio");
                if (vetor instanceof List<?> lista) {
                    synchronized (operacoes.monitor()) {
                        relogio.aoReceber(lista.stream().mapToInt(n -> ((Number) n).intValue()).toArray());
                    }
                }
                p.setVoto(String.valueOf(resp.get("voto")));
                Object motivo = resp.get("motivo");
                p.setMotivo(motivo == null ? null : String.valueOf(motivo));
            } else {
                p.setVoto("NAO");
                p.setMotivo("Agência não respondeu a tempo.");
            }
        } catch (Exception e) {
            p.setVoto("NAO");
            p.setMotivo("Agência não respondeu a tempo.");
            try {
                synchronized (operacoes.monitor()) {
                    registro.registrar("2PC_VOTO_TIMEOUT", relogio.eventoLocal(), Map.of(
                            "txId", txId,
                            "agencia", p.getAgencia()
                    ));
                }
            } catch (IOException ignored) {
                // melhor esforço
            }
        }
    }

    private void entregarDecisao(String txId, Coordenacao coord, ParticipanteCoord p) {
        if (p.isConfirmou()) {
            return;
        }
        try {
            int[] vetorEnvio;
            synchronized (operacoes.monitor()) {
                vetorEnvio = relogio.aoEnviar();
                registro.registrar("2PC_DECISAO_ENVIADA", vetorEnvio, Map.of(
                        "txId", txId,
                        "para", p.getAgencia(),
                        "decisao", coord.getDecisao()
                ));
            }
            String decisao;
            synchronized (operacoes.monitor()) {
                decisao = coord.getDecisao();
            }
            if (decisao == null) {
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("txId", txId);
            body.put("decisao", decisao);
            body.put("vetorEnvio", Arrays.stream(vetorEnvio).boxed().toList());
            @SuppressWarnings("unchecked")
            Map<String, Object> resp = restTemplateInterno.postForObject(
                    ConfigAgencias.agenciaPorId(p.getAgencia()).url() + "/2pc/decidir",
                    body,
                    Map.class
            );
            if (resp != null && resp.get("vetorEnvio") instanceof List<?> lista) {
                synchronized (operacoes.monitor()) {
                    relogio.aoReceber(lista.stream().mapToInt(n -> ((Number) n).intValue()).toArray());
                }
            }
            p.setConfirmou(true);
        } catch (RuntimeException | IOException e) {
            // participante fora do ar ou recusou: a reentrega periódica tenta de novo
        }
    }

    private void concluirSeTudoConfirmado(Coordenacao coord) {
        try {
            synchronized (operacoes.monitor()) {
                if ("DECIDIDA".equals(coord.getEstado())
                        && coord.getParticipantes().stream().allMatch(ParticipanteCoord::isConfirmou)) {
                    coord.setEstado("CONCLUIDA");
                    estado.salvar();
                    registro.registrar("2PC_CONCLUIDA", relogio.eventoLocal(), Map.of(
                            "txId", coord.getTxId(),
                            "decisao", coord.getDecisao()
                    ));
                }
            }
        } catch (IOException e) {
            System.err.println("[2PC] falha ao concluir: " + e.getMessage());
        }
    }

    private void reentregarPendentes() {
        if (!reentregando.compareAndSet(false, true)) {
            return;
        }
        try {
            List<Coordenacao> pendentes;
            synchronized (operacoes.monitor()) {
                pendentes = estado.getCoordenacoes().values().stream()
                        .filter(c -> "DECIDIDA".equals(c.getEstado()))
                        .toList();
            }
            for (Coordenacao coord : pendentes) {
                try {
                    List<CompletableFuture<Void>> entregas = coord.getParticipantes().stream()
                            .filter(p -> !p.isConfirmou())
                            .map(p -> CompletableFuture.runAsync(() -> entregarDecisao(coord.getTxId(), coord, p)))
                            .toList();
                    if (!entregas.isEmpty()) {
                        CompletableFuture.allOf(entregas.toArray(CompletableFuture[]::new)).join();
                    }
                    concluirSeTudoConfirmado(coord);
                } catch (RuntimeException e) {
                    System.err.println("[2PC] reentrega falhou para " + coord.getTxId() + ": " + e.getMessage());
                }
            }
        } finally {
            reentregando.set(false);
        }
    }

    public Map<String, Object> statusDe(String txId) {
        synchronized (operacoes.monitor()) {
            Coordenacao coord = estado.getCoordenacoes().get(txId);
            if (coord == null) {
                return Map.of("decisao", "ABORT", "observacao", "transação desconhecida (aborto presumido)");
            }
            if (coord.getDecisao() != null) {
                return Map.of("decisao", coord.getDecisao());
            }
            return Map.of("decisao", "EM_ANDAMENTO");
        }
    }

    /** Resumo de uma coordenação conhecida por esta agência, ou null se ela não a coordenou. */
    public Map<String, Object> consultar(String txId) {
        synchronized (operacoes.monitor()) {
            Coordenacao coord = estado.getCoordenacoes().get(txId);
            return coord == null ? null : resumo(coord);
        }
    }

    public Map<String, Object> resumo(Coordenacao coord) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("txId", coord.getTxId());
        r.put("resultado", coord.getDecisao() == null ? "EM_ANDAMENTO" : coord.getDecisao());
        r.put("motivos", coord.getParticipantes().stream()
                .filter(p -> !"SIM".equals(p.getVoto()))
                .map(ParticipanteCoord::getMotivo)
                .filter(m -> m != null && !m.isBlank())
                .toList());
        r.put("pendentesDeConfirmacao", coord.getParticipantes().stream()
                .filter(p -> !p.isConfirmou())
                .map(ParticipanteCoord::getAgencia)
                .toList());
        if ("COMMIT".equals(coord.getDecisao())) {
            r.put("mensagem", "Transferência concluída (2PC COMMIT).");
        } else if ("ABORT".equals(coord.getDecisao())) {
            r.put("erro", "Transferência abortada (2PC ABORT).");
        } else {
            r.put("mensagem", "Transferência ainda em andamento; consulte novamente pelo txId.");
        }
        return r;
    }

    @PreDestroy
    public void encerrar() {
        scheduler.shutdownNow();
    }
}
