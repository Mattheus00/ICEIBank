package com.iceibank.agencia.dospc;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.nuvem.EventosNuvem;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.service.OperacoesContaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestTemplate;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoordenadorServiceTest {

    @TempDir
    Path temp;

    private EstadoDuravel estado;
    private CoordenadorService coordenador;

    @BeforeEach
    void setup() throws Exception {
        estado = new EstadoDuravel(2, temp);
        RelogioVetorial relogio = new RelogioVetorial(2, 3);
        RegistroEventos registro = new RegistroEventos("agencia-2", temp);
        OperacoesContaService operacoes = new OperacoesContaService(2, estado, relogio, registro);
        EventosNuvem nuvem = new EventosNuvem(2, relogio, registro);
        coordenador = new CoordenadorService(2, relogio, registro, estado, operacoes, new RestTemplate(), nuvem);
    }

    @Test
    void recuperarAbortPresumidoEmPreparando() throws Exception {
        Coordenacao c = new Coordenacao();
        c.setTxId("tx-prep");
        c.setEstado("PREPARANDO");
        estado.getCoordenacoes().put("tx-prep", c);
        estado.salvar();

        coordenador.recuperar();
        Coordenacao depois = estado.getCoordenacoes().get("tx-prep");
        assertEquals("ABORT", depois.getDecisao());
        assertEquals("DECIDIDA", depois.getEstado());
    }

    @Test
    void statusDeTransacaoDesconhecidaEAbort() {
        Map<String, Object> s = coordenador.statusDe("nao-existe");
        assertEquals("ABORT", s.get("decisao"));
    }
}
