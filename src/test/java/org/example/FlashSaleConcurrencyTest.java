package org.example;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongFunction;
import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.service.OrderService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Flash sale trên MySQL thật: nhiều khách cùng checkout một món tồn kho ít.
 * Chỉ gọi API công khai của OrderService nên chạy được cả trước và sau refactor,
 * dùng làm bằng chứng "trước/sau" cho tính nhất quán (oversell, lost update) và thông lượng.
 *
 * Tham số (system property): flashsale.buyers, flashsale.stock, flashsale.threads, flashsale.rounds,
 * flashsale.label (tên file kết quả trong target/flash-sale/).
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FlashSaleConcurrencyTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("flash_sale").withInitScript("db/schema.sql");

    static final int BUYERS = Integer.getInteger("flashsale.buyers", 400);
    static final int STOCK = Integer.getInteger("flashsale.stock", 100);
    static final int THREADS = Integer.getInteger("flashsale.threads", 64);
    static final int ROUNDS = Integer.getInteger("flashsale.rounds", 3);
    static final String LABEL = System.getProperty("flashsale.label", "run");
    static final long HOT_FOOD = 1;
    static final long SIDE_FOOD = 5;
    static final long FIRST_BUYER = 100_000;
    static final String HASH = "$2b$10$G62Lilvg88zuj9uaBhyVS.6353AW89LP/D3PEnYridbRObApk.MfW";
    static final List<String> REPORT = Collections.synchronizedList(new ArrayList<>());

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        properties.add("spring.datasource.hikari.maximum-pool-size", () -> "20");
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;
    @Autowired OrderService orders;
    @Autowired org.springframework.context.ApplicationContext context;

    @BeforeEach void reset() {
        for (String table : List.of("order_items", "orders", "cart_items", "carts", "foods", "categories", "users"))
            db.update("DELETE FROM " + table);
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql"))
                .execute(Objects.requireNonNull(db.getDataSource()));
    }

    /** Kịch bản chính: BUYERS khách, mỗi giỏ 1 món hot (qty 1) + 1 món phụ; món hot chỉ còn STOCK suất. */
    @Test @Order(1) void flashSaleNeverOversells() throws Exception {
        Result last = null;
        for (int round = 0; round <= ROUNDS; round++) {
            reset();
            prepareBuyers(BUYERS, STOCK, 1_000_000);
            Result result = run(BUYERS, id -> orders.create(id, delivery()));
            result.soldHot = sold(HOT_FOOD);
            result.stockLeft = stock(HOT_FOOD);
            result.initialStock = STOCK;
            result.sideDrift = 1_000_000 - stock(SIDE_FOOD) - sold(SIDE_FOOD);
            if (round == 0) continue; // vòng làm nóng JIT/pool, không ghi nhận
            report("flash-sale round " + round, result);
            last = result;
            assertEquals(0, result.oversell(), "oversell phải bằng 0");
            assertEquals(0, result.drift(), "tồn kho + đã bán phải bằng tồn kho ban đầu (không lost update)");
            assertEquals(0, result.sideDrift, "món phụ không được lost update");
            assertEquals(0, result.otherErrors.get(), "không được có lỗi ngoài INSUFFICIENT_STOCK: " + result.errorKinds);
            assertEquals(Math.min(BUYERS, STOCK), result.success.get(), "phải bán hết đúng số suất");
        }
        assertNotNull(last);
    }

    /** Thông lượng khi tồn kho dư: mọi checkout đều tranh nhau một hàng foods "hot". */
    @Test @Order(2) void checkoutThroughputOnHotRow() throws Exception {
        for (int round = 0; round <= ROUNDS; round++) {
            reset();
            prepareBuyers(BUYERS, 1_000_000, 1_000_000);
            Result result = run(BUYERS, id -> orders.create(id, delivery()));
            result.soldHot = sold(HOT_FOOD);
            result.stockLeft = stock(HOT_FOOD);
            result.initialStock = 1_000_000;
            result.sideDrift = 1_000_000 - stock(SIDE_FOOD) - sold(SIDE_FOOD);
            if (round == 0) continue;
            report("hot-row throughput round " + round, result);
            assertEquals(0, result.drift(), "không lost update");
            assertEquals(0, result.sideDrift, "món phụ không được lost update");
            assertEquals(0, result.otherErrors.get(), "không được có lỗi: " + result.errorKinds);
            assertEquals(BUYERS, result.success.get());
        }
    }

    /** Bấm "Đặt hàng" 2 lần cùng lúc: một giỏ chỉ được thành một đơn. */
    @Test @Order(3) void doubleSubmitCreatesOneOrderPerCart() throws Exception {
        int customers = Math.min(BUYERS, 100);
        prepareBuyers(customers, 1_000_000, 1_000_000);
        Result result = run(customers * 2, i -> orders.create(FIRST_BUYER + (i - FIRST_BUYER) / 2, delivery()));
        int created = db.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id >= ?", Integer.class, FIRST_BUYER);
        result.soldHot = sold(HOT_FOOD);
        result.stockLeft = stock(HOT_FOOD);
        result.initialStock = 1_000_000;
        report("double-submit (" + customers + " giỏ x 2 request)", result);
        REPORT.add("  orders tạo ra = " + created + " (kỳ vọng " + customers + ")");
        assertEquals(customers, created, "mỗi giỏ chỉ được tạo đúng một đơn");
        assertEquals(0, result.drift());
    }

    /** Khách hủy và nhân viên xác nhận cùng lúc / hủy hai lần: tồn kho chỉ được hoàn một lần. */
    @Test @Order(4) void concurrentCancelRestoresStockOnce() throws Exception {
        int customers = Math.min(BUYERS, 100);
        prepareBuyers(customers, 1_000_000, 1_000_000);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < customers; i++) ids.add(orders.create(FIRST_BUYER + i, delivery()).id());
        int afterCheckout = stock(HOT_FOOD);
        Map<Long, Long> owner = new ConcurrentHashMap<>();
        for (int i = 0; i < customers; i++) owner.put(ids.get(i), FIRST_BUYER + i);
        // Mỗi đơn: 2 lần khách hủy + 1 lần nhân viên xác nhận, chạy đồng thời.
        Result result = run(customers * 3, i -> {
            int index = (int) (i - FIRST_BUYER);
            long orderId = ids.get(index / 3);
            return index % 3 == 2 ? orders.confirm(2, orderId) : orders.cancel(owner.get(orderId), orderId);
        });
        int cancelled = db.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id >= ? AND status = 'CANCELLED'",
                Integer.class, FIRST_BUYER);
        int restored = stock(HOT_FOOD) - afterCheckout;
        result.soldHot = sold(HOT_FOOD);
        result.stockLeft = stock(HOT_FOOD);
        result.initialStock = 1_000_000;
        report("cancel x2 + confirm đồng thời (" + customers + " đơn)", result);
        REPORT.add("  đơn CANCELLED = " + cancelled + ", suất được hoàn = " + restored + " (phải bằng nhau)");
        assertEquals(cancelled, restored, "chỉ đơn thật sự CANCELLED mới được hoàn tồn kho, và đúng một lần");
    }

    /**
     * Cùng kịch bản flash sale và hot-row nhưng đi qua CheckoutQueue (đường mà POST /api/orders dùng):
     * THREADS client đồng thời, chỉ {@code orders.checkout-queue.workers} transaction chạy song song.
     * Dùng reflection để file test vẫn biên dịch được trên bản code cũ (không có CheckoutQueue).
     */
    @Test @Order(5) void checkoutQueueUnderPeak() throws Exception {
        Object queue;
        java.lang.reflect.Method submit;
        try {
            Class<?> type = Class.forName("org.example.service.CheckoutQueue");
            queue = context.getBean(type);
            submit = type.getMethod("submit", long.class, CreateOrderRequest.class);
        } catch (ClassNotFoundException e) {
            REPORT.add("(không có CheckoutQueue trong bản code này)");
            return;
        }
        LongFunction<OrderDto> viaQueue = id -> {
            try {
                return (OrderDto) submit.invoke(queue, id, delivery());
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException(e.getCause());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        };
        for (int round = 0; round <= ROUNDS; round++) {
            reset();
            prepareBuyers(BUYERS, STOCK, 1_000_000);
            Result flash = run(BUYERS, viaQueue);
            flash.soldHot = sold(HOT_FOOD);
            flash.stockLeft = stock(HOT_FOOD);
            flash.initialStock = STOCK;
            flash.sideDrift = 1_000_000 - stock(SIDE_FOOD) - sold(SIDE_FOOD);
            reset();
            prepareBuyers(BUYERS, 1_000_000, 1_000_000);
            Result hot = run(BUYERS, viaQueue);
            hot.soldHot = sold(HOT_FOOD);
            hot.stockLeft = stock(HOT_FOOD);
            hot.initialStock = 1_000_000;
            hot.sideDrift = 1_000_000 - stock(SIDE_FOOD) - sold(SIDE_FOOD);
            if (round == 0) continue;
            report("queue flash-sale round " + round, flash);
            report("queue hot-row throughput round " + round, hot);
            for (Result r : List.of(flash, hot)) {
                assertEquals(0, r.oversell());
                assertEquals(0, r.drift());
                assertEquals(0, r.sideDrift);
                assertEquals(0, r.otherErrors.get(), "không được có lỗi: " + r.errorKinds);
            }
            assertEquals(Math.min(BUYERS, STOCK), flash.success.get());
            assertEquals(BUYERS, hot.success.get());
        }
    }

    @AfterAll static void writeReport() throws IOException {
        Path dir = Path.of("target", "flash-sale");
        Files.createDirectories(dir);
        String header = "# " + LABEL + " | buyers=" + BUYERS + " stock=" + STOCK + " threads=" + THREADS
                + " rounds=" + ROUNDS + " cpus=" + Runtime.getRuntime().availableProcessors();
        List<String> lines = new ArrayList<>(List.of(header));
        lines.addAll(REPORT);
        Files.write(dir.resolve(LABEL + ".txt"), lines);
        lines.forEach(System.out::println);
    }

    // ---------- hạ tầng đo ----------

    static final class Result {
        final AtomicInteger success = new AtomicInteger();
        final AtomicInteger soldOut = new AtomicInteger();
        final AtomicInteger emptyCart = new AtomicInteger();
        final AtomicInteger invalidTransition = new AtomicInteger();
        final AtomicInteger otherErrors = new AtomicInteger();
        final Map<String, Integer> errorKinds = new ConcurrentHashMap<>();
        final List<Long> latenciesNanos = Collections.synchronizedList(new ArrayList<>());
        long elapsedNanos;
        int soldHot, stockLeft, initialStock, sideDrift;

        int oversell() { return Math.max(0, soldHot - initialStock); }
        int drift() { return initialStock - stockLeft - soldHot; }
        double throughput() { return latenciesNanos.size() / (elapsedNanos / 1e9); }
        double percentile(double p) {
            List<Long> sorted = new ArrayList<>(latenciesNanos);
            Collections.sort(sorted);
            if (sorted.isEmpty()) return 0;
            return sorted.get((int) Math.min(sorted.size() - 1, Math.ceil(p * sorted.size()) - 1)) / 1e6;
        }
    }

    private Result run(int requests, LongFunction<OrderDto> call) throws Exception {
        Result result = new Result();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            long id = FIRST_BUYER + i;
            futures.add(pool.submit(() -> {
                start.await();
                long begin = System.nanoTime();
                try {
                    call.apply(id);
                    result.success.incrementAndGet();
                } catch (BusinessException e) {
                    switch (e.code()) {
                        case "INSUFFICIENT_STOCK" -> result.soldOut.incrementAndGet();
                        case "EMPTY_CART" -> result.emptyCart.incrementAndGet();
                        case "INVALID_ORDER_TRANSITION" -> result.invalidTransition.incrementAndGet();
                        default -> {
                            result.otherErrors.incrementAndGet();
                            result.errorKinds.merge(e.code(), 1, Integer::sum);
                        }
                    }
                } catch (RuntimeException e) {
                    result.otherErrors.incrementAndGet();
                    result.errorKinds.merge(e.getClass().getSimpleName(), 1, Integer::sum);
                } finally {
                    result.latenciesNanos.add(System.nanoTime() - begin);
                }
                return null;
            }));
        }
        long begin = System.nanoTime();
        start.countDown();
        for (Future<?> future : futures) future.get();
        result.elapsedNanos = System.nanoTime() - begin;
        pool.shutdown();
        return result;
    }

    private void report(String name, Result r) {
        String line = String.format(
                "%-40s ok=%4d soldOut=%4d emptyCart=%3d invalidTransition=%3d otherErr=%3d %s | sold=%d stockLeft=%d "
                        + "OVERSELL=%d lostUpdate=%d sideDrift=%d | %.1f req/s p50=%.1fms p95=%.1fms p99=%.1fms",
                name, r.success.get(), r.soldOut.get(), r.emptyCart.get(), r.invalidTransition.get(), r.otherErrors.get(),
                r.errorKinds, r.soldHot, r.stockLeft, r.oversell(), r.drift(), r.sideDrift, r.throughput(),
                r.percentile(0.50), r.percentile(0.95), r.percentile(0.99));
        REPORT.add(line);
        System.out.println("[FLASH] " + line);
    }

    /** Tạo khách FIRST_BUYER.. với giỏ {HOT_FOOD:1, SIDE_FOOD:1}. */
    private void prepareBuyers(int count, int hotStock, int sideStock) {
        db.update("UPDATE foods SET stock_quantity = ? WHERE id = ?", hotStock, HOT_FOOD);
        db.update("UPDATE foods SET stock_quantity = ? WHERE id = ?", sideStock, SIDE_FOOD);
        List<Object[]> users = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long id = FIRST_BUYER + i;
            users.add(new Object[]{id, "Khách flash " + i, "flash" + i + "@byteme.example", "08" + String.format("%08d", i), HASH});
        }
        db.batchUpdate("INSERT INTO users (id, full_name, email, phone, password_hash, role) VALUES (?, ?, ?, ?, ?, 'CUSTOMER')", users);
        db.update("INSERT INTO carts (user_id) SELECT id FROM users WHERE id >= ?", FIRST_BUYER);
        db.update("INSERT INTO cart_items (cart_id, food_id, quantity) SELECT id, ?, 1 FROM carts WHERE user_id >= ?",
                HOT_FOOD, FIRST_BUYER);
        db.update("INSERT INTO cart_items (cart_id, food_id, quantity) SELECT id, ?, 1 FROM carts WHERE user_id >= ?",
                SIDE_FOOD, FIRST_BUYER);
    }

    private static CreateOrderRequest delivery() {
        return new CreateOrderRequest(OrderType.DELIVERY, null, "Khách flash", "0900000000", "Địa chỉ",
                PaymentMethod.COD, null);
    }

    private int stock(long foodId) {
        return db.queryForObject("SELECT stock_quantity FROM foods WHERE id = ?", Integer.class, foodId);
    }

    /** Số suất đã bán qua các đơn chưa hủy của khách flash sale. */
    private int sold(long foodId) {
        return db.queryForObject("""
                SELECT COALESCE(SUM(oi.quantity), 0) FROM order_items oi JOIN orders o ON o.id = oi.order_id
                WHERE oi.food_id = ? AND o.user_id >= ? AND o.status <> 'CANCELLED'""", Integer.class, foodId, FIRST_BUYER);
    }
}
