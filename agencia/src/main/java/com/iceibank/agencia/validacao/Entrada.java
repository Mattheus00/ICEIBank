package com.iceibank.agencia.validacao;

import com.iceibank.agencia.config.ConfigAgencias;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Validação explícita dos corpos JSON das rotas internas (2PC, Saga, coordenação). */
public final class Entrada {

    private static final Pattern TX_ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");

    private Entrada() {}

    public static ResponseStatusException invalida(String mensagem) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, mensagem);
    }

    public static String txId(Object valor) {
        if (!(valor instanceof String s) || !TX_ID.matcher(s).matches()) {
            throw invalida("txId inválido (use 1 a 100 caracteres: letras, dígitos, '-' ou '_').");
        }
        return s;
    }

    public static int inteiro(Object valor, String campo) {
        if (valor instanceof Integer || valor instanceof Long || valor instanceof Short) {
            long n = ((Number) valor).longValue();
            if (n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE) {
                return (int) n;
            }
        }
        throw invalida("Campo '" + campo + "' deve ser um inteiro.");
    }

    public static double valorPositivo(Object valor, String campo) {
        if (!(valor instanceof Number n)) {
            throw invalida("Campo '" + campo + "' deve ser numérico.");
        }
        double v = n.doubleValue();
        if (!Double.isFinite(v) || v <= 0) {
            throw invalida("Campo '" + campo + "' deve ser um número finito maior que zero.");
        }
        return v;
    }

    public static String umDe(Object valor, String campo, Set<String> permitidos) {
        if (!(valor instanceof String s) || !permitidos.contains(s)) {
            throw invalida("Campo '" + campo + "' deve ser um de " + permitidos + ".");
        }
        return s;
    }

    public static int idAgencia(Object valor, String campo) {
        int id = inteiro(valor, campo);
        if (id < 0 || id >= ConfigAgencias.NUMERO_AGENCIAS) {
            throw invalida("Campo '" + campo + "' não é uma agência válida.");
        }
        return id;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> objeto(Object valor, String campo) {
        if (!(valor instanceof Map<?, ?> m)) {
            throw invalida("Campo '" + campo + "' deve ser um objeto.");
        }
        return (Map<String, Object>) m;
    }

    /** Modo de transferência: ausente vira 2PC; qualquer valor desconhecido é rejeitado. */
    public static String modo(Object valor) {
        if (valor == null) {
            return "2PC";
        }
        if (!(valor instanceof String s)) {
            throw invalida("Campo 'modo' deve ser \"2PC\" ou \"SAGA\".");
        }
        String m = s.trim().toUpperCase();
        if (!m.equals("2PC") && !m.equals("SAGA")) {
            throw invalida("Campo 'modo' deve ser \"2PC\" ou \"SAGA\".");
        }
        return m;
    }
}
