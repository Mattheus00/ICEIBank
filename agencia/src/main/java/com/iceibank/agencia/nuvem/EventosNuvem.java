package com.iceibank.agencia.nuvem;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.dospc.Coordenacao;
import com.iceibank.agencia.dospc.ParticipanteCoord;
import com.iceibank.agencia.log.RegistroEventos;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Publica o resultado de cada transferência decidida em um tópico SNS (LocalStack).
 * Notificação "melhor esforço", fora do caminho crítico do 2PC.
 */
@Service
public class EventosNuvem {

    private final int idAgencia;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final String topico;
    private final SnsClient cliente;

    public EventosNuvem(int idAgencia, RelogioVetorial relogio, RegistroEventos registro) {
        this.idAgencia = idAgencia;
        this.relogio = relogio;
        this.registro = registro;
        this.topico = env("SNS_TOPIC_ARN", "");
        if (topico.isBlank()) {
            this.cliente = null;
        } else {
            var builder = SnsClient.builder()
                    .region(Region.of(env("AWS_REGION", "us-east-1")))
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create(
                                    env("AWS_ACCESS_KEY_ID", "test"),
                                    env("AWS_SECRET_ACCESS_KEY", "test")
                            )
                    ));
            String endpoint = env("AWS_ENDPOINT_URL", "");
            if (!endpoint.isBlank()) {
                builder.endpointOverride(URI.create(endpoint));
            }
            this.cliente = builder.build();
        }
    }

    public void publicarDecisao(Coordenacao coord) {
        if (cliente == null) {
            return;
        }
        ParticipanteCoord debito = coord.getParticipantes().stream()
                .filter(p -> "DEBITO".equals(p.getOperacao().getTipo()))
                .findFirst()
                .orElse(null);
        ParticipanteCoord credito = coord.getParticipantes().stream()
                .filter(p -> "CREDITO".equals(p.getOperacao().getTipo()))
                .findFirst()
                .orElse(null);
        if (debito == null || credito == null) {
            return;
        }

        Map<String, Object> evento = new LinkedHashMap<>();
        evento.put("txId", coord.getTxId());
        evento.put("resultado", coord.getDecisao());
        evento.put("idOrigem", debito.getOperacao().getIdConta());
        evento.put("idDestino", credito.getOperacao().getIdConta());
        evento.put("valor", debito.getOperacao().getValor());
        evento.put("coordenador", idAgencia);
        evento.put("decididaEm", Instant.now().toString());

        String mensagem = toJson(evento);
        CompletableFuture.runAsync(() -> {
            try {
                cliente.publish(PublishRequest.builder()
                        .topicArn(topico)
                        .message(mensagem)
                        .build());
                synchronized (relogio) {
                    registro.registrar("NUVEM_EVENTO_PUBLICADO", relogio.eventoLocal(), Map.of("txId", coord.getTxId()));
                }
            } catch (Exception e) {
                try {
                    synchronized (relogio) {
                        registro.registrar("NUVEM_PUBLICACAO_FALHOU", relogio.eventoLocal(), Map.of(
                                "txId", coord.getTxId(),
                                "erro", e.getClass().getSimpleName()
                        ));
                    }
                } catch (Exception ignored) {
                    // melhor esforço
                }
            }
        }).orTimeout(2, TimeUnit.SECONDS).exceptionally(ex -> {
            try {
                synchronized (relogio) {
                    registro.registrar("NUVEM_PUBLICACAO_FALHOU", relogio.eventoLocal(), Map.of(
                            "txId", coord.getTxId(),
                            "erro", ex.getClass().getSimpleName()
                    ));
                }
            } catch (Exception ignored) {
                // melhor esforço
            }
            return null;
        });
    }

    private static String toJson(Map<String, Object> evento) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(evento);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String env(String chave, String padrao) {
        String v = System.getenv(chave);
        return v == null || v.isBlank() ? padrao : v.trim();
    }
}
