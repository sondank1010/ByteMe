package org.example;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.repository.FoodRepository;
import org.example.service.CachedFoodService;
import org.example.service.FoodCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

/** Kiểm chứng trên MySQL 8.4 thật: FULLTEXT ngram, index và xóa cache. */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class FoodSearchIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("food_search").withInitScript("db/schema.sql");

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;
    @Autowired FoodRepository foods;
    @Autowired FoodCatalog catalog;

    @BeforeEach void seed() {
        for (String table : List.of("order_items", "orders", "cart_items", "carts", "foods", "categories", "users"))
            db.update("DELETE FROM " + table);
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql"))
                .execute(Objects.requireNonNull(db.getDataSource()));
        catalog.getActiveFoods(null, null); // đảm bảo bean cache đã khởi tạo
    }

    private static Set<Long> ids(List<org.example.entity.Food> list) {
        return list.stream().map(org.example.entity.Food::getId).collect(Collectors.toSet());
    }

    @Test void catalogIsTheCachedDecorator() {
        assertInstanceOf(CachedFoodService.class, catalog);
    }

    @Test void fullTextMatchesTheSameFoodsAsTheOldLikeQuery() {
        for (String keyword : new String[]{"phở", "Phở", "PHỞ", "bánh mì", "bún", "chay", "đào", "ByteMe",
                "chè", "nước", "cơm", "sữa", "trà đào", "xyz", "pho", "ca phe"}) {
            Set<Long> like = ids(foods.searchActive(keyword, null));
            Set<Long> fullText = ids(foods.searchActiveFullText('"' + keyword + '"', null));
            assertEquals(like, fullText, "Khác kết quả với từ khóa: " + keyword);
        }
    }

    @Test void fullTextHonoursCategoryFilterAndExcludesInactive() {
        Set<Long> inCategory = ids(foods.searchActiveFullText("\"bánh\"", 3L));
        assertEquals(ids(foods.searchActive("bánh", 3L)), inCategory);
        assertFalse(ids(foods.searchActiveFullText("\"flan\"", null)).contains(12L), "món INACTIVE không được trả về");
    }

    @Test void serviceSearchUsesFullTextForLongKeywordsAndLikeForShortOnes() {
        assertFalse(catalog.searchFoods("phở", null, null).isEmpty());
        assertFalse(catalog.searchFoods("a", null, null).isEmpty(), "từ khóa 1 ký tự phải rơi về LIKE");
        assertTrue(catalog.searchFoods("zzzz", null, null).isEmpty());
    }

    @Test void filterAndSearchQueriesCanUseTheNewIndexes() {
        // Bảng seed chỉ 18 dòng nên optimizer có thể chọn quét bảng; possible_keys cho biết index có đủ điều kiện dùng.
        String listPlan = db.queryForList(
                "EXPLAIN SELECT * FROM foods WHERE status = 'ACTIVE' AND category_id = 1 ORDER BY id").toString();
        assertTrue(listPlan.contains("idx_foods_status_category"), listPlan);
        String searchPlan = db.queryForList(
                "EXPLAIN SELECT * FROM foods WHERE MATCH(name, description) AGAINST ('\"phở\"' IN BOOLEAN MODE)").toString();
        assertTrue(searchPlan.contains("ft_foods_name_description"), searchPlan);
        System.out.println("PLAN-LIST " + listPlan);
        System.out.println("PLAN-SEARCH " + searchPlan);
    }

    @Test void editingAFoodClearsTheCacheSoReadersSeeTheNewData() {
        FoodDto before = catalog.getFoodById(1L);
        assertEquals(before, catalog.getFoodById(1L));
        catalog.updateFood(1L, new FoodRequest(before.categoryId(), "Phở bò đặc biệt", before.description(),
                new BigDecimal("99000"), before.imageUrl(), before.stockQuantity(), before.status()));
        assertEquals("Phở bò đặc biệt", catalog.getFoodById(1L).name());
        assertTrue(catalog.getActiveFoods(null, null).stream().anyMatch(f -> f.name().equals("Phở bò đặc biệt")));
        assertTrue(catalog.searchFoods("đặc biệt", null, null).stream().anyMatch(f -> f.id() == 1L),
                "FULLTEXT phải thấy bản ghi vừa commit");
    }
}
