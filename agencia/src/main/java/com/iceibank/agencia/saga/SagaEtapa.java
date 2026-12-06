package com.iceibank.agencia.saga;

/**
 * Passo de Saga já aplicado nesta agência (marcador de idempotência).
 * Tipos: DEBITO, CREDITO, ESTORNO e CANCELAMENTO (estorno pedido antes de qualquer débito).
 */
public class SagaEtapa {

    private String protocolo = "SAGA";
    private String txId;
    private String tipo;
    private int idConta;
    private double valor;

    public SagaEtapa() {}

    public SagaEtapa(String txId, String tipo, int idConta, double valor) {
        this.txId = txId;
        this.tipo = tipo;
        this.idConta = idConta;
        this.valor = valor;
    }

    public String getProtocolo() { return protocolo; }
    public void setProtocolo(String protocolo) { this.protocolo = protocolo; }
    public String getTxId() { return txId; }
    public void setTxId(String txId) { this.txId = txId; }
    public String getTipo() { return tipo; }
    public void setTipo(String tipo) { this.tipo = tipo; }
    public int getIdConta() { return idConta; }
    public void setIdConta(int idConta) { this.idConta = idConta; }
    public double getValor() { return valor; }
    public void setValor(double valor) { this.valor = valor; }
}
