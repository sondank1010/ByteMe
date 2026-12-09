package org.example.service.order;

import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;

import static org.example.service.order.RequestFields.required;
import static org.example.service.order.RequestFields.trimToNull;

/** Giao hàng: cần người nhận, SĐT, địa chỉ; không số bàn, không CASH; PROCESSING → SHIPPING. */
final class DeliveryPolicy implements OrderTypePolicy {
    static final DeliveryPolicy INSTANCE = new DeliveryPolicy();

    private DeliveryPolicy() {}

    @Override public OrderType type() { return OrderType.DELIVERY; }

    @Override public CreateOrderRequest normalize(CreateOrderRequest input) {
        if (input.tableNumber() != null || input.paymentMethod() == PaymentMethod.CASH)
            throw BusinessException.invalid("VALIDATION_ERROR", "DELIVERY không nhận tableNumber hoặc thanh toán CASH.");
        return new CreateOrderRequest(OrderType.DELIVERY, null, required(input.recipientName(), "recipientName"),
                required(input.shippingPhone(), "shippingPhone"), required(input.shippingAddress(), "shippingAddress"),
                input.paymentMethod(), trimToNull(input.note()));
    }

    @Override public OrderStatus statusAfterProcessing() { return OrderStatus.SHIPPING; }
}
