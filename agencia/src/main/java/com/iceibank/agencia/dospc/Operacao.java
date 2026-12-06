package com.iceibank.agencia.dospc;

public class Operacao {

    private String tipo;
    private int idConta;
    private double valor;

    public Operacao() {}

    public Operacao(String tipo, int idConta, double valor) {
        this.tipo = tipo;
        this.idConta = idConta;
        this.valor = valor;
    }

    public String getTipo() {
        return tipo;
    }

    public void setTipo(String tipo) {
        this.tipo = tipo;
    }

    public int getIdConta() {
        return idConta;
    }

    public void setIdConta(int idConta) {
        this.idConta = idConta;
    }

    public double getValor() {
        return valor;
    }

    public void setValor(double valor) {
        this.valor = valor;
    }
}
