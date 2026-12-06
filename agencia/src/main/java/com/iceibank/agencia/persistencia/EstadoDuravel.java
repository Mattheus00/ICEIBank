package com.iceibank.agencia.persistencia;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iceibank.agencia.config.ConfigAgencias;
import com.iceibank.agencia.dospc.Coordenacao;
import com.iceibank.agencia.dospc.Participacao;
import com.iceibank.agencia.model.Conta;
import com.iceibank.agencia.saga.Saga;
import com.iceibank.agencia.saga.SagaEtapa;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Estado que precisa sobreviver a uma queda: contas, reservas, transações 2PC e Sagas.
 * Tudo vive em um único arquivo, gravado de forma atômica (tmp + fsync + rename + fsync do diretório).
 * Se a gravação falhar, a memória volta ao último estado durável, para que nenhuma mudança
 * não gravada fique visível.
 */
public class EstadoDuravel {

    private final Path caminho;
    private final ObjectMapper mapper = new ObjectMapper();

    private final ConcurrentHashMap<Integer, Conta> contas = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Coordenacao> coordenacoes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Participacao> participacoes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Saga> sagas = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SagaEtapa> sagaEtapas = new ConcurrentHashMap<>();

    public EstadoDuravel(int idAgencia) throws IOException {
        this(idAgencia, ConfigAgencias.DATA_DIR);
    }

    public EstadoDuravel(int idAgencia, Path dataDir) throws IOException {
        Files.createDirectories(dataDir);
        this.caminho = dataDir.resolve("estado-agencia-" + idAgencia + ".json");
        carregar();
    }

    public ConcurrentHashMap<Integer, Conta> getContas() {
        return contas;
    }

    public ConcurrentHashMap<String, Coordenacao> getCoordenacoes() {
        return coordenacoes;
    }

    public ConcurrentHashMap<String, Participacao> getParticipacoes() {
        return participacoes;
    }

    public ConcurrentHashMap<String, Saga> getSagas() {
        return sagas;
    }

    public ConcurrentHashMap<String, SagaEtapa> getSagaEtapas() {
        return sagaEtapas;
    }

    public Path getCaminho() {
        return caminho;
    }

    public synchronized void carregar() throws IOException {
        contas.clear();
        coordenacoes.clear();
        participacoes.clear();
        sagas.clear();
        sagaEtapas.clear();
        if (!Files.exists(caminho)) {
            return;
        }
        Map<String, Object> dados = mapper.readValue(caminho.toFile(), new TypeReference<>() {});
        for (List<Object> par : castLista(dados.get("contas"))) {
            contas.put(((Number) par.get(0)).intValue(), mapper.convertValue(par.get(1), Conta.class));
        }
        for (List<Object> par : castLista(dados.get("coordenacoes"))) {
            coordenacoes.put(String.valueOf(par.get(0)), mapper.convertValue(par.get(1), Coordenacao.class));
        }
        for (List<Object> par : castLista(dados.get("participacoes"))) {
            String chave = String.valueOf(par.get(0));
            if (chave.startsWith("SAGA:")) {
                continue; // formato antigo: marcadores de Saga agora ficam em sagaEtapas
            }
            participacoes.put(chave, mapper.convertValue(par.get(1), Participacao.class));
        }
        for (List<Object> par : castLista(dados.get("sagas"))) {
            sagas.put(String.valueOf(par.get(0)), mapper.convertValue(par.get(1), Saga.class));
        }
        for (List<Object> par : castLista(dados.get("sagaEtapas"))) {
            sagaEtapas.put(String.valueOf(par.get(0)), mapper.convertValue(par.get(1), SagaEtapa.class));
        }
    }

    /**
     * Grava o estado atual. Se falhar, recarrega o último arquivo durável (descartando as
     * mudanças em memória ainda não gravadas) e propaga o erro.
     */
    public synchronized void salvar() throws IOException {
        try {
            gravar();
        } catch (IOException | RuntimeException e) {
            try {
                carregar();
            } catch (IOException erroRecarga) {
                e.addSuppressed(erroRecarga);
            }
            throw e;
        }
    }

    private void gravar() throws IOException {
        Map<String, Object> dados = new LinkedHashMap<>();
        dados.put("contas", paraPares(contas));
        dados.put("coordenacoes", paraPares(coordenacoes));
        dados.put("participacoes", paraPares(participacoes));
        dados.put("sagas", paraPares(sagas));
        dados.put("sagaEtapas", paraPares(sagaEtapas));

        Path temporario = Path.of(caminho.toString() + ".tmp");
        ByteBuffer buffer = ByteBuffer.wrap(mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(dados));
        try (FileChannel canal = FileChannel.open(
                temporario,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        )) {
            while (buffer.hasRemaining()) {
                canal.write(buffer);
            }
            canal.force(true);
        }
        // Sem fallback não atômico: se o rename atômico não for suportado, a gravação falha.
        Files.move(temporario, caminho, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        sincronizarDiretorio();
    }

    /** Torna o rename durável no Linux (container). Windows não permite abrir diretório: ignora. */
    private void sincronizarDiretorio() {
        Path dir = caminho.toAbsolutePath().getParent();
        if (dir == null) {
            return;
        }
        try (FileChannel canal = FileChannel.open(dir, StandardOpenOption.READ)) {
            canal.force(true);
        } catch (IOException | UnsupportedOperationException ignorado) {
            // plataforma sem suporte a fsync de diretório
        }
    }

    private static <K, V> List<List<Object>> paraPares(Map<K, V> mapa) {
        List<List<Object>> pares = new ArrayList<>(mapa.size());
        for (Map.Entry<K, V> e : mapa.entrySet()) {
            pares.add(List.of(e.getKey(), e.getValue()));
        }
        return pares;
    }

    @SuppressWarnings("unchecked")
    private static List<List<Object>> castLista(Object valor) {
        if (valor == null) {
            return List.of();
        }
        return (List<List<Object>>) valor;
    }
}
