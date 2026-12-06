package com.iceibank.agencia.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iceibank.agencia.bully.BullyService;
import com.iceibank.agencia.config.ConfigAgencias;
import com.iceibank.agencia.dospc.CoordenadorService;
import com.iceibank.agencia.dto.TransferenciaRequest;
import com.iceibank.agencia.saga.SagaService;
import com.iceibank.agencia.validacao.Entrada;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
public class TransferenciasController {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final int idAgencia;
    private final BullyService bully;
    private final CoordenadorService coordenador;
    private final SagaService saga;
    private final RestTemplate restTemplateInterno;
    private final RestTemplate restTemplateLongo;

    public TransferenciasController(
            int idAgencia,
            BullyService bully,
            CoordenadorService coordenador,
            SagaService saga,
            RestTemplate restTemplateInterno,
            @Qualifier("restTemplateLongo") RestTemplate restTemplateLongo
    ) {
        this.idAgencia = idAgencia;
        this.bully = bully;
        this.coordenador = coordenador;
        this.saga = saga;
        this.restTemplateInterno = restTemplateInterno;
        this.restTemplateLongo = restTemplateLongo;
    }

    @PostMapping("/transferencias")
    public ResponseEntity<?> transferir(@Valid @RequestBody TransferenciaRequest body) throws IOException {
        if (body.getIdOrigem().equals(body.getIdDestino())) {
            return ResponseEntity.badRequest().body(Map.of("erro", "Origem e destino devem ser diferentes."));
        }
        if (!Double.isFinite(body.getValor())) {
            return ResponseEntity.badRequest().body(Map.of("erro", "Valor deve ser um número finito."));
        }
        String modo = Entrada.modo(body.getModo());

        Integer lider = bully.getLiderAtual();
        if (lider == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("erro", "Sem líder eleito no momento. Tente novamente."));
        }

        // O txId nasce aqui para que o cliente possa consultar o resultado se a resposta se perder.
        String txId = UUID.randomUUID().toString();
        if (lider == idAgencia) {
            return resposta(executarComoLider(txId, body.getIdOrigem(), body.getIdDestino(), body.getValor(), modo));
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("txId", txId);
        payload.put("idOrigem", body.getIdOrigem());
        payload.put("idDestino", body.getIdDestino());
        payload.put("valor", body.getValor());
        payload.put("modo", modo);
        try {
            ResponseEntity<Map<String, Object>> resp = restTemplateLongo.exchange(
                    ConfigAgencias.agenciaPorId(lider).url() + "/2pc/coordenar",
                    HttpMethod.POST,
                    new HttpEntity<>(payload),
                    new ParameterizedTypeReference<Map<String, Object>>() {}
            );
            if (resp.getBody() == null) {
                return indeterminado(txId);
            }
            return ResponseEntity.status(resp.getStatusCode()).body(resp.getBody());
        } catch (HttpStatusCodeException e) {
            // Propaga 422/409 do líder (ABORT etc.) em vez de mascarar como 503.
            if (e.getStatusCode().is5xxServerError()) {
                return indeterminado(txId);
            }
            return ResponseEntity.status(e.getStatusCode()).body(corpoDoErro(e));
        } catch (RestClientException e) {
            return indeterminado(txId);
        }
    }

    /** Consulta o resultado real de uma transferência (útil após um 503 indeterminado). */
    @GetMapping("/transferencias/{txId}")
    public ResponseEntity<?> consultar(@PathVariable String txId) {
        Entrada.txId(txId);
        Map<String, Object> local = coordenador.consultar(txId);
        if (local == null) {
            local = saga.consultar(txId);
        }
        if (local != null) {
            return ResponseEntity.ok(local);
        }
        boolean alguemFora = false;
        for (ConfigAgencias.Agencia ag : ConfigAgencias.AGENCIAS) {
            if (ag.id() == idAgencia) {
                continue;
            }
            try {
                ResponseEntity<Map<String, Object>> resp = restTemplateInterno.exchange(
                        ag.url() + "/2pc/resultado/" + txId,
                        HttpMethod.GET,
                        null,
                        new ParameterizedTypeReference<Map<String, Object>>() {}
                );
                return ResponseEntity.ok(resp.getBody());
            } catch (HttpStatusCodeException e) {
                if (e.getStatusCode().value() != 404) {
                    alguemFora = true;
                }
            } catch (RestClientException e) {
                alguemFora = true;
            }
        }
        if (alguemFora) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "txId", txId,
                    "resultado", "INDETERMINADO",
                    "erro", "Alguma agência está fora do ar; não foi possível confirmar o resultado. Tente mais tarde."
            ));
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("txId", txId, "erro", "Transferência desconhecida: nada foi aplicado."));
    }

    @PostMapping("/2pc/coordenar")
    public ResponseEntity<?> coordenarARequisicao(@RequestBody Map<String, Object> body) throws IOException {
        if (bully.getLiderAtual() == null || bully.getLiderAtual() != idAgencia) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("erro", "Esta agência não é a líder."));
        }
        String txId = body.get("txId") == null ? null : Entrada.txId(body.get("txId"));
        int idOrigem = Entrada.inteiro(body.get("idOrigem"), "idOrigem");
        int idDestino = Entrada.inteiro(body.get("idDestino"), "idDestino");
        double valor = Entrada.valorPositivo(body.get("valor"), "valor");
        String modo = Entrada.modo(body.get("modo"));
        if (idOrigem == idDestino) {
            throw Entrada.invalida("Origem e destino devem ser diferentes.");
        }
        return resposta(executarComoLider(txId, idOrigem, idDestino, valor, modo));
    }

    private Map<String, Object> executarComoLider(String txId, int idOrigem, int idDestino, double valor, String modo)
            throws IOException {
        if ("SAGA".equals(modo)) {
            return saga.executar(txId, idOrigem, idDestino, valor);
        }
        return coordenador.coordenar(txId, idOrigem, idDestino, valor);
    }

    private static ResponseEntity<?> resposta(Map<String, Object> r) {
        Object resultado = r.get("resultado");
        if ("COMMIT".equals(resultado)) {
            return ResponseEntity.ok(r);
        }
        if ("ABORT".equals(resultado)) {
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(r);
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(r);
    }

    /**
     * O pedido pode ter chegado ao coordenador antes da falha: o 2PC então resolve sozinho
     * (aborto presumido ou reentrega da decisão gravada). O cliente consulta pelo txId.
     */
    private static ResponseEntity<?> indeterminado(String txId) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("txId", txId);
        r.put("resultado", "INDETERMINADO");
        r.put("erro", "Coordenador indisponível. Ou nada foi aplicado, ou o 2PC resolverá sozinho; "
                + "consulte GET /transferencias/" + txId + " (ou o comprovante) antes de tentar de novo.");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(r);
    }

    private static Object corpoDoErro(HttpStatusCodeException e) {
        String corpo = e.getResponseBodyAsString();
        if (corpo == null || corpo.isBlank()) {
            return Map.of("erro", e.getStatusText());
        }
        try {
            return MAPPER.readValue(corpo, Map.class);
        } catch (Exception parseErro) {
            return Map.of("erro", corpo);
        }
    }
}
