package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.dto.OrderPage;
import org.example.entity.*;
import org.example.repository.OrderRepository;
import org.example.service.order.OrderFactory;
import org.example.service.order.OrderState;
import org.example.service.order.OrderTypePolicy;
import org.example.shared.api.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class OrderService {
    // Default queue excludes finished orders.
    private static final List<OrderStatus> EMPLOYEE_QUEUE =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PROCESSING, OrderStatus.SHIPPING);

    private final OrderRepository orders;
    private final CartService cartService;
    private final FoodService foodService;
    private final Clock clock;

    /**
     * Checkout trong một transaction, thứ tự khóa cố định để không deadlock:
     * 1) chuẩn hóa request theo loại đơn (Strategy) trước khi chạm DB;
     * 2) khóa giỏ (FOR UPDATE) → chống double-submit;
     * 3) giữ hàng bằng UPDATE nguyên tử theo id tăng dần → không oversell, không lost update;
     * 4) dựng đơn (Factory) từ snapshot → lưu → dọn giỏ bằng một câu DELETE.
     */
    @Transactional
    public OrderDto create(long customerId, CreateOrderRequest request) {
        CreateOrderRequest input = OrderTypePolicy.of(request.orderType()).normalize(request);
        Map<Long, Integer> cart = cartService.lockItemsForCheckout(customerId);
        if (cart.isEmpty()) throw BusinessException.invalid("EMPTY_CART", "Giỏ hàng đang rỗng.");

        Map<Long, FoodDto> foods = foodService.reserveAll(cart);
        Order saved = orders.save(OrderFactory.fromCart(customerId, input, cart, foods, now()));
        cartService.clearCart(customerId);
        return OrderDto.fromEntity(saved);
    }

    @Transactional(readOnly = true)
    public OrderPage list(long userId, Role role, OrderStatus status, OrderType type, int page, int size) {
        // Check page bounds and prevent offset overflow.
        if (page < 0 || size < 1 || size > 100 || page > Integer.MAX_VALUE / size) {
            throw BusinessException.invalid("VALIDATION_ERROR", "page >= 0; size từ 1 đến 100.");
        }
        List<OrderStatus> statuses;
        if (status != null) statuses = List.of(status);
        else if (role == Role.EMPLOYEE) statuses = EMPLOYEE_QUEUE;
        else statuses = List.of(OrderStatus.values());
        // Customers only see their own orders.
        Long ownerId = role == Role.CUSTOMER ? userId : null;

        List<OrderDto> content = orders.findPage(ownerId, statuses, type, page, size).stream()
                .map(OrderDto::fromEntity).toList();
        return new OrderPage(content, page, size, orders.countMatching(ownerId, statuses, type));
    }

    @Transactional(readOnly = true)
    public OrderDto get(long userId, Role role, long orderId) {
        Order order = orders.findById(orderId).orElseThrow(OrderService::orderNotFound);
        if (role == Role.CUSTOMER) requireOwner(order, userId);
        return OrderDto.fromEntity(order);
    }

    @Transactional
    public OrderDto cancel(long customerId, long orderId) {
        Order order = orders.findForUpdate(orderId).orElseThrow(OrderService::orderNotFound);
        requireOwner(order, customerId);
        // Khách chỉ được hủy khi trạng thái hiện tại cho phép (PENDING).
        if (!OrderState.of(order.getStatus()).cancellableByCustomer()) throw invalidTransition();
        return OrderDto.fromEntity(moveTo(order, OrderStatus.CANCELLED, customerId));
    }

    @Transactional
    public OrderDto confirm(long employeeId, long orderId) {
        return updateStatus(employeeId, orderId, OrderStatus.CONFIRMED);
    }

    @Transactional
    public OrderDto updateStatus(long employeeId, long orderId, OrderStatus next) {
        if (next == OrderStatus.PENDING)
            throw BusinessException.invalid("VALIDATION_ERROR", "Không thể chuyển đơn về PENDING.");
        // Khóa hàng orders: hai thao tác đổi trạng thái trên cùng một đơn chạy tuần tự.
        Order order = orders.findForUpdate(orderId).orElseThrow(OrderService::orderNotFound);
        return OrderDto.fromEntity(moveTo(order, next, employeeId));
    }

    // State quyết định chuyển hợp lệ và metadata; ở đây chỉ còn tác dụng phụ ra ngoài (hoàn tồn kho).
    private Order moveTo(Order order, OrderStatus next, long actorId) {
        if (!OrderState.transition(order, next, actorId, now())) throw invalidTransition();
        if (OrderState.of(next).releasesStock()) {
            Map<Long, Integer> reserved = new LinkedHashMap<>();
            order.getItems().forEach(item -> reserved.merge(item.getFoodId(), item.getQuantity(), Integer::sum));
            foodService.releaseAll(reserved);
        }
        return order;
    }

    private static void requireOwner(Order order, long customerId) {
        if (!order.getUserId().equals(customerId))
            throw BusinessException.forbidden("FORBIDDEN", "Đơn hàng không thuộc khách hàng hiện tại.");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static BusinessException orderNotFound() {
        return BusinessException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    private static BusinessException invalidTransition() {
        return BusinessException.conflict("INVALID_ORDER_TRANSITION", "Không thể chuyển trạng thái đơn hàng.");
    }
}
