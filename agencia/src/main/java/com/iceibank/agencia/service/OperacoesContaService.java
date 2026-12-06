package com.iceibank.agencia.service;

import com.iceibank.agencia.clock.ComparadorVetores;
import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.config.ConfigAgencias;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.model.Conta;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class OperacoesContaService {

    // O monitor do relógio também é usado pelos eventos Bully e pelo 2PC. Assim a
    // comparação do vetor e a alteração do saldo não podem ser intercaladas.
    private final int idAgencia;
    private final EstadoDuravel estado;
    private final ConcurrentHashMap<Integer, Conta> contas;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final ConcurrentHashMap<String, Recibo> recibos = new ConcurrentHashMap<>();

    @Autowired
    public OperacoesContaService(
            int idAgencia,
            EstadoDuravel estado,
            RelogioVetorial relogio,
            RegistroEventos registro
    ) {
        this.idAgencia = idAgencia;
        this.estado = estado;
        this.contas = estado.getContas();
        this.relogio = relogio;
        this.registro = registro;
    }

    /** Construtor de teste: mapa em memória sem persistência. */
    public OperacoesContaService(
            int idAgencia,
            ConcurrentHashMap<Integer, Conta> contas,
            RelogioVetorial relogio,
            RegistroEventos registro
    ) {
        this.idAgencia = idAgencia;
        this.estado = null;
        this.contas = contas;
        this.relogio = relogio;
        this.registro = registro;
    }

    public Object monitor() {
        return relogio;
    }

    public ConcurrentHashMap<Integer, Conta> getContas() {
        return contas;
    }

    public EstadoDuravel getEstado() {
        return estado;
    }

    public void persistir() throws IOException {
        if (estado != null) {
            estado.salvar();
        }
    }

    public Map<String, Object> snapshot(int id) {
        synchronized (relogio) {
            Conta conta = contas.get(id);
            if (conta == null) {
                return null;
            }
            return copiaConta(conta, relogio.copia());
        }
    }

    public Conta criarConta(int id, String nomeAluno, double saldoInicial) throws IOException {
        synchronized (relogio) {
            if (ConfigAgencias.agenciaResponsavel(id) != idAgencia) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Conta " + id + " não pertence a esta agência.");
            }
            if (!Double.isFinite(saldoInicial) || saldoInicial < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Saldo inicial deve ser um número finito maior ou igual a zero.");
            }
            if (contas.containsKey(id)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Conta já existe.");
            }
            int[] vetor = relogio.eventoLocal();
            Conta conta = new Conta(id, nomeAluno, saldoInicial);
            contas.put(id, conta);
            persistir();
            Map<String, Object> detalhes = new LinkedHashMap<>();
            detalhes.put("id", id);
            detalhes.put("nomeAluno", nomeAluno);
            detalhes.put("saldoInicial", saldoInicial);
            registro.registrar("CRIAR_CONTA", vetor, detalhes);
            return copiaSimples(conta);
        }
    }

    public Conta depositar(int id, double valor) throws IOException {
        synchronized (relogio) {
            Conta conta = exigirConta(id);
            int[] vetor = relogio.eventoLocal();
            conta.setSaldo(conta.getSaldo() + valor);
            persistir();
            Map<String, Object> detalhes = new LinkedHashMap<>();
            detalhes.put("id", id);
            detalhes.put("valor", valor);
            detalhes.put("novoSaldo", conta.getSaldo());
            registro.registrar("DEPOSITO", vetor, detalhes);
            return copiaSimples(conta);
        }
    }

    public Conta sacar(int id, double valor) throws IOException {
        synchronized (relogio) {
            Conta conta = exigirConta(id);
            if (conta.getDisponivel() < valor) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Saldo insuficiente.");
            }
            int[] vetor = relogio.eventoLocal();
            conta.setSaldo(conta.getSaldo() - valor);
            persistir();
            Map<String, Object> detalhes = new LinkedHashMap<>();
            detalhes.put("id", id);
            detalhes.put("valor", valor);
            detalhes.put("novoSaldo", conta.getSaldo());
            registro.registrar("SAQUE", vetor, detalhes);
            return copiaSimples(conta);
        }
    }

    public Map<String, Object> sincronizar(
            int id,
            String tipo,
            double valor,
            List<Integer> vetorConhecidoLista,
            String operacaoId,
            String usuario
    ) throws IOException {
        if (valor <= 0 || Double.isNaN(valor) || Double.isInfinite(valor)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "valor deve ser positivo e finito");
        }
        String tipoNorm = tipo == null ? "" : tipo.trim().toUpperCase();
        if (!tipoNorm.equals("DEPOSITO") && !tipoNorm.equals("SAQUE")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tipo deve ser DEPOSITO ou SAQUE");
        }

        int[] vetorConhecido;
        try {
            vetorConhecido = ComparadorVetores.validarECopiar(vetorConhecidoLista);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        String chaveRecibo = null;
        String assinatura = null;
        if (operacaoId != null && !operacaoId.isBlank()) {
            chaveRecibo = usuario + "|" + id + "|" + operacaoId.trim();
            assinatura = tipoNorm + "|" + valor;
        }

        synchronized (relogio) {
            if (chaveRecibo != null) {
                Recibo previo = recibos.get(chaveRecibo);
                if (previo != null) {
                    if (!previo.assinatura().equals(assinatura)) {
                        throw new ResponseStatusException(
                                HttpStatus.BAD_REQUEST,
                                "operacaoId reutilizado com conteudo diferente"
                        );
                    }
                    return new LinkedHashMap<>(previo.resposta());
                }
            }

            Conta conta = contas.get(id);
            if (conta == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada nesta agência.");
            }

            int[] vetorAtual = relogio.copia();
            String relacao = ComparadorVetores.comparar(vetorConhecido, vetorAtual);
            if (!"IGUAIS".equals(relacao)) {
                Map<String, Object> conflito = new LinkedHashMap<>();
                conflito.put("erro", "conflito de versao");
                conflito.put("relacao", relacao);
                conflito.put("vetorConhecido", ComparadorVetores.paraLista(vetorConhecido));
                conflito.put("vetorAtual", ComparadorVetores.paraLista(vetorAtual));
                conflito.put("contaAtual", copiaConta(conta, vetorAtual));
                throw new ConflitoSincronizacaoException(conflito);
            }

            if (tipoNorm.equals("SAQUE") && conta.getDisponivel() < valor) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Saldo insuficiente.");
            }

            if (tipoNorm.equals("DEPOSITO")) {
                conta.setSaldo(conta.getSaldo() + valor);
            } else {
                conta.setSaldo(conta.getSaldo() - valor);
            }

            int[] vetorNovo = relogio.eventoLocal();
            persistir();
            Map<String, Object> detalhes = new LinkedHashMap<>();
            detalhes.put("id", id);
            detalhes.put("tipo", tipoNorm);
            detalhes.put("valor", valor);
            detalhes.put("operacaoId", operacaoId);
            detalhes.put("usuario", usuario);
            detalhes.put("novoSaldo", conta.getSaldo());

            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("conta", copiaConta(conta, vetorNovo));
            resposta.put("vetor", ComparadorVetores.paraLista(vetorNovo));
            resposta.put("mensagem", "sincronizacao aplicada");

            if (chaveRecibo != null) {
                recibos.put(chaveRecibo, new Recibo(assinatura, resposta));
            }
            // Uma falha no log após aplicar o saldo não pode apagar o recibo:
            // o reenvio com o mesmo ID deve reconhecer o efeito já realizado.
            registro.registrar("SINCRONIZACAO_OFFLINE", vetorNovo, detalhes);
            return new LinkedHashMap<>(resposta);
        }
    }

    private Conta exigirConta(int id) {
        Conta conta = contas.get(id);
        if (conta == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada nesta agência.");
        }
        return conta;
    }

    private Conta copiaSimples(Conta conta) {
        Conta copia = new Conta(conta.getId(), conta.getNomeAluno(), conta.getSaldo());
        copia.setReservado(conta.getReservado());
        return copia;
    }

    private Map<String, Object> copiaConta(Conta conta, int[] vetor) {
        Map<String, Object> copia = new LinkedHashMap<>();
        copia.put("id", conta.getId());
        copia.put("nomeAluno", conta.getNomeAluno());
        copia.put("saldo", conta.getSaldo());
        copia.put("reservado", conta.getReservado());
        copia.put("disponivel", conta.getDisponivel());
        copia.put("vetorAtual", ComparadorVetores.paraLista(vetor));
        return copia;
    }

    private record Recibo(String assinatura, Map<String, Object> resposta) {}

    public static class ConflitoSincronizacaoException extends RuntimeException {
        private final Map<String, Object> corpo;

        public ConflitoSincronizacaoException(Map<String, Object> corpo) {
            super("conflito de versao");
            this.corpo = corpo;
        }

        public Map<String, Object> getCorpo() {
            return corpo;
        }
    }
}
