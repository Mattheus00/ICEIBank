package com.iceibank.agencia.config;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Particionamento de contas entre 3 agências.
 * Conta id pertence à agência (id % NUMERO_AGENCIAS).
 * Em containers, as agências se enxergam pelo nome do serviço (AGENCIAS_HOSTS).
 */
public final class ConfigAgencias {

    /** Dois últimos dígitos do RA, se rodar em máquina compartilhada do laboratório. */
    public static final int OFFSET = Integer.parseInt(env("OFFSET", "0"));

    public static final int NUMERO_AGENCIAS = 3;
    public static final int PORTA_BASE = Integer.parseInt(env("PORTA_BASE", String.valueOf(4000 + OFFSET)));

    public static final Path DATA_DIR = Paths.get(env("DATA_DIR", "data")).toAbsolutePath().normalize();

    public static final String TOKEN_INTERNO = env("TOKEN_INTERNO", "").trim();

    public record Agencia(int id, String url) {}

    public static final List<Agencia> AGENCIAS = montarAgencias();

    private ConfigAgencias() {}

    private static List<Agencia> montarAgencias() {
        String[] hosts = env("AGENCIAS_HOSTS", "localhost,localhost,localhost").split(",");
        List<Agencia> lista = new ArrayList<>(NUMERO_AGENCIAS);
        for (int id = 0; id < NUMERO_AGENCIAS; id++) {
            String sobrescrita = System.getenv("AGENCIA_URL_" + id);
            if (sobrescrita != null && !sobrescrita.isBlank()) {
                lista.add(new Agencia(id, sobrescrita.trim()));
                continue;
            }
            String host = id < hosts.length ? hosts[id].trim() : "localhost";
            if (host.isEmpty()) {
                host = "localhost";
            }
            lista.add(new Agencia(id, "http://" + host + ":" + (PORTA_BASE + id)));
        }
        return List.copyOf(lista);
    }

    public static int agenciaResponsavel(int idConta) {
        return Math.floorMod(idConta, NUMERO_AGENCIAS);
    }

    public static int resolveIdAgencia() {
        String env = System.getenv("AGENCIA_ID");
        if (env == null || env.isBlank()) {
            return 0;
        }
        return Integer.parseInt(env.trim());
    }

    public static int portaDaAgencia(int idAgencia) {
        String porta = System.getenv("PORT");
        if (porta != null && !porta.isBlank()) {
            return Integer.parseInt(porta.trim());
        }
        return PORTA_BASE + idAgencia;
    }

    public static Agencia agenciaPorId(int id) {
        return AGENCIAS.stream()
                .filter(a -> a.id() == id)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Agência não configurada: " + id));
    }

    private static String env(String chave, String padrao) {
        String valor = System.getenv(chave);
        if (valor == null || valor.isBlank()) {
            return padrao;
        }
        return valor.trim();
    }
}
