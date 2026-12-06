package com.iceibank.agencia.config;

import com.iceibank.agencia.clock.RelogioVetorial;
import com.iceibank.agencia.log.RegistroEventos;
import com.iceibank.agencia.model.Conta;
import com.iceibank.agencia.persistencia.EstadoDuravel;
import com.iceibank.agencia.security.AutenticacaoInternaFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
public class AgenciaBeansConfig {

    @Bean
    int idAgencia() {
        return ConfigAgencias.resolveIdAgencia();
    }

    @Bean
    EstadoDuravel estadoDuravel(int idAgencia) throws IOException {
        return new EstadoDuravel(idAgencia);
    }

    @Bean
    ConcurrentHashMap<Integer, Conta> contas(EstadoDuravel estado) {
        return estado.getContas();
    }

    @Bean
    RelogioVetorial relogioVetorial(int idAgencia) {
        return new RelogioVetorial(idAgencia, ConfigAgencias.NUMERO_AGENCIAS);
    }

    @Bean
    RegistroEventos registroEventos(int idAgencia) throws IOException {
        return new RegistroEventos("agencia-" + idAgencia);
    }

    @Bean
    @Primary
    RestTemplate restTemplateInterno() {
        return criarRestTemplate(2_000, 2_000);
    }

    @Bean
    @Qualifier("restTemplateLongo")
    RestTemplate restTemplateLongo() {
        // Abaixo dos 10 s do cliente Flutter: a agência de entrada responde antes de o app desistir.
        return criarRestTemplate(2_000, 8_000);
    }

    private RestTemplate criarRestTemplate(int connectMs, int readMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectMs);
        factory.setReadTimeout(readMs);
        RestTemplate rest = new RestTemplate(factory);
        ClientHttpRequestInterceptor token = (request, body, execution) -> {
            if (!ConfigAgencias.TOKEN_INTERNO.isBlank()) {
                request.getHeaders().set(AutenticacaoInternaFilter.HEADER, ConfigAgencias.TOKEN_INTERNO);
            }
            return execution.execute(request, body);
        };
        rest.setInterceptors(List.of(token));
        return rest;
    }
}
