package com.iceibank.agencia.controller;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.dospc.CoordenadorService;
import com.iceibank.agencia.dospc.ParticipanteService;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.saga.SagaService;
import com.iceibank.agencia.validacao.Entrada;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/2pc")
public class ProtocoloController {

    private final ParticipanteService participante;
    private final CoordenadorService coordenador;
    private final SagaService saga;
    private final EstadoDuravel estado;
    private final RelogioVetorial relogio;

    public ProtocoloController(
            ParticipanteService participante,
            CoordenadorService coordenador,
            SagaService saga,
            EstadoDuravel estado,
            RelogioVetorial relogio
    ) {
        this.participante = participante;
        this.coordenador = coordenador;
        this.saga = saga;
        this.estado = estado;
        this.relogio = relogio;
    }

    @PostMapping("/preparar")
    public Map<String, Object> preparar(@RequestBody Map<String, Object> body) throws IOException {
        return participante.preparar(body);
    }

    @PostMapping("/decidir")
    public ResponseEntity<?> decidir(@RequestBody Map<String, Object> body) throws IOException {
        return ResponseEntity.ok(participante.decidir(body));
    }

    @GetMapping("/status/{txId}")
    public Map<String, Object> status(@PathVariable String txId) {
        return coordenador.statusDe(txId);
    }

    /** Resultado completo de uma transferência coordenada por esta agência (2PC ou Saga). */
    @GetMapping("/resultado/{txId}")
    public ResponseEntity<?> resultado(@PathVariable String txId) {
        Entrada.txId(txId);
        Map<String, Object> r = coordenador.consultar(txId);
        if (r == null) {
            r = saga.consultar(txId);
        }
        if (r == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("erro", "Transferência desconhecida por esta agência.", "txId", txId));
        }
        return ResponseEntity.ok(r);
    }

    @GetMapping("/transacoes")
    public Map<String, Object> transacoes() {
        synchronized (relogio) {
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("coordenacoes", new ArrayList<>(estado.getCoordenacoes().values()));
            resp.put("participacoes", new ArrayList<>(estado.getParticipacoes().values()));
            resp.put("sagas", new ArrayList<>(estado.getSagas().values()));
            resp.put("sagaEtapas", new ArrayList<>(estado.getSagaEtapas().values()));
            resp.put("vetor", Arrays.stream(relogio.copia()).boxed().toList());
            return resp;
        }
    }
}
