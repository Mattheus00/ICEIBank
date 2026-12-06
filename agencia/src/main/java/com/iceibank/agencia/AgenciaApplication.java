package com.iceibank.agencia;

import com.iceibank.agencia.config.ConfigAgencias;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

@SpringBootApplication(exclude = {
        UserDetailsServiceAutoConfiguration.class,
        RabbitAutoConfiguration.class
})
public class AgenciaApplication {

    public static void main(String[] args) {
        if (ConfigAgencias.TOKEN_INTERNO.isBlank()) {
            System.err.println("Defina TOKEN_INTERNO (segredo compartilhado entre as agências).");
            System.exit(1);
        }

        int idAgencia = ConfigAgencias.resolveIdAgencia();
        if (idAgencia < 0 || idAgencia >= ConfigAgencias.NUMERO_AGENCIAS) {
            System.err.println("Defina AGENCIA_ID com 0, 1 ou 2.");
            System.exit(1);
        }

        int porta = ConfigAgencias.portaDaAgencia(idAgencia);
        System.setProperty("server.port", String.valueOf(porta));
        System.setProperty("iceibank.agencia-id", String.valueOf(idAgencia));

        System.out.println("[Agência " + idAgencia + "] iniciando na porta " + porta);
        System.out.println("[Agência " + idAgencia + "] DATA_DIR=" + ConfigAgencias.DATA_DIR);
        SpringApplication.run(AgenciaApplication.class, args);
    }
}
