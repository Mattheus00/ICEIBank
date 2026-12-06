package com.iceibank.agencia.saga;

/**
 * Estado persistido de uma Saga coordenada por esta agência.
 * Estados: INICIADA, DEBITADO, PENDENTE_CREDITO, CONCLUIDA, COMPENSANDO, COMPENSADA, ABORTADA.
 */
public class Saga {

    private String txId;
    private int idOrigem;
    private int idDestino;
    private double valor;
    private String estado;
    private String motivo;

    public Saga() {}

    public Saga(String txId, int idOrigem, int idDestino, double valor, String estado) {
        this.txId = txId;
        this.idOrigem = idOrigem;
        this.idDestino = idDestino;
        this.valor = valor;
        this.estado = estado;
    }

    public String getTxId() { return txId; }
    public void setTxId(String txId) { this.txId = txId; }
    public int getIdOrigem() { return idOrigem; }
    public void setIdOrigem(int idOrigem) { this.idOrigem = idOrigem; }
    public int getIdDestino() { return idDestino; }
    public void setIdDestino(int idDestino) { this.idDestino = idDestino; }
    public double getValor() { return valor; }
    public void setValor(double valor) { this.valor = valor; }
    public String getEstado() { return estado; }
    public void setEstado(String estado) { this.estado = estado; }
    public String getMotivo() { return motivo; }
    public void setMotivo(String motivo) { this.motivo = motivo; }
}
