package org.example.service;

import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hàng đợi checkout cho tải đỉnh (flash sale): Command + Producer–Consumer.
 *
 * <ul>
 *   <li>Producer: thread HTTP đóng gói yêu cầu thành {@link CheckoutCommand} và đặt vào hàng đợi có giới hạn.</li>
 *   <li>Consumer: một số cố định worker lấy lệnh ra và chạy {@link OrderService#create} (mỗi lệnh một transaction).</li>
 * </ul>
 *
 * Số transaction checkout chạy song song bị chặn ở {@code workers} thay vì bằng số thread Tomcat (200),
 * nên hàng "hot" trong bảng foods ít bị tranh khóa và pool kết nối DB còn chỗ cho các API đọc.
 * Khi hàng đợi đầy, request bị từ chối ngay bằng 503 CHECKOUT_BUSY (back-pressure) thay vì treo tới timeout.
 * API vẫn đồng bộ: client nhận đúng OrderDto hoặc đúng lỗi nghiệp vụ như khi gọi thẳng.
 *
 * Tắt bằng {@code orders.checkout-queue.enabled=false}: khi đó gọi thẳng OrderService trên thread của request.
 */
@Service
public class CheckoutQueue implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(CheckoutQueue.class);

    private final OrderService orders;
    private final boolean enabled;
    private final Duration waitTimeout;
    private final BlockingQueue<CheckoutCommand> queue;
    private final List<Thread> workers = new ArrayList<>();

    public CheckoutQueue(OrderService orders,
                         @Value("${orders.checkout-queue.enabled:true}") boolean enabled,
                         @Value("${orders.checkout-queue.workers:8}") int workers,
                         @Value("${orders.checkout-queue.capacity:2000}") int capacity,
                         @Value("${orders.checkout-queue.wait-timeout:20s}") Duration waitTimeout) {
        this.orders = orders;
        this.enabled = enabled;
        this.waitTimeout = waitTimeout;
        this.queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
        if (enabled) {
            AtomicInteger index = new AtomicInteger();
            for (int i = 0; i < Math.max(1, workers); i++) {
                Thread worker = new Thread(this::consume, "checkout-worker-" + index.incrementAndGet());
                worker.setDaemon(true);
                worker.start();
                this.workers.add(worker);
            }
        }
    }

    /** Đặt đơn từ giỏ của khách. Chặn tới khi worker xử lý xong lệnh. */
    public OrderDto submit(long customerId, CreateOrderRequest request) {
        if (!enabled) return orders.create(customerId, request);
        CheckoutCommand command = new CheckoutCommand(customerId, request);
        if (!queue.offer(command)) throw busy();
        try {
            return command.result.get(waitTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // Lệnh chưa được worker nhận thì hủy hẳn → chắc chắn không tạo đơn sau khi đã báo lỗi.
            if (command.abandon()) throw busy();
            return awaitStarted(command);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (command.abandon()) throw busy();
            return awaitStarted(command);
        } catch (ExecutionException e) {
            throw unwrap(e);
        }
    }

    /** Worker đã bắt đầu transaction: đợi kết quả thật để không báo lỗi cho một đơn đã tạo. */
    private static OrderDto awaitStarted(CheckoutCommand command) {
        try {
            return command.result.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bị ngắt khi chờ checkout hoàn tất", e);
        } catch (ExecutionException e) {
            throw unwrap(e);
        }
    }

    private void consume() {
        while (!Thread.currentThread().isInterrupted()) {
            CheckoutCommand command;
            try {
                command = queue.take();
            } catch (InterruptedException e) {
                return;
            }
            command.execute(orders);
        }
    }

    int pending() { return queue.size(); }

    @Override public void destroy() {
        workers.forEach(Thread::interrupt);
        CheckoutCommand left;
        while ((left = queue.poll()) != null) if (left.abandon()) left.result.completeExceptionally(busy());
    }

    private static RuntimeException unwrap(ExecutionException e) {
        if (e.getCause() instanceof RuntimeException runtime) return runtime;
        if (e.getCause() instanceof Error error) throw error;
        return new IllegalStateException(e.getCause());
    }

    private static BusinessException busy() {
        return BusinessException.unavailable("CHECKOUT_BUSY", "Hệ thống đang xử lý nhiều đơn, vui lòng thử lại sau giây lát.");
    }

    /**
     * Command: gói một yêu cầu checkout thành đối tượng để xếp hàng và thực thi ở thread khác.
     * Trạng thái NEW → STARTED (worker nhận) hoặc NEW → ABANDONED (client hết thời gian chờ), chỉ một trong hai.
     */
    static final class CheckoutCommand {
        private static final int NEW = 0, STARTED = 1, ABANDONED = 2;
        final long customerId;
        final CreateOrderRequest request;
        final CompletableFuture<OrderDto> result = new CompletableFuture<>();
        private final AtomicInteger state = new AtomicInteger(NEW);

        CheckoutCommand(long customerId, CreateOrderRequest request) {
            this.customerId = customerId;
            this.request = request;
        }

        boolean abandon() { return state.compareAndSet(NEW, ABANDONED); }

        void execute(OrderService orders) {
            if (!state.compareAndSet(NEW, STARTED)) return;
            try {
                result.complete(orders.create(customerId, request));
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            } catch (Throwable e) {
                log.error("Lỗi không mong đợi trong worker checkout", e);
                result.completeExceptionally(e);
            }
        }
    }
}
