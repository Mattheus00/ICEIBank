package com.iceibank.agencia.saga;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.config.ConfigAgencias;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.model.Conta;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.service.OperacoesContaService;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Transferência alternativa pelo padrão Saga: debita; credita; se o crédito for recusado, estorna.
 * Selecionável com "modo":"SAGA" em POST /transferencias.
 *
 * O estado de cada Saga é persistido. Só se compensa diante de uma recusa definitiva (HTTP 4xx);
 * se o resultado de um passo é desconhecido (timeout, queda), a Saga fica pendente e uma tarefa
 * periódica retoma o passo de forma idempotente.
 */
@Service
public class SagaService {

    private static final int TENTATIVAS = 3;
    private static final Set<String> FINAIS = Set.of("CONCLUIDA", "COMPENSADA", "ABORTADA");

    private enum Resultado { OK, RECUSADO, INDEFINIDO }

    private record Tentativa(Resultado resultado, String detalhe) {}

    private final int idAgencia;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final EstadoDuravel estado;
    private final OperacoesContaService operacoes;
    private final RestTemplate restTemplateInterno;
    private final Set<String> emExecucao = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean retomando = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "saga-retomada");
        t.setDaemon(true);
        return t;
    });

    public SagaService(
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
    public void iniciar() {
        scheduler.scheduleWithFixedDelay(this::retomarPendentes, 3_000, 3_000, TimeUnit.MILLISECONDS);
    }

    public Map<String, Object> executar(int idOrigem, int idDestino, double valor) throws IOException {
        return executar(null, idOrigem, idDestino, valor);
    }

    public Map<String, Object> executar(String txIdSolicitado, int idOrigem, int idDestino, double valor) throws IOException {
        String txId = txIdSolicitado == null ? UUID.randomUUID().toString() : txIdSolicitado;
        Saga saga;
        synchronized (operacoes.monitor()) {
            Saga existente = estado.getSagas().get(txId);
            if (existente != null) {
                return resumo(existente);
            }
            saga = new Saga(txId, idOrigem, idDestino, valor, "INICIADA");
            estado.getSagas().put(txId, saga);
            estado.salvar();
            registro.registrar("SAGA_INICIO", relogio.eventoLocal(), Map.of(
                    "txId", txId, "idOrigem", idOrigem, "idDestino", idDestino, "valor", valor
            ));
        }
        emExecucao.add(txId);
        try {
            avancar(saga);
            synchronized (operacoes.monitor()) {
                return resumo(saga);
            }
        } finally {
            emExecucao.remove(txId);
        }
    }

    /** Máquina de estados da Saga; cada passo é idempotente no participante. */
    private void avancar(Saga saga) throws IOException {
        if ("INICIADA".equals(saga.getEstado())) {
            Tentativa t = tentar(ConfigAgencias.agenciaResponsavel(saga.getIdOrigem()), "/saga/debitar",
                    corpo(saga, saga.getIdOrigem()));
            switch (t.resultado()) {
                case OK -> transitar(saga, "DEBITADO", null, "SAGA_DEBITADO");
                case RECUSADO -> transitar(saga, "ABORTADA", "Débito recusado: " + t.detalhe(), "SAGA_ABORTADA");
                // Não se sabe se debitou: cancela na origem (estorna se houve débito, bloqueia se não houve).
                case INDEFINIDO -> transitar(saga, "COMPENSANDO", "Débito sem resposta: " + t.detalhe(), "SAGA_DEBITO_INDEFINIDO");
            }
        }
        if ("DEBITADO".equals(saga.getEstado()) || "PENDENTE_CREDITO".equals(saga.getEstado())) {
            Tentativa t = tentar(ConfigAgencias.agenciaResponsavel(saga.getIdDestino()), "/saga/creditar",
                    corpo(saga, saga.getIdDestino()));
            switch (t.resultado()) {
                case OK -> transitar(saga, "CONCLUIDA", null, "SAGA_CONCLUIDA");
                case RECUSADO -> transitar(saga, "COMPENSANDO", "Crédito recusado: " + t.detalhe(), "SAGA_CREDITO_FALHOU");
                // Pode ter creditado: não compensa às cegas; retoma o crédito depois.
                case INDEFINIDO -> {
                    if (!"PENDENTE_CREDITO".equals(saga.getEstado())) {
                        transitar(saga, "PENDENTE_CREDITO", "Crédito sem resposta: " + t.detalhe(), "SAGA_CREDITO_PENDENTE");
                    }
                }
            }
        }
        if ("COMPENSANDO".equals(saga.getEstado())) {
            Tentativa t = tentar(ConfigAgencias.agenciaResponsavel(saga.getIdOrigem()), "/saga/estornar",
                    corpo(saga, saga.getIdOrigem()));
            if (t.resultado() == Resultado.OK) {
                transitar(saga, "COMPENSADA", saga.getMotivo(), "SAGA_COMPENSADA");
            } else {
                System.err.println("[Saga] compensação pendente " + saga.getTxId() + ": " + t.detalhe());
            }
        }
    }

    private void transitar(Saga saga, String novoEstado, String motivo, String evento) throws IOException {
        synchronized (operacoes.monitor()) {
            saga.setEstado(novoEstado);
            if (motivo != null) {
                saga.setMotivo(motivo);
            }
            estado.salvar();
            Map<String, Object> detalhes = new LinkedHashMap<>();
            detalhes.put("txId", saga.getTxId());
            if (motivo != null) {
                detalhes.put("motivo", motivo);
            }
            registro.registrar(evento, relogio.eventoLocal(), detalhes);
        }
    }

    public Map<String, Object> debitar(String txId, int idConta, double valor) throws IOException {
        synchronized (operacoes.monitor()) {
            if (etapa(txId, "CANCELAMENTO") != null || etapa(txId, "ESTORNO") != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Saga já cancelada nesta agência.");
            }
            SagaEtapa feito = etapa(txId, "DEBITO");
            if (feito != null) {
                exigirMesmosDados(feito, idConta, valor);
                return Map.of("ok", true, "idempotente", true);
            }
            Conta conta = contaOu404(idConta);
            if (conta.getDisponivel() < valor) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Saldo insuficiente.");
            }
            conta.setSaldo(conta.getSaldo() - valor);
            marcar(txId, "DEBITO", idConta, valor);
            estado.salvar();
            registro.registrar("SAGA_DEBITO_APLICADO", relogio.eventoLocal(), Map.of(
                    "txId", txId, "idConta", idConta, "valor", valor
            ));
            return Map.of("ok", true);
        }
    }

    public Map<String, Object> creditar(String txId, int idConta, double valor) throws IOException {
        synchronized (operacoes.monitor()) {
            SagaEtapa feito = etapa(txId, "CREDITO");
            if (feito != null) {
                exigirMesmosDados(feito, idConta, valor);
                return Map.of("ok", true, "idempotente", true);
            }
            Conta conta = contaOu404(idConta);
            conta.setSaldo(conta.getSaldo() + valor);
            marcar(txId, "CREDITO", idConta, valor);
            estado.salvar();
            registro.registrar("SAGA_CREDITO_APLICADO", relogio.eventoLocal(), Map.of(
                    "txId", txId, "idConta", idConta, "valor", valor
            ));
            return Map.of("ok", true);
        }
    }

    /**
     * Compensação do débito. Só devolve dinheiro se houver um débito desta Saga com a mesma conta e
     * valor; se o débito nunca chegou, registra um cancelamento que impede um débito tardio.
     */
    public Map<String, Object> estornar(String txId, int idConta, double valor) throws IOException {
        synchronized (operacoes.monitor()) {
            SagaEtapa jaFeito = etapa(txId, "ESTORNO");
            if (jaFeito == null) {
                jaFeito = etapa(txId, "CANCELAMENTO");
            }
            if (jaFeito != null) {
                exigirMesmosDados(jaFeito, idConta, valor);
                return Map.of("ok", true, "idempotente", true);
            }
            SagaEtapa debito = etapa(txId, "DEBITO");
            if (debito == null) {
                marcar(txId, "CANCELAMENTO", idConta, valor);
                estado.salvar();
                registro.registrar("SAGA_CANCELADA_SEM_DEBITO", relogio.eventoLocal(), Map.of(
                        "txId", txId, "idConta", idConta
                ));
                return Map.of("ok", true, "estornado", false);
            }
            exigirMesmosDados(debito, idConta, valor);
            Conta conta = contaOu404(idConta);
            conta.setSaldo(conta.getSaldo() + valor);
            marcar(txId, "ESTORNO", idConta, valor);
            estado.salvar();
            registro.registrar("SAGA_ESTORNO_APLICADO", relogio.eventoLocal(), Map.of(
                    "txId", txId, "idConta", idConta, "valor", valor
            ));
            return Map.of("ok", true, "estornado", true);
        }
    }

    private void retomarPendentes() {
        if (!retomando.compareAndSet(false, true)) {
            return;
        }
        try {
            List<Saga> pendentes;
            synchronized (operacoes.monitor()) {
                pendentes = estado.getSagas().values().stream()
                        .filter(s -> !FINAIS.contains(s.getEstado()))
                        .filter(s -> !emExecucao.contains(s.getTxId()))
                        .toList();
            }
            for (Saga saga : pendentes) {
                if (!emExecucao.add(saga.getTxId())) {
                    continue;
                }
                try {
                    if ("INICIADA".equals(saga.getEstado())) {
                        // A agência caiu no meio do débito: não se sabe se debitou, então cancela.
                        transitar(saga, "COMPENSANDO", "Saga interrompida antes do crédito.", "SAGA_RETOMADA");
                    }
                    avancar(saga);
                } catch (RuntimeException | IOException e) {
                    System.err.println("[Saga] retomada falhou para " + saga.getTxId() + ": " + e.getMessage());
                } finally {
                    emExecucao.remove(saga.getTxId());
                }
            }
        } finally {
            retomando.set(false);
        }
    }

    private Tentativa tentar(int agencia, String path, Map<String, Object> body) {
        Tentativa ultima = null;
        for (int i = 0; i < TENTATIVAS; i++) {
            ultima = chamar(agencia, path, body);
            if (ultima.resultado() != Resultado.INDEFINIDO) {
                return ultima;
            }
        }
        return ultima;
    }

    private Tentativa chamar(int agencia, String path, Map<String, Object> body) {
        String txId = (String) body.get("txId");
        int idConta = (Integer) body.get("idConta");
        double valor = (Double) body.get("valor");
        if (agencia == idAgencia) {
            try {
                switch (path) {
                    case "/saga/debitar" -> debitar(txId, idConta, valor);
                    case "/saga/creditar" -> creditar(txId, idConta, valor);
                    case "/saga/estornar" -> estornar(txId, idConta, valor);
                    default -> throw new IllegalArgumentException(path);
                }
                return new Tentativa(Resultado.OK, null);
            } catch (ResponseStatusException e) {
                Resultado r = e.getStatusCode().is4xxClientError() ? Resultado.RECUSADO : Resultado.INDEFINIDO;
                return new Tentativa(r, e.getReason());
            } catch (IOException | RuntimeException e) {
                return new Tentativa(Resultado.INDEFINIDO, e.getMessage());
            }
        }
        try {
            restTemplateInterno.postForObject(ConfigAgencias.agenciaPorId(agencia).url() + path, body, Map.class);
            return new Tentativa(Resultado.OK, null);
        } catch (HttpClientErrorException e) {
            return new Tentativa(Resultado.RECUSADO, motivoHttp(e));
        } catch (RuntimeException e) {
            return new Tentativa(Resultado.INDEFINIDO, "Agência " + agencia + " sem resposta: " + e.getMessage());
        }
    }

    private static String motivoHttp(HttpClientErrorException e) {
        String corpo = e.getResponseBodyAsString();
        return e.getStatusCode().value() + (corpo == null || corpo.isBlank() ? "" : " " + corpo);
    }

    private static Map<String, Object> corpo(Saga saga, int idConta) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("txId", saga.getTxId());
        body.put("idConta", idConta);
        body.put("valor", saga.getValor());
        return body;
    }

    private Conta contaOu404(int idConta) {
        Conta conta = estado.getContas().get(idConta);
        if (conta == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada nesta agência.");
        }
        return conta;
    }

    private static void exigirMesmosDados(SagaEtapa etapa, int idConta, double valor) {
        if (etapa.getIdConta() != idConta || Double.compare(etapa.getValor(), valor) != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Passo de Saga repetido com conta/valor diferentes do original.");
        }
    }

    private SagaEtapa etapa(String txId, String tipo) {
        return estado.getSagaEtapas().get(txId + ":" + tipo);
    }

    private void marcar(String txId, String tipo, int idConta, double valor) {
        estado.getSagaEtapas().put(txId + ":" + tipo, new SagaEtapa(txId, tipo, idConta, valor));
    }

    /** Resumo de uma Saga coordenada por esta agência, ou null se ela não a conhece. */
    public Map<String, Object> consultar(String txId) {
        synchronized (operacoes.monitor()) {
            Saga saga = estado.getSagas().get(txId);
            return saga == null ? null : resumo(saga);
        }
    }

    private static Map<String, Object> resumo(Saga saga) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("txId", saga.getTxId());
        r.put("modo", "SAGA");
        r.put("estado", saga.getEstado());
        switch (saga.getEstado()) {
            case "CONCLUIDA" -> {
                r.put("resultado", "COMMIT");
                r.put("mensagem", "Transferência concluída (Saga).");
            }
            case "ABORTADA" -> {
                r.put("resultado", "ABORT");
                r.put("erro", saga.getMotivo() + " Nada foi debitado.");
            }
            case "COMPENSADA" -> {
                r.put("resultado", "ABORT");
                r.put("erro", saga.getMotivo() + " Débito compensado (estornado ou cancelado).");
            }
            case "COMPENSANDO" -> {
                r.put("resultado", "PENDENTE");
                r.put("mensagem", saga.getMotivo() + " Compensação em andamento; consulte pelo txId.");
            }
            default -> {
                r.put("resultado", "PENDENTE");
                r.put("mensagem", (saga.getMotivo() == null ? "" : saga.getMotivo() + " ")
                        + "Saga em andamento; consulte pelo txId.");
            }
        }
        return r;
    }

    @PreDestroy
    public void encerrar() {
        scheduler.shutdownNow();
    }
}
