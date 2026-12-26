package com.tomato;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.*;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;

@Configuration
class WebConfig implements WebMvcConfigurer {
  final Redis redis;
  final Settings settings;
  final Db db;

  WebConfig(Redis redis, Settings settings, Db db) {
    this.redis = redis;
    this.settings = settings;
    this.db = db;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(
            new HandlerInterceptor() {
              @Override
              public boolean preHandle(
                  HttpServletRequest request, HttpServletResponse response, Object handler)
                  throws Exception {
                if (request.getContentLengthLong() > 65536) {
                  Security.error(response, 413, "BODY_TOO_LARGE");
                  return false;
                }
                var auth = SecurityContextHolder.getContext().getAuthentication();
                if (request.getRequestURI().startsWith("/api/auth/")) {
                  String key =
                      "tomato:auth-limit:"
                          + request.getRemoteAddr()
                          + ":"
                          + Instant.now().getEpochSecond() / 60;
                  Long attempts =
                      redis.lua(
                          "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],120) end; return n",
                          List.of(key));
                  if (attempts != null && attempts > settings.number("AUTH_RATE_LIMIT", 30)) {
                    response.setHeader(
                        "Retry-After", Long.toString(60 - Instant.now().getEpochSecond() % 60));
                    Security.error(response, 429, "RATE_LIMITED");
                    return false;
                  }
                }
                if (auth == null || !(auth.getPrincipal() instanceof Jwt jwt)) return true;
                var users =
                    db.list(
                        "SELECT u.role,r.id AS rider_exists FROM users u LEFT JOIN riders r ON r.id=u.id WHERE u.id=?",
                        jwt.getSubject());
                if (users.isEmpty()
                    || !Objects.equals(users.get(0).get("role"), jwt.getClaimAsString("role"))) {
                  Security.error(response, 401, "UNAUTHORIZED");
                  return false;
                }
                request.setAttribute(
                    "tomato.rider_exists", users.get(0).get("rider_exists") != null);
                if (!settings.flag("RATE_LIMIT_ENABLED", true)) return true;
                String type = request.getRequestURI().endsWith("/location") ? "location" : "api";
                int limit =
                    settings.number(
                        type.equals("location") ? "RATE_LIMIT_LOCATION" : "RATE_LIMIT_API",
                        type.equals("location") ? 120 : 1200);
                long minute = Instant.now().getEpochSecond() / 60;
                Long count =
                    redis.lua(
                        "local n=redis.call('INCR',KEYS[1]); if n==1 then"
                            + " redis.call('EXPIRE',KEYS[1],120) end; return n",
                        List.of("tomato:limit:" + jwt.getSubject() + ":" + type + ":" + minute));
                if (count != null && count > limit) {
                  response.setHeader(
                      "Retry-After", Long.toString(60 - Instant.now().getEpochSecond() % 60));
                  Security.error(response, 429, "RATE_LIMITED");
                  return false;
                }
                return true;
              }
            })
        .addPathPatterns("/api/**");
  }

  @Bean
  OpenAPI openAPI() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Tomato delivery backend")
                .version("1.0.0")
                .description(
                    "Customer-scoped idempotency, signed raw webhooks, transactional asynchronous"
                        + " dispatch. Cancellation is allowed only before pickup. All money uses"
                        + " decimal values in the same currency unit."))
        .components(
            new Components()
                .addSecuritySchemes(
                    "bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")));
  }
}
