package org.example.service.order;

import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;

import static org.example.service.order.RequestFields.required;
import static org.example.service.order.RequestFields.trimToNull;

/** Ăn tại chỗ: cần số bàn, không nhận thông tin giao hàng, không COD; PROCESSING → COMPLETED. */
final class DineInPolicy implements OrderTypePolicy {
    static final DineInPolicy INSTANCE = new DineInPolicy();

    private DineInPolicy() {}

    @Override public OrderType type() { return OrderType.DINE_IN; }

    @Override public CreateOrderRequest normalize(CreateOrderRequest input) {
        if (input.recipientName() != null || input.shippingPhone() != null || input.shippingAddress() != null
                || input.paymentMethod() == PaymentMethod.COD)
            throw BusinessException.invalid("VALIDATION_ERROR", "DINE_IN không nhận thông tin giao hàng hoặc thanh toán COD.");
        return new CreateOrderRequest(OrderType.DINE_IN, required(input.tableNumber(), "tableNumber"),
                null, null, null, input.paymentMethod(), trimToNull(input.note()));
    }

    @Override public OrderStatus statusAfterProcessing() { return OrderStatus.COMPLETED; }
}
