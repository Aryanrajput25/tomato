package com.tomato;

import jakarta.persistence.*;
import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;

@Entity
@Table(name = "orders")
class OrderEntity {
  @Id
  @Column(length = 36)
  String id;

  @Column(nullable = false, precision = 12, scale = 2)
  BigDecimal total;

  @Column(length = 20, nullable = false)
  String status;

  protected OrderEntity() {}
}

interface OrderRepository extends JpaRepository<OrderEntity, String> {}
