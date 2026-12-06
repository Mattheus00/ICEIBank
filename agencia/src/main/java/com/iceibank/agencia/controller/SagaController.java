package com.iceibank.agencia.controller;

import com.iceibank.agencia.saga.SagaService;
import com.iceibank.agencia.validacao.Entrada;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/saga")
public class SagaController {

    private final SagaService saga;

    public SagaController(SagaService saga) {
        this.saga = saga;
    }

    @PostMapping("/debitar")
    public Map<String, Object> debitar(@RequestBody Map<String, Object> body) throws IOException {
        return saga.debitar(txId(body), idConta(body), valor(body));
    }

    @PostMapping("/creditar")
    public Map<String, Object> creditar(@RequestBody Map<String, Object> body) throws IOException {
        return saga.creditar(txId(body), idConta(body), valor(body));
    }

    @PostMapping("/estornar")
    public Map<String, Object> estornar(@RequestBody Map<String, Object> body) throws IOException {
        return saga.estornar(txId(body), idConta(body), valor(body));
    }

    private static String txId(Map<String, Object> body) {
        return Entrada.txId(body.get("txId"));
    }

    private static int idConta(Map<String, Object> body) {
        return Entrada.inteiro(body.get("idConta"), "idConta");
    }

    private static double valor(Map<String, Object> body) {
        return Entrada.valorPositivo(body.get("valor"), "valor");
    }
}
