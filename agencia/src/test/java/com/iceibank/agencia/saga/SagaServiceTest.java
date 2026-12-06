package com.iceibank.agencia.saga;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.service.OperacoesContaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SagaServiceTest {

    @TempDir
    Path temp;

    private EstadoDuravel estado;
    private SagaService saga;

    @BeforeEach
    void setup() throws Exception {
        estado = new EstadoDuravel(0, temp);
        RelogioVetorial relogio = new RelogioVetorial(0, 3);
        RegistroEventos registro = new RegistroEventos("agencia-0", temp);
        OperacoesContaService operacoes = new OperacoesContaService(0, estado, relogio, registro);
        operacoes.criarConta(0, "Ana", 1000);
        operacoes.criarConta(3, "Bia", 0);
        saga = new SagaService(0, relogio, registro, estado, operacoes, new RestTemplate());
    }

    @Test
    void estornoExigeDebitoComMesmosDados() throws Exception {
        saga.debitar("s1", 0, 100);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> saga.estornar("s1", 0, 500)).getStatusCode().value());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> saga.estornar("s1", 3, 100)).getStatusCode().value());
        assertEquals(900.0, estado.getContas().get(0).getSaldo());

        saga.estornar("s1", 0, 100);
        saga.estornar("s1", 0, 100);
        assertEquals(1000.0, estado.getContas().get(0).getSaldo());
    }

    @Test
    void estornoSemDebitoNaoCriaDinheiroEBloqueiaDebitoTardio() throws Exception {
        Map<String, Object> r = saga.estornar("s2", 0, 100);
        assertEquals(false, r.get("estornado"));
        assertEquals(1000.0, estado.getContas().get(0).getSaldo());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> saga.debitar("s2", 0, 100)).getStatusCode().value());
        assertEquals(1000.0, estado.getContas().get(0).getSaldo());
    }

    @Test
    void sagaLocalConcluidaFicaPersistidaEEhIdempotente() throws Exception {
        Map<String, Object> r = saga.executar("s3", 0, 3, 250);
        assertEquals("COMMIT", r.get("resultado"));
        assertEquals(750.0, estado.getContas().get(0).getSaldo());
        assertEquals(250.0, estado.getContas().get(3).getSaldo());

        assertEquals("COMMIT", saga.executar("s3", 0, 3, 250).get("resultado"));
        assertEquals(750.0, estado.getContas().get(0).getSaldo());

        EstadoDuravel recarregado = new EstadoDuravel(0, temp);
        assertEquals("CONCLUIDA", recarregado.getSagas().get("s3").getEstado());
        assertEquals(0, recarregado.getSagaEtapas().get("s3:DEBITO").getIdConta());
        assertEquals(250.0, recarregado.getSagaEtapas().get("s3:CREDITO").getValor());
    }

    @Test
    void creditoRecusadoCompensaODebito() throws Exception {
        Map<String, Object> r = saga.executar("s4", 0, 99, 100);
        assertEquals("ABORT", r.get("resultado"));
        assertEquals(1000.0, estado.getContas().get(0).getSaldo());
        assertEquals("COMPENSADA", estado.getSagas().get("s4").getEstado());
    }
}
