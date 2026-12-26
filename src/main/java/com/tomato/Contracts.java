package com.tomato;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;

class Contracts {
  record Point(
      @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
      @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}

  record Create(
      @NotBlank @Size(max = 36) String restaurantId,
      @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal total,
      @Min(1) @Max(20) Integer units,
      @Valid @NotNull Point deliveryLocation) {
    int load() {
      return units == null ? 1 : units;
    }
  }

  record Status(
      @NotBlank @Pattern(regexp = "PLACED|ACCEPTED|READY|PICKED_UP|DELIVERED|CANCELLED")
          String status) {}

  record Eval(
      @Min(0) @Max(500) int riders,
      @Min(0) @Max(500) int restaurants,
      @Min(0) @Max(500) int customers,
      @Valid @NotNull Point near,
      @Min(1) @Max(20) Integer riderCapacity) {
    int capacity() {
      return riderCapacity == null ? 2 : riderCapacity;
    }
  }

  record Ask(
      @NotBlank @Size(max = 36) String orderId, @NotBlank @Size(max = 1000) String question) {}
}
