package com.iceibank.agencia.dospc;

public class ParticipanteCoord {

    private int agencia;
    private Operacao operacao;
    private String voto;
    private String motivo;
    private boolean confirmou;

    public ParticipanteCoord() {}

    public ParticipanteCoord(int agencia, Operacao operacao) {
        this.agencia = agencia;
        this.operacao = operacao;
    }

    public int getAgencia() {
        return agencia;
    }

    public void setAgencia(int agencia) {
        this.agencia = agencia;
    }

    public Operacao getOperacao() {
        return operacao;
    }

    public void setOperacao(Operacao operacao) {
        this.operacao = operacao;
    }

    public String getVoto() {
        return voto;
    }

    public void setVoto(String voto) {
        this.voto = voto;
    }

    public String getMotivo() {
        return motivo;
    }

    public void setMotivo(String motivo) {
        this.motivo = motivo;
    }

    public boolean isConfirmou() {
        return confirmou;
    }

    public void setConfirmou(boolean confirmou) {
        this.confirmou = confirmou;
    }
}
