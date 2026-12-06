package com.iceibank.agencia.dospc;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.model.Conta;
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

class ParticipanteServiceTest {

    @TempDir
    Path temp;

    private EstadoDuravel estado;
    private ParticipanteService participante;

    @BeforeEach
    void setup() throws Exception {
        estado = new EstadoDuravel(0, temp);
        RelogioVetorial relogio = new RelogioVetorial(0, 3);
        RegistroEventos registro = new RegistroEventos("agencia-0", temp);
        OperacoesContaService operacoes = new OperacoesContaService(0, estado, relogio, registro);
        operacoes.criarConta(0, "Ana", 1000);
        participante = new ParticipanteService(0, relogio, registro, estado, operacoes, new RestTemplate());
    }

    @Test
    void votoSimReservaAntesDeResponderEIdempotente() throws Exception {
        Map<String, Object> body = Map.of(
                "txId", "t1",
                "coordenador", 2,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", 100)
        );
        Map<String, Object> r1 = participante.preparar(body);
        assertEquals("SIM", r1.get("voto"));
        assertEquals(100.0, estado.getContas().get(0).getReservado());
        assertEquals(900.0, estado.getContas().get(0).getDisponivel());

        Map<String, Object> r2 = participante.preparar(body);
        assertEquals("SIM", r2.get("voto"));
        assertEquals(100.0, estado.getContas().get(0).getReservado());
    }

    @Test
    void abortLiberaReservaSemMudarSaldo() throws Exception {
        participante.preparar(Map.of(
                "txId", "t2",
                "coordenador", 2,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", 200)
        ));
        participante.decidir(Map.of("txId", "t2", "decisao", "ABORT"));
        Conta c = estado.getContas().get(0);
        assertEquals(1000.0, c.getSaldo());
        assertEquals(0.0, c.getReservado());
    }

    @Test
    void commitAplicaDebito() throws Exception {
        participante.preparar(Map.of(
                "txId", "t3",
                "coordenador", 2,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", 150)
        ));
        participante.decidir(Map.of("txId", "t3", "decisao", "COMMIT"));
        Conta c = estado.getContas().get(0);
        assertEquals(850.0, c.getSaldo());
        assertEquals(0.0, c.getReservado());
    }

    @Test
    void preparacaoRepetidaComOutroValorEhRejeitada() throws Exception {
        participante.preparar(Map.of(
                "txId", "t4",
                "coordenador", 2,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", 100)
        ));
        var erro = assertThrows(ResponseStatusException.class, () -> participante.preparar(Map.of(
                "txId", "t4",
                "coordenador", 2,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", 900)
        )));
        assertEquals(409, erro.getStatusCode().value());
        assertEquals(100.0, estado.getContas().get(0).getReservado());
    }

    @Test
    void entradasInvalidasSaoRejeitadasSemMudarEstado() {
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> participante.preparar(Map.of(
                "txId", "t5", "coordenador", 2,
                "operacao", Map.of("tipo", "SAQUE", "idConta", 0, "valor", 10)
        ))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> participante.preparar(Map.of(
                "txId", "t5", "coordenador", 2,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", -10)
        ))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> participante.preparar(Map.of(
                "txId", "t5", "coordenador", 7,
                "operacao", Map.of("tipo", "DEBITO", "idConta", 0, "valor", 10)
        ))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> participante.decidir(Map.of("txId", "t5", "decisao", "TALVEZ"))).getStatusCode().value());
        assertTrue(estado.getParticipacoes().isEmpty());
        assertEquals(0.0, estado.getContas().get(0).getReservado());
    }
}
