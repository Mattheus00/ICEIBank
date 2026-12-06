package com.iceibank.agencia.dospc;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.config.ConfigAgencias;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.model.Conta;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.service.OperacoesContaService;
import com.iceibank.agencia.validacao.Entrada;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class ParticipanteService {

    private static final long TIMEOUT_MS = 2_000L;
    private static final long INTERVALO_RESOLUCAO_MS = 3_000L;
    private static final Set<String> TIPOS = Set.of("DEBITO", "CREDITO");
    private static final Set<String> DECISOES = Set.of("COMMIT", "ABORT");

    private final int idAgencia;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final EstadoDuravel estado;
    private final OperacoesContaService operacoes;
    private final RestTemplate restTemplateInterno;

    private final Set<String> avisouBloqueio = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean resolvendo = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "2pc-resolucao");
        t.setDaemon(true);
        return t;
    });

    public ParticipanteService(
            int idAgencia,
            RelogioVetorial relogio,
            RegistroEventos registro,
            EstadoDuravel estado,
            OperacoesContaService operacoes,
            RestTemplate restTemplateInterno
    ) {
        this.idAgencia = idAgencia;
        this.relogio = relogio;
        this.registro = registro;
        this.estado = estado;
        this.operacoes = operacoes;
        this.restTemplateInterno = restTemplateInterno;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void iniciarResolucao() {
        resolverEmDuvida();
        scheduler.scheduleWithFixedDelay(this::resolverEmDuvida, INTERVALO_RESOLUCAO_MS, INTERVALO_RESOLUCAO_MS, TimeUnit.MILLISECONDS);
    }

    public Map<String, Object> preparar(Map<String, Object> body) throws IOException {
        synchronized (operacoes.monitor()) {
            int[] vetorEnvio = lerVetor(body.get("vetorEnvio"));
            if (vetorEnvio != null) {
                relogio.aoReceber(vetorEnvio);
            }

            String txId = Entrada.txId(body.get("txId"));
            Operacao operacao = paraOperacao(Entrada.objeto(body.get("operacao"), "operacao"));
            int coordenador = Entrada.idAgencia(body.get("coordenador"), "coordenador");

            String chave = txId + ":" + operacao.getTipo();
            Participacao existente = estado.getParticipacoes().get(chave);
            if (existente != null) {
                Operacao original = existente.getOperacao();
                if (original.getIdConta() != operacao.getIdConta()
                        || Double.compare(original.getValor(), operacao.getValor()) != 0
                        || existente.getCoordenador() != coordenador) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Preparação repetida com dados diferentes da original para " + chave + ".");
                }
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("voto", "ABORTADO".equals(existente.getEstado()) ? "NAO" : "SIM");
                resp.put("vetorEnvio", Arrays.stream(relogio.aoEnviar()).boxed().toList());
                return resp;
            }

            Conta conta = estado.getContas().get(operacao.getIdConta());
            String motivo = null;
            if (conta == null) {
                motivo = "Conta não encontrada nesta agência.";
            } else if ("DEBITO".equals(operacao.getTipo()) && conta.getDisponivel() < operacao.getValor()) {
                motivo = "Saldo insuficiente.";
            }

            if (motivo != null) {
                Participacao p = new Participacao();
                p.setTxId(txId);
                p.setCoordenador(coordenador);
                p.setOperacao(operacao);
                p.setEstado("ABORTADO");
                p.setMotivo(motivo);
                estado.getParticipacoes().put(chave, p);
                estado.salvar();
                Map<String, Object> detalhes = new LinkedHashMap<>();
                detalhes.put("txId", txId);
                detalhes.put("idConta", operacao.getIdConta());
                detalhes.put("motivo", motivo);
                registro.registrar("2PC_VOTO_NAO", relogio.eventoLocal(), detalhes);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("voto", "NAO");
                resp.put("motivo", motivo);
                resp.put("vetorEnvio", Arrays.stream(relogio.aoEnviar()).boxed().toList());
                return resp;
            }

            if ("DEBITO".equals(operacao.getTipo())) {
                conta.setReservado(conta.getReservado() + operacao.getValor());
            }
            Participacao p = new Participacao();
            p.setTxId(txId);
            p.setCoordenador(coordenador);
            p.setOperacao(operacao);
            p.setEstado("PREPARADO");
            estado.getParticipacoes().put(chave, p);
            estado.salvar();
            Map<String, Object> detalhes = new LinkedHashMap<>();
            detalhes.put("txId", txId);
            detalhes.put("idConta", operacao.getIdConta());
            detalhes.put("operacao", Map.of(
                    "tipo", operacao.getTipo(),
                    "idConta", operacao.getIdConta(),
                    "valor", operacao.getValor()
            ));
            registro.registrar("2PC_VOTO_SIM", relogio.eventoLocal(), detalhes);
            Falhas.falhar("participante-apos-votar");

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("voto", "SIM");
            resp.put("vetorEnvio", Arrays.stream(relogio.aoEnviar()).boxed().toList());
            return resp;
        }
    }

    public Map<String, Object> decidir(Map<String, Object> body) throws IOException {
        synchronized (operacoes.monitor()) {
            int[] vetorEnvio = lerVetor(body.get("vetorEnvio"));
            if (vetorEnvio != null) {
                relogio.aoReceber(vetorEnvio);
            }

            String txId = Entrada.txId(body.get("txId"));
            String decisao = Entrada.umDe(body.get("decisao"), "decisao", DECISOES);

            List<Participacao> minhas = estado.getParticipacoes().values().stream()
                    .filter(x -> txId.equals(x.getTxId()))
                    .toList();

            if (minhas.isEmpty()) {
                if ("ABORT".equals(decisao)) {
                    return Map.of("ok", true, "vetorEnvio", Arrays.stream(relogio.aoEnviar()).boxed().toList());
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Transação desconhecida por este participante.");
            }

            Falhas.falhar("participante-antes-de-aplicar");

            for (Participacao p : minhas) {
                if (!"PREPARADO".equals(p.getEstado())) {
                    continue;
                }
                Conta conta = estado.getContas().get(p.getOperacao().getIdConta());
                String tipo = p.getOperacao().getTipo();
                double valor = p.getOperacao().getValor();
                if ("COMMIT".equals(decisao)) {
                    if ("DEBITO".equals(tipo)) {
                        conta.setSaldo(conta.getSaldo() - valor);
                        conta.setReservado(conta.getReservado() - valor);
                    } else {
                        conta.setSaldo(conta.getSaldo() + valor);
                    }
                    p.setEstado("COMMITADO");
                } else {
                    if ("DEBITO".equals(tipo)) {
                        conta.setReservado(conta.getReservado() - valor);
                    }
                    p.setEstado("ABORTADO");
                }
                Map<String, Object> detalhes = new LinkedHashMap<>();
                detalhes.put("txId", txId);
                detalhes.put("idConta", p.getOperacao().getIdConta());
                detalhes.put("tipo", tipo);
                detalhes.put("valor", valor);
                registro.registrar("2PC_" + decisao + "_APLICADO", relogio.eventoLocal(), detalhes);
            }
            estado.salvar();
            return Map.of("ok", true, "vetorEnvio", Arrays.stream(relogio.aoEnviar()).boxed().toList());
        }
    }

    private void resolverEmDuvida() {
        if (!resolvendo.compareAndSet(false, true)) {
            return;
        }
        try {
            List<Participacao> preparadas;
            synchronized (operacoes.monitor()) {
                preparadas = estado.getParticipacoes().values().stream()
                        .filter(p -> "PREPARADO".equals(p.getEstado()))
                        .toList();
            }
            for (Participacao p : preparadas) {
                ConfigAgencias.Agencia coord = ConfigAgencias.agenciaPorId(p.getCoordenador());
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> resp = restTemplateInterno.getForObject(
                            coord.url() + "/2pc/status/" + p.getTxId(),
                            Map.class
                    );
                    if (resp == null) {
                        continue;
                    }
                    String decisao = String.valueOf(resp.get("decisao"));
                    if ("COMMIT".equals(decisao) || "ABORT".equals(decisao)) {
                        synchronized (operacoes.monitor()) {
                            registro.registrar("2PC_RESOLVIDA_POR_CONSULTA", relogio.eventoLocal(), Map.of(
                                    "txId", p.getTxId(),
                                    "decisao", decisao
                            ));
                        }
                        decidir(Map.of("txId", p.getTxId(), "decisao", decisao));
                        avisouBloqueio.remove(p.getTxId());
                    }
                } catch (RuntimeException | IOException e) {
                    // Erro isolado por transação: as demais pendentes continuam sendo resolvidas.
                    if (avisouBloqueio.add(p.getTxId())) {
                        try {
                            synchronized (operacoes.monitor()) {
                                registro.registrar("2PC_BLOQUEADA_AGUARDANDO_COORDENADOR", relogio.eventoLocal(), Map.of(
                                        "txId", p.getTxId(),
                                        "coordenador", p.getCoordenador()
                                ));
                            }
                        } catch (IOException ignored) {
                            // melhor esforço
                        }
                    }
                }
            }
        } finally {
            resolvendo.set(false);
        }
    }

    private static Operacao paraOperacao(Map<String, Object> opMap) {
        return new Operacao(
                Entrada.umDe(opMap.get("tipo"), "operacao.tipo", TIPOS),
                Entrada.inteiro(opMap.get("idConta"), "operacao.idConta"),
                Entrada.valorPositivo(opMap.get("valor"), "operacao.valor")
        );
    }

    private static int[] lerVetor(Object valor) {
        if (valor == null) {
            return null;
        }
        if (valor instanceof List<?> lista && lista.size() == ConfigAgencias.NUMERO_AGENCIAS) {
            int[] vetor = new int[lista.size()];
            for (int i = 0; i < lista.size(); i++) {
                vetor[i] = Entrada.inteiro(lista.get(i), "vetorEnvio");
            }
            return vetor;
        }
        throw Entrada.invalida("Campo 'vetorEnvio' deve ser uma lista com " + ConfigAgencias.NUMERO_AGENCIAS + " inteiros.");
    }

    @PreDestroy
    public void encerrar() {
        scheduler.shutdownNow();
    }
}
