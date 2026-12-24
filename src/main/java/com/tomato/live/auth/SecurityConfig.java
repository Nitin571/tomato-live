package com.tomato.live.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.tomato.live.common.ErrorBody;
import com.tomato.live.config.TomatoProperties;
import com.tomato.live.serverless.KeepAwake;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http, ObjectMapper json, RateLimitFilter rateLimit) throws Exception {
        var unauthorized = (org.springframework.security.web.AuthenticationEntryPoint) (req, res, e) ->
                write(res, json, 401, "UNAUTHORIZED", "A valid Bearer token is required");
        var forbidden = (org.springframework.security.web.access.AccessDeniedHandler) (req, res, e) ->
                write(res, json, 403, "FORBIDDEN", "Your role cannot do this");
        return http
                .csrf(c -> c.disable())           // no cookies are used, so CSRF does not apply
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/", "/index.html", "/favicon.svg", "/assets/**", "/docs", "/docs/**", "/swagger-ui/**", "/openapi.json", "/openapi.json/**",
                                "/actuator/health/**", "/actuator/health", "/error").permitAll()
                        .requestMatchers("/api/auth/**", "/api/eval/**", "/api/payments/webhook",
                                KeepAwake.PATH, "/api/restaurants", "/api/config").permitAll()
                        .requestMatchers("/api/ops/**").hasRole("ADMIN")
                        .requestMatchers("/api/riders/**").hasAnyRole("RIDER", "ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .bearerTokenResolver(tokenResolver())
                        .jwt(j -> j.jwtAuthenticationConverter(SecurityConfig::toAuthentication))
                        .authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .addFilterAfter(rateLimit, BearerTokenAuthenticationFilter.class)
                .build();
    }

    private static AbstractAuthenticationToken toAuthentication(Jwt jwt) {
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + jwt.getClaimAsString("role"))));
    }

    /** Browsers' EventSource cannot send headers, so the tracking stream alone also accepts ?token=. */
    private static BearerTokenResolver tokenResolver() {
        var header = new DefaultBearerTokenResolver();
        return req -> {
            // A stale token must not break public endpoints such as login or the signed webhook.
            String path = req.getRequestURI();
            if (path.startsWith("/api/auth/") || path.startsWith("/api/eval/") || path.equals("/api/payments/webhook")
                    || path.equals(KeepAwake.PATH) || path.equals("/api/restaurants") || path.equals("/api/config")) return null;
            String token = header.resolve(req);
            return token == null && path.endsWith("/track") ? req.getParameter("token") : token;
        };
    }

    private static void write(HttpServletResponse res, ObjectMapper json, int status, String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(res.getOutputStream(), ErrorBody.of(code, message, List.of()));
    }

    @Bean
    SecretKey jwtKey(TomatoProperties props) {
        byte[] key;
        if (props.jwtSecret() == null || props.jwtSecret().isBlank()) {
            if (props.serverless().enabled())      // several copies of the app must accept each other's tokens
                throw new IllegalStateException("Set JWT_SECRET (32 or more random characters) in the hosting settings");
            LoggerFactory.getLogger(SecurityConfig.class).warn("JWT_SECRET is not set: using a random key, tokens stop working after a restart");
            key = new byte[32];
            new SecureRandom().nextBytes(key);
        } else {
            key = props.jwtSecret().getBytes(StandardCharsets.UTF_8);
            if (key.length < 32) throw new IllegalStateException("JWT_SECRET must be at least 32 characters");
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        return NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
