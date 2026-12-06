package com.iceibank.agencia.dospc;

import com.iceibank.agencia.config.ConfigAgencias;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Injeção de falhas para os testes da Parte D: derruba o processo em um ponto
 * exato do protocolo, UMA única vez (um arquivo marcador impede o loop de quedas
 * quando o Docker reinicia o container).
 *
 * Uso: FALHA_2PC=participante-apos-votar
 * Para repetir: apague data/falha-*.consumida (ou /dados/falha-* no container).
 */
public final class Falhas {

    private Falhas() {}

    public static void falhar(String ponto) {
        String alvo = System.getenv("FALHA_2PC");
        if (alvo == null || !alvo.equals(ponto)) {
            return;
        }
        String idAgencia = System.getenv().getOrDefault("AGENCIA_ID", "0");
        Path marcador = ConfigAgencias.DATA_DIR.resolve("falha-" + idAgencia + "-" + ponto + ".consumida");
        try {
            if (Files.exists(marcador)) {
                return;
            }
            Files.createDirectories(marcador.getParent());
            Files.writeString(marcador, Instant.now().toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[FALHA INJETADA] nao conseguiu gravar marcador: " + e.getMessage());
        }
        System.err.println("[FALHA INJETADA] " + ponto + ": derrubando a agência " + idAgencia + " agora");
        // halt evita shutdown hooks do Spring (simula queda real).
        Runtime.getRuntime().halt(1);
    }
}
