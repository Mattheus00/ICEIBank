package com.iceibank.agencia.dospc;

import java.util.ArrayList;
import java.util.List;

public class Coordenacao {

    private String txId;
    private String estado;
    private String decisao;
    private List<ParticipanteCoord> participantes = new ArrayList<>();

    public Coordenacao() {}

    public String getTxId() {
        return txId;
    }

    public void setTxId(String txId) {
        this.txId = txId;
    }

    public String getEstado() {
        return estado;
    }

    public void setEstado(String estado) {
        this.estado = estado;
    }

    public String getDecisao() {
        return decisao;
    }

    public void setDecisao(String decisao) {
        this.decisao = decisao;
    }

    public List<ParticipanteCoord> getParticipantes() {
        return participantes;
    }

    public void setParticipantes(List<ParticipanteCoord> participantes) {
        this.participantes = participantes;
    }
}
