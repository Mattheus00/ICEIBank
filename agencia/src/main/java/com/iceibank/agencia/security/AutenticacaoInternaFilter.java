package com.iceibank.agencia.security;

import com.iceibank.agencia.config.ConfigAgencias;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Protege as rotas que só outras agências deveriam chamar (Bully interno, 2PC e Saga).
 * Valida o segredo compartilhado e concede a autoridade ROLE_INTERNO, exigida pelo
 * SecurityConfig nessas rotas. Um JWT de cliente nunca concede essa autoridade.
 */
@Component
public class AutenticacaoInternaFilter extends OncePerRequestFilter {

    public static final String HEADER = "x-token-interno";
    public static final String ROLE = "INTERNO";

    /** Caminho já decodificado e normalizado pelo container (ex.: "/%32pc" vira "/2pc"). */
    static String caminho(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        String extra = request.getPathInfo();
        String path = (servletPath == null ? "" : servletPath) + (extra == null ? "" : extra);
        return path.isEmpty() ? request.getRequestURI() : path;
    }

    static boolean rotaInterna(HttpServletRequest request) {
        String path = caminho(request);
        if ("GET".equalsIgnoreCase(request.getMethod()) && path.equals("/bully/lider")) {
            return false;
        }
        return path.startsWith("/bully/") || path.startsWith("/2pc/") || path.startsWith("/saga/");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !rotaInterna(request);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String token = request.getHeader(HEADER);
        if (!tokenValido(token)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"erro\":\"Token interno ausente ou inválido.\"}");
            return;
        }
        var auth = new UsernamePasswordAuthenticationToken(
                "agencia-interna",
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + ROLE))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        filterChain.doFilter(request, response);
    }

    private static boolean tokenValido(String token) {
        String esperado = ConfigAgencias.TOKEN_INTERNO;
        if (token == null || esperado.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8),
                esperado.getBytes(StandardCharsets.UTF_8)
        );
    }
}
