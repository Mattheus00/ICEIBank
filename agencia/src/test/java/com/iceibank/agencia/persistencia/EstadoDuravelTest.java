package com.iceibank.agencia.persistencia;

import com.iceibank.agencia.dospc.Coordenacao;
import com.iceibank.agencia.dospc.Operacao;
import com.iceibank.agencia.dospc.Participacao;
import com.iceibank.agencia.model.Conta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class EstadoDuravelTest {

    @TempDir
    Path temp;

    @Test
    void gravaERecarregaSemDeixarTmp() throws Exception {
        EstadoDuravel estado = new EstadoDuravel(0, temp);
        Conta conta = new Conta(0, "Ana", 1000);
        conta.setReservado(50);
        estado.getContas().put(0, conta);

        Participacao p = new Participacao();
        p.setTxId("tx-1");
        p.setCoordenador(2);
        p.setOperacao(new Operacao("DEBITO", 0, 50));
        p.setEstado("PREPARADO");
        estado.getParticipacoes().put("tx-1:DEBITO", p);

        Coordenacao c = new Coordenacao();
        c.setTxId("tx-1");
        c.setEstado("PREPARANDO");
        estado.getCoordenacoes().put("tx-1", c);

        estado.salvar();
        assertTrue(Files.exists(temp.resolve("estado-agencia-0.json")));
        assertFalse(Files.exists(temp.resolve("estado-agencia-0.json.tmp")));

        EstadoDuravel deNovo = new EstadoDuravel(0, temp);
        assertEquals(1000.0, deNovo.getContas().get(0).getSaldo());
        assertEquals(50.0, deNovo.getContas().get(0).getReservado());
        assertEquals("PREPARADO", deNovo.getParticipacoes().get("tx-1:DEBITO").getEstado());
        assertEquals("PREPARANDO", deNovo.getCoordenacoes().get("tx-1").getEstado());
    }

    @Test
    void falhaNaGravacaoDesfazMudancaEmMemoria() throws Exception {
        EstadoDuravel estado = new EstadoDuravel(0, temp);
        estado.getContas().put(0, new Conta(0, "Ana", 1000));
        Coordenacao c = new Coordenacao();
        c.setTxId("tx-2");
        c.setEstado("PREPARANDO");
        estado.getCoordenacoes().put("tx-2", c);
        estado.salvar();

        estado.getContas().get(0).setSaldo(1);
        estado.getCoordenacoes().get("tx-2").setDecisao("COMMIT");
        estado.getCoordenacoes().get("tx-2").setEstado("DECIDIDA");
        Files.createDirectory(temp.resolve("estado-agencia-0.json.tmp"));

        assertThrows(java.io.IOException.class, estado::salvar);
        assertEquals(1000.0, estado.getContas().get(0).getSaldo());
        assertNull(estado.getCoordenacoes().get("tx-2").getDecisao());
        assertEquals("PREPARANDO", estado.getCoordenacoes().get("tx-2").getEstado());
    }
}
