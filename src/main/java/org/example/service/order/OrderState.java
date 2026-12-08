package org.example.service.order;

import org.example.entity.Order;
import org.example.entity.OrderStatus;

import java.time.Instant;

/**
 * State: mỗi trạng thái đơn tự biết được chuyển sang đâu và làm gì khi được vào,
 * thay cho {@code switch} trong canMove và chuỗi {@code if (next == ...)} trong moveTo.
 * Phần phụ thuộc loại đơn (sau PROCESSING đi đâu) hỏi {@link OrderTypePolicy}.
 */
public sealed interface OrderState {

    OrderStatus status();

    boolean canMoveTo(OrderStatus next, OrderTypePolicy policy);

    /** Ghi metadata khi đơn bước vào trạng thái này (người xác nhận, mốc thời gian...). */
    default void enter(Order order, long actorId, Instant now) {}

    /** Vào trạng thái này thì phải trả lại tồn kho đã giữ. */
    default boolean releasesStock() { return false; }

    /** Khách hàng có được tự hủy đơn ở trạng thái này không. */
    default boolean cancellableByCustomer() { return false; }

    static OrderState of(OrderStatus status) {
        return switch (status) {
            case PENDING -> Pending.INSTANCE;
            case CONFIRMED -> Confirmed.INSTANCE;
            case PROCESSING -> Processing.INSTANCE;
            case SHIPPING -> Shipping.INSTANCE;
            case COMPLETED -> Completed.INSTANCE;
            case CANCELLED -> Cancelled.INSTANCE;
        };
    }

    /** Chuyển đơn sang {@code next}: trả false (không đổi gì) nếu không hợp lệ. */
    static boolean transition(Order order, OrderStatus next, long actorId, Instant now) {
        OrderState current = of(order.getStatus());
        if (!current.canMoveTo(next, OrderTypePolicy.of(order.getOrderType()))) return false;
        OrderState target = of(next);
        target.enter(order, actorId, now);
        order.setStatus(next);
        order.setUpdatedAt(now);
        return true;
    }

    final class Pending implements OrderState {
        static final Pending INSTANCE = new Pending();
        private Pending() {}
        @Override public OrderStatus status() { return OrderStatus.PENDING; }
        @Override public boolean canMoveTo(OrderStatus next, OrderTypePolicy policy) {
            return next == OrderStatus.CONFIRMED || next == OrderStatus.CANCELLED;
        }
        @Override public boolean cancellableByCustomer() { return true; }
    }

    final class Confirmed implements OrderState {
        static final Confirmed INSTANCE = new Confirmed();
        private Confirmed() {}
        @Override public OrderStatus status() { return OrderStatus.CONFIRMED; }
        @Override public boolean canMoveTo(OrderStatus next, OrderTypePolicy policy) {
            return next == OrderStatus.PROCESSING || next == OrderStatus.CANCELLED;
        }
        @Override public void enter(Order order, long actorId, Instant now) {
            order.setConfirmedBy(actorId);
            order.setConfirmedAt(now);
        }
    }

    final class Processing implements OrderState {
        static final Processing INSTANCE = new Processing();
        private Processing() {}
        @Override public OrderStatus status() { return OrderStatus.PROCESSING; }
        @Override public boolean canMoveTo(OrderStatus next, OrderTypePolicy policy) {
            return next == OrderStatus.CANCELLED || next == policy.statusAfterProcessing();
        }
    }

    final class Shipping implements OrderState {
        static final Shipping INSTANCE = new Shipping();
        private Shipping() {}
        @Override public OrderStatus status() { return OrderStatus.SHIPPING; }
        @Override public boolean canMoveTo(OrderStatus next, OrderTypePolicy policy) {
            return next == OrderStatus.COMPLETED;
        }
    }

    final class Completed implements OrderState {
        static final Completed INSTANCE = new Completed();
        private Completed() {}
        @Override public OrderStatus status() { return OrderStatus.COMPLETED; }
        @Override public boolean canMoveTo(OrderStatus next, OrderTypePolicy policy) { return false; }
        @Override public void enter(Order order, long actorId, Instant now) { order.setCompletedAt(now); }
    }

    final class Cancelled implements OrderState {
        static final Cancelled INSTANCE = new Cancelled();
        private Cancelled() {}
        @Override public OrderStatus status() { return OrderStatus.CANCELLED; }
        @Override public boolean canMoveTo(OrderStatus next, OrderTypePolicy policy) { return false; }
        @Override public void enter(Order order, long actorId, Instant now) { order.setCancelledAt(now); }
        @Override public boolean releasesStock() { return true; }
    }
}
