package org.example;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm chứng trên MySQL 8.4 thật hai bổ sung cho luồng đơn hàng:
 * index của bảng orders (danh sách đơn không chậm dần khi số đơn tăng)
 * và CHECK stock_quantity >= 0 (DB tự chặn tồn kho âm).
 */
@Testcontainers
class OrderIndexAndStockCheckTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("order_index").withInitScript("db/schema.sql");

    /** Số đơn sinh thêm; 95% đã kết thúc như dữ liệu thật sau một thời gian chạy. */
    private static final int ORDERS = 50_000;
    private static final int CHECK_VIOLATED = 3819;

    // Một kết nối duy nhất để đọc được bộ đếm Handler_read_* của chính session chạy câu query.
    private static SingleConnectionDataSource dataSource;
    private static JdbcTemplate db;

    // Đúng hình dạng câu SQL Hibernate sinh ra từ OrderRepository.search (lọc + sắp xếp + LIMIT trang).
    private static final String CUSTOMER_LIST = """
            SELECT id FROM orders %s
            WHERE user_id = 4 AND status IN ('PENDING','CONFIRMED','PROCESSING','SHIPPING','COMPLETED','CANCELLED')
            ORDER BY created_at DESC, id DESC LIMIT 20""";
    private static final String EMPLOYEE_QUEUE = """
            SELECT id FROM orders %s
            WHERE status IN ('PENDING','CONFIRMED','PROCESSING','SHIPPING')
            ORDER BY created_at DESC, id DESC LIMIT 20""";
    private static final String EMPLOYEE_COUNT = """
            SELECT COUNT(*) FROM orders %s
            WHERE status IN ('PENDING','CONFIRMED','PROCESSING','SHIPPING')""";

    @BeforeAll
    static void loadData() {
        dataSource = new SingleConnectionDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword(), true);
        db = new JdbcTemplate(dataSource);
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql")).execute(dataSource);
        // Sinh đơn bằng tích chéo các chữ số (không cần đệ quy): khách 4..8, đơn mới nhất có created_at lớn nhất.
        db.update("""
                INSERT INTO orders (user_id, status, order_type, table_number, payment_method, created_at, updated_at)
                SELECT 4 + n % 5,
                       CASE WHEN n % 20 = 0 THEN 'PENDING' WHEN n % 20 = 1 THEN 'CONFIRMED'
                            WHEN n % 20 = 2 THEN 'CANCELLED' ELSE 'COMPLETED' END,
                       'DINE_IN', 'B01', 'CASH',
                       TIMESTAMP('2026-01-01') + INTERVAL n MINUTE,
                       TIMESTAMP('2026-01-01') + INTERVAL n MINUTE
                FROM (SELECT a.d + 10 * b.d + 100 * c.d + 1000 * e.d + 10000 * f.d AS n
                      FROM (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                            UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) a,
                           (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                            UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) b,
                           (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                            UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) c,
                           (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                            UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) e,
                           (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) f) digits
                WHERE n < ?""", ORDERS);
        db.execute("ANALYZE TABLE orders");
    }

    @AfterAll
    static void close() {
        if (dataSource != null) dataSource.destroy();
    }

    // ---------- CHECK stock_quantity >= 0 ----------

    @Test
    void stockCanReachZeroButNeverGoesNegative() {
        db.update("UPDATE foods SET stock_quantity = 0 WHERE id = 1");
        assertEquals(0, db.queryForObject("SELECT stock_quantity FROM foods WHERE id = 1", Integer.class));

        rejectedByCheck("UPDATE foods SET stock_quantity = -1 WHERE id = 1");
        // Lỗi kiểu đọc-sửa-ghi của code cũ: trừ thẳng không điều kiện vượt quá tồn kho.
        rejectedByCheck("UPDATE foods SET stock_quantity = stock_quantity - 1 WHERE id = 1");
        rejectedByCheck("""
                INSERT INTO foods (category_id, name, price, stock_quantity)
                VALUES (1, 'Món tồn kho âm', 10000, -5)""");
        assertEquals(0, db.queryForObject("SELECT stock_quantity FROM foods WHERE id = 1", Integer.class),
                "Câu bị CHECK chặn không được làm đổi dữ liệu");
        db.update("UPDATE foods SET stock_quantity = 10 WHERE id = 1");
    }

    @Test
    void atomicReserveStillReportsSoldOutInsteadOfHittingTheCheck() {
        db.update("UPDATE foods SET stock_quantity = 3 WHERE id = 2");
        // Đúng câu FoodRepository.decrementStockIfAvailable: đủ hàng thì trừ, thiếu thì 0 dòng (không lỗi).
        String reserve = "UPDATE foods SET stock_quantity = stock_quantity - ? "
                + "WHERE id = 2 AND status = 'ACTIVE' AND stock_quantity >= ?";
        assertEquals(1, db.update(reserve, 3, 3));
        assertEquals(0, db.update(reserve, 1, 1));
        assertEquals(0, db.queryForObject("SELECT stock_quantity FROM foods WHERE id = 2", Integer.class));
        db.update("UPDATE foods SET stock_quantity = 10 WHERE id = 2");
    }

    @Test
    void checkConstraintIsDeclaredAndEnforced() {
        assertEquals("YES", db.queryForObject("""
                SELECT tc.ENFORCED FROM information_schema.TABLE_CONSTRAINTS tc
                WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'foods'
                  AND tc.CONSTRAINT_NAME = 'ck_foods_stock_quantity'""", String.class));
    }

    // ---------- Index của bảng orders ----------

    @Test
    void ordersHasTheNewIndexes() {
        Set<String> names = Set.copyOf(db.queryForList(
                "SELECT DISTINCT INDEX_NAME FROM information_schema.STATISTICS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders'", String.class));
        assertTrue(names.containsAll(Set.of("idx_orders_user_created", "idx_orders_status_created")), names.toString());
    }

    @Test
    void customerOrderListUsesIndexAndReadsOnlyOnePage() {
        assertEquals("idx_orders_user_created", plannedKey(CUSTOMER_LIST.formatted("")));
        long withIndex = rowsRead(CUSTOMER_LIST.formatted(""));
        long withoutIndex = rowsRead(CUSTOMER_LIST.formatted("IGNORE INDEX (idx_orders_user_created)"));
        report("Danh sách đơn của khách", withIndex, withoutIndex);
        assertTrue(withIndex <= 25, "Đọc theo thứ tự index rồi dừng ở LIMIT 20, đọc " + withIndex);
        assertTrue(withoutIndex > 10 * withIndex);
        assertEquals(db.queryForList(CUSTOMER_LIST.formatted("IGNORE INDEX (idx_orders_user_created)"), Long.class),
                db.queryForList(CUSTOMER_LIST.formatted(""), Long.class), "Index không được làm đổi kết quả");
    }

    @Test
    void employeeQueueReadsOnlyActiveOrders() {
        assertEquals("idx_orders_status_created", plannedKey(EMPLOYEE_QUEUE.formatted("")));
        long active = db.queryForObject(EMPLOYEE_COUNT.formatted(""), Long.class);
        long withIndex = rowsRead(EMPLOYEE_QUEUE.formatted(""));
        long withoutIndex = rowsRead(EMPLOYEE_QUEUE.formatted("IGNORE INDEX (idx_orders_status_created)"));
        report("Hàng chờ nhân viên (" + active + " đơn đang xử lý)", withIndex, withoutIndex);
        assertTrue(withIndex <= active + 10, "Chỉ đọc các đơn đang xử lý, đọc " + withIndex);
        assertTrue(withoutIndex > 5 * withIndex);
        assertEquals(db.queryForList(EMPLOYEE_QUEUE.formatted("IGNORE INDEX (idx_orders_status_created)"), Long.class),
                db.queryForList(EMPLOYEE_QUEUE.formatted(""), Long.class), "Index không được làm đổi kết quả");

        long countWithIndex = rowsRead(EMPLOYEE_COUNT.formatted(""));
        long countWithoutIndex = rowsRead(EMPLOYEE_COUNT.formatted("IGNORE INDEX (idx_orders_status_created)"));
        report("Đếm hàng chờ (countMatching)", countWithIndex, countWithoutIndex);
        assertTrue(countWithoutIndex > 5 * countWithIndex);
    }

    // ---------- tiện ích ----------

    private static String plannedKey(String sql) {
        List<Map<String, Object>> plan = db.queryForList("EXPLAIN " + sql);
        System.out.println("PLAN " + plan);
        return String.valueOf(plan.get(0).get("key"));
    }

    /** Số dòng InnoDB thật sự đọc cho một câu query (tổng Handler_read_* của session). */
    private static long rowsRead(String sql) {
        // User của container không có quyền FLUSH STATUS: lấy chênh lệch bộ đếm, trừ phần do chính câu SHOW gây ra.
        long overhead = -handlerReads() + handlerReads();
        long before = handlerReads();
        db.queryForList(sql);
        return handlerReads() - before - overhead;
    }

    private static long handlerReads() {
        return db.queryForList("SHOW SESSION STATUS LIKE 'Handler_read%'").stream()
                .mapToLong(row -> Long.parseLong(String.valueOf(row.get("Value"))))
                .sum();
    }

    private static void report(String query, long withIndex, long withoutIndex) {
        System.out.printf("ORDER-INDEX %s: có index đọc %d dòng, không index đọc %d dòng (trên %d đơn)%n",
                query, withIndex, withoutIndex, ORDERS + 8);
    }

    private static void rejectedByCheck(String sql) {
        DataAccessException failure = assertThrows(DataAccessException.class, () -> db.update(sql), sql);
        SQLException cause = assertInstanceOf(SQLException.class, failure.getMostSpecificCause());
        assertEquals(CHECK_VIOLATED, cause.getErrorCode(), failure.getMessage());
    }
}
