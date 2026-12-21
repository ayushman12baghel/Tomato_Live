package com.tomato.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.JwtAuthFilter;
import com.tomato.common.ApiError;
import com.tomato.common.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final ObjectMapper objectMapper;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, ObjectMapper objectMapper) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(this::writeUnauthorized)
                        .accessDeniedHandler(this::writeForbidden))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/health",
                                "/health/**",
                                "/docs",
                                "/docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                "/v3/api-docs/**",
                                "/api/eval/**",
                                "/api/payments/webhook"
                        ).permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private void writeUnauthorized(
            HttpServletRequest request,
            HttpServletResponse response,
            RuntimeException ex
    ) throws IOException {
        Object authError = request.getAttribute(JwtAuthFilter.AUTH_ERROR_ATTR);
        String msg = authError instanceof String s ? s : "Authentication required";
        writeError(response, HttpStatus.UNAUTHORIZED,
                ApiError.of("UNAUTHORIZED", msg, RequestIdFilter.currentId(request)));
    }

    private void writeForbidden(
            HttpServletRequest request,
            HttpServletResponse response,
            RuntimeException ex
    ) throws IOException {
        writeError(response, HttpStatus.FORBIDDEN,
                ApiError.of("FORBIDDEN", "You do not have permission to perform this action",
                        RequestIdFilter.currentId(request)));
    }

    private void writeError(HttpServletResponse response, HttpStatus status, ApiError error) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), error);
    }
}
