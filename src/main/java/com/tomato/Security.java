package com.tomato;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.stereotype.Component;

@Configuration
class Security {
  @Bean
  SecretKeySpec key(Settings s) {
    String secret = s.text("JWT_SECRET", "");
    if (secret.getBytes(StandardCharsets.UTF_8).length < 32)
      throw new IllegalStateException("JWT_SECRET must contain at least 32 bytes");
    return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }

  @Bean
  JwtDecoder decoder(SecretKeySpec key, Performance performance) {
    var d = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    d.setJwtValidator(
        new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(java.time.Duration.ZERO),
            new JwtIssuerValidator("tomato"),
            new JwtClaimValidator<java.time.Instant>("exp", java.util.Objects::nonNull)));
    return token -> performance.measure("jwt.verify", () -> d.decode(token));
  }

  @Bean
  JwtEncoder encoder(SecretKeySpec key) {
    return new NimbusJwtEncoder(new ImmutableSecret<>(key));
  }

  @Bean
  SecurityFilterChain chain(HttpSecurity http) throws Exception {
    return http.csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/",
                        "/docs",
                        "/swagger-ui/**",
                        "/v3/api-docs/**",
                        "/actuator/health/**",
                        "/api/eval/actors",
                        "/api/auth/register",
                        "/api/auth/login",
                        "/api/payments/webhook")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(
            o ->
                o.jwt(j -> {}).authenticationEntryPoint((q, r, e) -> error(r, 401, "UNAUTHORIZED")))
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint((q, r, x) -> error(r, 401, "UNAUTHORIZED"))
                    .accessDeniedHandler((q, r, x) -> error(r, 403, "FORBIDDEN")))
        .build();
  }

  static void error(HttpServletResponse r, int code, String name) throws java.io.IOException {
    r.setStatus(code);
    r.setContentType("application/json");
    r.getWriter()
        .write(
            "{\"error\":{\"code\":\""
                + name
                + "\",\"message\":\"Access denied\",\"request_id\":\""
                + java.util.UUID.randomUUID()
                + "\"}}");
  }
}

@Component
class Tokens {
  private final JwtEncoder encoder;
  private final Performance performance;

  Tokens(JwtEncoder encoder, Performance performance) {
    this.encoder = encoder;
    this.performance = performance;
  }

  String issue(String id, String role) {
    return performance.measure("jwt.issue", () -> encode(id, role));
  }

  private String encode(String id, String role) {
    var now = Instant.now();
    return encoder
        .encode(
            JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder()
                    .issuer("tomato")
                    .subject(id)
                    .claim("role", role)
                    .issuedAt(now)
                    .expiresAt(now.plusSeconds(86400))
                    .build()))
        .getTokenValue();
  }
}

record Actor(String id, String role, Instant expires) {
  static Actor of(Jwt jwt) {
    return new Actor(jwt.getSubject(), jwt.getClaimAsString("role"), jwt.getExpiresAt());
  }

  void require(String... roles) {
    if (!java.util.Arrays.asList(roles).contains(role))
      throw new ApiException(403, "FORBIDDEN", "Role cannot perform this operation");
  }

  void rider(String rider) {
    require("RIDER", "ADMIN");
    if (!role.equals("ADMIN") && !id.equals(rider))
      throw new ApiException(403, "FORBIDDEN", "Cannot access another rider");
  }

  void owns(java.util.Map<String, Object> o) {
    if (role.equals("ADMIN")) return;
    String field =
        switch (role) {
          case "CUSTOMER" -> "customer_id";
          case "RESTAURANT" -> "restaurant_id";
          case "RIDER" -> "rider_id";
          default -> "";
        };
    if (!id.equals(o.get(field)))
      throw new ApiException(403, "FORBIDDEN", "Order belongs to another actor");
  }
}
