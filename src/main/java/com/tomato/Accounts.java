package com.tomato;

import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class Accounts implements ApplicationRunner {
  record Register(
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Size(min = 12, max = 72) String password,
      String role) {}

  record Login(
      @NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 72) String password) {}

  @com.fasterxml.jackson.databind.annotation.JsonNaming(
      com.fasterxml.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Session(String id, String role, String token, long expiresIn) {}

  final Db db;
  final Tokens tokens;
  final Settings settings;
  final BCryptPasswordEncoder passwords;
  final String dummy;

  Accounts(Db db, Tokens tokens, Settings settings, BCryptPasswordEncoder passwords) {
    this.db = db;
    this.tokens = tokens;
    this.settings = settings;
    this.passwords = passwords;
    dummy =
        db.performance.measure(
            "bcrypt.dummy", () -> passwords.encode(UUID.randomUUID().toString()));
  }

  Session register(Register input) {
    ApiException.check(
        input.role() == null || input.role().equals("CUSTOMER"),
        403,
        "FORBIDDEN",
        "Public registration creates CUSTOMER accounts only");
    validPassword(input.password());
    String hash =
        db.performance.measure("bcrypt.register", () -> passwords.encode(input.password()));
    String id = Db.id();
    try {
      db.transaction(
          () -> {
            db.update(
                "INSERT INTO users(id,role,email,password_hash) VALUES(?,'CUSTOMER',?,?)",
                id,
                normalize(input.email()),
                hash);
            return null;
          });
    } catch (org.springframework.dao.DuplicateKeyException e) {
      throw new ApiException(409, "ACCOUNT_EXISTS", "An account with that email already exists");
    }
    return session(id, "CUSTOMER");
  }

  Session login(Login input) {
    ApiException.check(
        input.password().getBytes(StandardCharsets.UTF_8).length <= 72,
        422,
        "VALIDATION_ERROR",
        "Password exceeds BCrypt's 72-byte limit");
    var rows =
        db.list(
            "SELECT id,role,password_hash FROM users WHERE lower(email)=?",
            normalize(input.email()));
    String hash = rows.isEmpty() ? dummy : Db.str(rows.get(0), "password_hash");
    boolean matches =
        db.performance.measure(
            "bcrypt.login", () -> passwords.matches(input.password(), hash == null ? dummy : hash));
    ApiException.check(
        matches && !rows.isEmpty() && hash != null,
        401,
        "INVALID_CREDENTIALS",
        "Email or password is incorrect");
    return session(Db.str(rows.get(0), "id"), Db.str(rows.get(0), "role"));
  }

  Session session(String id, String role) {
    return new Session(id, role, tokens.issue(id, role), 86400);
  }

  static String normalize(String email) {
    return email.trim().toLowerCase(Locale.ROOT);
  }

  static void validPassword(String password) {
    ApiException.check(
        password != null
            && password.length() >= 12
            && password.getBytes(StandardCharsets.UTF_8).length <= 72,
        422,
        "VALIDATION_ERROR",
        "Password must contain at least 12 characters and at most 72 UTF-8 bytes");
  }

  void bootstrap() {
    if (!settings.flag("ADMIN_BOOTSTRAP_ENABLED", false)) return;
    String email = normalize(settings.text("ADMIN_EMAIL", "")),
        password = settings.text("ADMIN_PASSWORD", "");
    if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || email.length() > 254)
      throw new IllegalStateException("A valid ADMIN_EMAIL is required for admin bootstrap");
    validPassword(password);
    String hash = db.performance.measure("bcrypt.bootstrap", () -> passwords.encode(password));
    db.transaction(
        () -> {
          db.update(
              "INSERT INTO users(id,role,email,password_hash) VALUES(?,'ADMIN',?,?) ON CONFLICT DO NOTHING",
              Db.id(),
              email,
              hash);
          var existing =
              db.one("SELECT role FROM users WHERE lower(email)=? FOR NO KEY UPDATE", email);
          if (!"ADMIN".equals(existing.get("role")))
            throw new IllegalStateException("Admin bootstrap email belongs to a non-admin account");
          return null;
        });
  }

  @Override
  public void run(ApplicationArguments args) {
    bootstrap();
  }
}

@Configuration
class Passwords {
  @Bean
  BCryptPasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder(12);
  }
}
