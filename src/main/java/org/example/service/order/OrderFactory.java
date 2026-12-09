package org.example.service.order;

import org.example.dto.CreateOrderRequest;
import org.example.dto.FoodDto;
import org.example.entity.Order;
import org.example.entity.OrderItem;
import org.example.entity.OrderStatus;

import java.time.Instant;
import java.util.Map;

/**
 * Factory: dựng một đơn PENDING hoàn chỉnh từ giỏ hàng đã khóa và snapshot món đã giữ hàng.
 * Tách khỏi OrderService để luồng checkout chỉ còn điều phối (khóa giỏ → giữ hàng → dựng → lưu → dọn giỏ)
 * và cách dựng đơn (snapshot tên/giá, thứ tự món theo giỏ) được test độc lập, không cần DB.
 */
public final class OrderFactory {
    private OrderFactory() {}

    /**
     * @param request đã chuẩn hóa bởi {@link OrderTypePolicy#normalize}
     * @param cart    foodId → số lượng, theo thứ tự món trong giỏ
     * @param foods   snapshot tên/giá từ lúc giữ hàng
     */
    public static Order fromCart(long customerId, CreateOrderRequest request, Map<Long, Integer> cart,
                                 Map<Long, FoodDto> foods, Instant now) {
        Order order = Order.builder()
                .userId(customerId)
                .orderType(request.orderType())
                .status(OrderStatus.PENDING)
                .tableNumber(request.tableNumber())
                .recipientName(request.recipientName())
                .shippingPhone(request.shippingPhone())
                .shippingAddress(request.shippingAddress())
                .paymentMethod(request.paymentMethod())
                .note(request.note())
                .createdAt(now)
                .updatedAt(now)
                .build();
        cart.forEach((foodId, quantity) -> {
            FoodDto food = foods.get(foodId);
            order.getItems().add(OrderItem.builder()
                    .order(order)
                    .foodId(foodId)
                    .foodName(food.name())
                    .unitPrice(food.price())
                    .quantity(quantity)
                    .build());
        });
        return order;
    }
}
