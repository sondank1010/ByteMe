package org.example.service.order;

import org.example.entity.OrderStatus;

/** A null previous status represents a newly created order. */
public record OrderEvent(long orderId, OrderStatus previousStatus, OrderStatus status) {
}
