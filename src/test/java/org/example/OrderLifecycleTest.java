package org.example;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import java.math.BigDecimal;
import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.FoodDto;
import org.example.dto.OrderDto;
import org.example.entity.*;
import org.example.service.CheckoutQueue;
import org.example.service.OrderService;
import org.example.service.order.OrderFactory;
import org.example.service.order.OrderState;
import org.example.service.order.OrderTypePolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** State/Strategy/Factory/Command được kiểm tra độc lập, không cần Spring hay DB. */
class OrderLifecycleTest {
    static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");

    /** Bảng chuyển trạng thái của bản cũ (switch trong canMove), dùng làm chuẩn so sánh. */
    static boolean legacyCanMove(OrderType type, OrderStatus current, OrderStatus next) {
        return switch (current) {
            case PENDING -> next == OrderStatus.CONFIRMED || next == OrderStatus.CANCELLED;
            case CONFIRMED -> next == OrderStatus.PROCESSING || next == OrderStatus.CANCELLED;
            case PROCESSING -> next == OrderStatus.CANCELLED
                    || (type == OrderType.DINE_IN && next == OrderStatus.COMPLETED)
                    || (type == OrderType.DELIVERY && next == OrderStatus.SHIPPING);
            case SHIPPING -> next == OrderStatus.COMPLETED;
            case COMPLETED, CANCELLED -> false;
        };
    }

    @Test void stateMachineMatchesLegacySwitchForEveryTypeAndPair() {
        for (var type : OrderType.values())
            for (var current : OrderStatus.values())
                for (var next : OrderStatus.values())
                    assertEquals(legacyCanMove(type, current, next),
                            OrderState.of(current).canMoveTo(next, OrderTypePolicy.of(type)),
                            type + ": " + current + " -> " + next);
    }

    @Test void enteringStatesRecordsMetadataAndOnlyCancelReleasesStock() {
        var order = Order.builder().id(1L).userId(4L).orderType(OrderType.DELIVERY).status(OrderStatus.PENDING).build();
        assertTrue(OrderState.transition(order, OrderStatus.CONFIRMED, 2, NOW));
        assertEquals(2L, order.getConfirmedBy());
        assertEquals(NOW, order.getConfirmedAt());
        assertFalse(OrderState.transition(order, OrderStatus.COMPLETED, 2, NOW.plusSeconds(1)));
        assertEquals(OrderStatus.CONFIRMED, order.getStatus());
        assertEquals(NOW, order.getUpdatedAt());
        for (var status : OrderStatus.values())
            assertEquals(status == OrderStatus.CANCELLED, OrderState.of(status).releasesStock());
        for (var status : OrderStatus.values())
            assertEquals(status == OrderStatus.PENDING, OrderState.of(status).cancellableByCustomer());
    }

    @Test void policiesNormalizeAndPickFulfilmentStep() {
        var dineIn = OrderTypePolicy.of(OrderType.DINE_IN).normalize(
                new CreateOrderRequest(OrderType.DINE_IN, " B05 ", null, null, null, PaymentMethod.CASH, "  "));
        assertEquals("B05", dineIn.tableNumber());
        assertNull(dineIn.note());
        assertEquals(OrderStatus.COMPLETED, OrderTypePolicy.of(OrderType.DINE_IN).statusAfterProcessing());
        assertEquals(OrderStatus.SHIPPING, OrderTypePolicy.of(OrderType.DELIVERY).statusAfterProcessing());
        assertEquals("VALIDATION_ERROR", assertThrows(BusinessException.class, () -> OrderTypePolicy.of(OrderType.DELIVERY)
                .normalize(new CreateOrderRequest(OrderType.DELIVERY, null, "A", "0900", "HN", PaymentMethod.CASH, null))).code());
    }

    @Test void factoryKeepsCartOrderAndSnapshots() {
        var cart = new java.util.LinkedHashMap<Long, Integer>();
        cart.put(5L, 1);
        cart.put(1L, 2);
        var foods = Map.of(1L, new FoodDto(1L, 1L, "Phở", null, new BigDecimal("65000.00"), null, 0, "ACTIVE"),
                5L, new FoodDto(5L, 1L, "Trà", null, new BigDecimal("25000.00"), null, 0, "ACTIVE"));
        var request = new CreateOrderRequest(OrderType.DINE_IN, "B05", null, null, null, PaymentMethod.CASH, null);
        var order = OrderFactory.fromCart(4, request, cart, foods, NOW);
        assertEquals(OrderStatus.PENDING, order.getStatus());
        assertEquals(List.of(5L, 1L), order.getItems().stream().map(OrderItem::getFoodId).toList());
        assertEquals("Phở", order.getItems().get(1).getFoodName());
        assertSame(order, order.getItems().getFirst().getOrder());
        assertEquals(NOW, order.getCreatedAt());
    }

    // ---------- Command + Producer-Consumer ----------

    static final CreateOrderRequest REQUEST =
            new CreateOrderRequest(OrderType.DINE_IN, "B05", null, null, null, PaymentMethod.CASH, null);

    @Test void queueRunsCommandOnWorkerAndPropagatesResultAndBusinessErrors() {
        var orders = mock(OrderService.class);
        var dto = OrderDto.fromEntity(OrderServiceTest.order(OrderType.DINE_IN, OrderStatus.PENDING));
        when(orders.create(4, REQUEST)).thenAnswer(call -> {
            assertTrue(Thread.currentThread().getName().startsWith("checkout-worker-"));
            return dto;
        });
        when(orders.create(5, REQUEST)).thenThrow(BusinessException.conflict("INSUFFICIENT_STOCK", "hết"));
        var queue = new CheckoutQueue(orders, true, 2, 10, Duration.ofSeconds(5));
        try {
            assertSame(dto, queue.submit(4, REQUEST));
            assertEquals("INSUFFICIENT_STOCK", assertThrows(BusinessException.class, () -> queue.submit(5, REQUEST)).code());
        } finally {
            queue.destroy();
        }
    }

    @Test void fullQueueRejectsWith503AndTimedOutCommandNeverRuns() throws Exception {
        var orders = mock(OrderService.class);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        when(orders.create(anyLong(), any())).thenAnswer(call -> {
            started.countDown();
            release.await(10, TimeUnit.SECONDS);
            return null;
        });
        var queue = new CheckoutQueue(orders, true, 1, 1, Duration.ofMillis(200));
        ExecutorService clients = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = clients.submit(() -> queue.submit(1, REQUEST)); // worker bận với lệnh này
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Future<?> second = clients.submit(() -> queue.submit(2, REQUEST)); // nằm trong hàng đợi (capacity 1)
            Thread.sleep(50);
            var busy = assertThrows(BusinessException.class, () -> queue.submit(3, REQUEST)); // hàng đợi đầy
            assertEquals(BusinessException.Type.UNAVAILABLE, busy.type());
            assertEquals("CHECKOUT_BUSY", busy.code());
            var timedOut = assertThrows(java.util.concurrent.ExecutionException.class, second::get);
            assertEquals("CHECKOUT_BUSY", ((BusinessException) timedOut.getCause()).code());
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
            Thread.sleep(100);
            verify(orders, never()).create(eq(2L), any()); // lệnh đã báo lỗi cho client thì không được chạy nữa
            verify(orders, never()).create(eq(3L), any());
        } finally {
            release.countDown();
            clients.shutdownNow();
            queue.destroy();
        }
    }

    @Test void disabledQueueCallsServiceOnCallerThread() {
        var orders = mock(OrderService.class);
        var queue = new CheckoutQueue(orders, false, 4, 10, Duration.ofSeconds(1));
        queue.submit(4, REQUEST);
        verify(orders).create(4, REQUEST);
    }
}
