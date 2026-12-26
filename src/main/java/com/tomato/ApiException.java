package com.tomato;

import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

class ApiException extends RuntimeException {
  final int status;
  final String code;

  ApiException(int status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  static void check(boolean condition, int status, String code, String message) {
    if (!condition) throw new ApiException(status, code, message);
  }
}

@RestControllerAdvice
class Errors {
  @ExceptionHandler(ApiException.class)
  ResponseEntity<?> api(ApiException e) {
    return response(e.status, e.code, e.getMessage());
  }

  @ExceptionHandler({
    org.springframework.web.bind.MethodArgumentNotValidException.class,
    jakarta.validation.ConstraintViolationException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingRequestHeaderException.class,
    org.springframework.web.method.annotation.HandlerMethodValidationException.class
  })
  ResponseEntity<?> validation(Exception e) {
    return response(422, "VALIDATION_ERROR", "Invalid or missing request field");
  }

  @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
  ResponseEntity<?> malformed(Exception e) {
    return response(400, "INVALID_JSON", "Malformed JSON request");
  }

  @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
  ResponseEntity<?> conflict(Exception e) {
    return response(409, "CONFLICT", "Database invariant rejected this operation");
  }

  @ExceptionHandler(org.springframework.dao.TransientDataAccessException.class)
  ResponseEntity<?> retry(Exception e) {
    return ResponseEntity.status(503)
        .header("Retry-After", "1")
        .body(
            Map.of(
                "error", Map.of("code", "RETRY", "message", "Transient conflict; retry request")));
  }

  @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
  ResponseEntity<?> missing(Exception e) {
    return response(404, "NOT_FOUND", "Route not found");
  }

  @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
  ResponseEntity<?> method(Exception e) {
    return response(405, "METHOD_NOT_ALLOWED", "Method not allowed");
  }

  @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
  ResponseEntity<?> mediaType(Exception e) {
    return response(415, "UNSUPPORTED_MEDIA_TYPE", "Content-Type must be application/json");
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<?> other(Exception e) {
    org.slf4j.LoggerFactory.getLogger(Errors.class)
        .error("request_failed type={}", e.getClass().getSimpleName());
    return response(500, "INTERNAL_ERROR", "Internal server error");
  }

  private ResponseEntity<?> response(int status, String code, String message) {
    return ResponseEntity.status(status)
        .body(
            Map.of(
                "error",
                Map.of(
                    "code", code, "message", message, "request_id", UUID.randomUUID().toString())));
  }
}
