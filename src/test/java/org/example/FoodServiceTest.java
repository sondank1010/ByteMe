package org.example;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.example.common.BusinessException;
import org.example.dto.FoodRequest;
import org.example.entity.Food;
import org.example.repository.CategoryRepository;
import org.example.repository.FoodRepository;
import org.example.service.FoodService;
import org.example.service.FoodUpdatedEvent;
import org.example.service.Paging;
import org.springframework.context.ApplicationEventPublisher;
import org.junit.jupiter.api.Test;

class FoodServiceTest {
    private final FoodRepository foods = mock(FoodRepository.class);
    private final CategoryRepository categories = mock(CategoryRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final FoodService service = new FoodService(foods, categories, events);

    private static FoodRequest request(String name) {
        return request(1L, name);
    }

    private static FoodRequest request(long categoryId, String name) {
        return new FoodRequest(categoryId, name, null, new BigDecimal("50000"), null, null, null);
    }

    private static Food food(long id, int stock, String status) {
        return Food.builder().id(id).categoryId(1L).name("Phở").price(new BigDecimal("40000.00"))
                .stockQuantity(stock).status(status).build();
    }

    private static void assertError(BusinessException.Type type, String code, org.junit.jupiter.api.function.Executable action) {
        var error = assertThrows(BusinessException.class, action);
        assertEquals(type, error.type());
        assertEquals(code, error.code());
    }

    @Test void updateWithoutStockOrStatusKeepsCurrentValues() {
        var food = food(7, 25, "INACTIVE");
        when(foods.findById(7L)).thenReturn(Optional.of(food));
        when(categories.existsById(1L)).thenReturn(true);

        var result = service.updateFood(7L, request("Phở bò"));

        assertEquals(25, result.stockQuantity());
        assertEquals("INACTIVE", result.status());
        assertEquals(new BigDecimal("50000"), result.price());
        assertEquals("Phở bò", food.getName());
    }

    @Test void updateChecksFoodCategoryAndNameOfOtherFoods() {
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.updateFood(7L, request("Phở")));
        when(foods.findById(7L)).thenReturn(Optional.of(food(7, 25, "ACTIVE")));
        assertError(BusinessException.Type.NOT_FOUND, "CATEGORY_NOT_FOUND", () -> service.updateFood(7L, request(2L, "Phở")));
        when(categories.existsById(1L)).thenReturn(true);
        when(foods.existsByNameAndIdNot("Phở Gà", 7L)).thenReturn(true);
        assertError(BusinessException.Type.CONFLICT, "FOOD_NAME_CONFLICT", () -> service.updateFood(7L, request(" Phở Gà ")));
        assertEquals("Phở", service.updateFood(7L, request("Phở")).name());
    }

    @Test void deleteOnlyStopsSelling() {
        var food = food(7, 25, "ACTIVE");
        when(foods.findById(7L)).thenReturn(Optional.of(food));
        service.deleteFood(7L);
        assertEquals("INACTIVE", food.getStatus());
        verify(foods, never()).delete(any());
    }

    @Test void createUsesDefaultsAndChecksNameAcrossWholeMenu() {
        when(categories.existsById(1L)).thenReturn(true);
        when(foods.save(any())).thenAnswer(call -> call.getArgument(0));

        var created = service.createFood(request("  Cơm Gà "));
        assertEquals("Cơm Gà", created.name());
        assertEquals(0, created.stockQuantity());
        assertEquals("ACTIVE", created.status());
        verify(foods).existsByName("Cơm Gà");

        when(foods.existsByName("CƠM GÀ")).thenReturn(true);
        assertError(BusinessException.Type.CONFLICT, "FOOD_NAME_CONFLICT", () -> service.createFood(request("CƠM GÀ")));
    }

    @Test void missingCategoryOrFoodIsNotFound() {
        assertError(BusinessException.Type.NOT_FOUND, "CATEGORY_NOT_FOUND", () -> service.createFood(request("Phở")));
        assertError(BusinessException.Type.NOT_FOUND, "CATEGORY_NOT_FOUND", () -> service.getActiveFoods(9L, null));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.getFoodById(9L));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.deleteFood(9L));
        when(foods.findById(8L)).thenReturn(Optional.of(food(8, 3, "INACTIVE")));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.getFoodById(8L));
    }

    @Test void shortKeywordFallsBackToEscapedLike() {
        service.searchFoods(" % ", null, null);
        verify(foods).searchActive("!%", null);
        verify(foods, never()).searchActiveFullText(any(), any());
    }

    @Test void longerKeywordUsesFullTextPhraseAndStripsQuotes() {
        when(categories.existsById(2L)).thenReturn(true);
        service.searchFoods(" phở \"bò ", 2L, null);
        verify(foods).searchActiveFullText("\"phở  bò\"", 2L);
        verify(foods, never()).searchActive(any(), any());
    }

    @Test void searchRejectsBadKeywords() {
        for (String keyword : new String[]{null, " ", "x".repeat(101)}) {
            assertError(BusinessException.Type.INVALID, "VALIDATION_ERROR", () -> service.searchFoods(keyword, null, null));
        }
    }

    @Test void pagingSlicesResultsAndRejectsBadValues() {
        when(foods.findActive(null)).thenReturn(List.of(food(1, 1, "ACTIVE"), food(2, 1, "ACTIVE"), food(3, 1, "ACTIVE")));
        assertEquals(2, service.getActiveFoods(null, Paging.of(0, 2)).size());
        assertEquals(1, service.getActiveFoods(null, Paging.of(1, 2)).size());
        assertTrue(service.getActiveFoods(null, Paging.of(5, 2)).isEmpty());
        assertEquals(3, service.getActiveFoods(null, Paging.of(null, null)).size());
        assertNull(Paging.of(null, null));
        for (Integer[] bad : new Integer[][]{{-1, 10}, {0, 0}, {0, 101}}) {
            assertError(BusinessException.Type.INVALID, "VALIDATION_ERROR", () -> Paging.of(bad[0], bad[1]));
        }
    }

    @Test void everyWriteAndStockChangePublishesFoodUpdatedEvent() {
        var food = food(7, 5, "ACTIVE");
        when(foods.findById(7L)).thenReturn(Optional.of(food));
        when(categories.existsById(1L)).thenReturn(true);
        when(foods.findAllById(any())).thenReturn(List.of(food));
        when(foods.decrementStockIfAvailable(7L, 1)).thenReturn(1);
        when(foods.incrementStock(7L, 1)).thenReturn(1);
        service.reserveAll(java.util.Map.of(7L, 1));
        service.releaseAll(java.util.Map.of(7L, 1));
        service.updateFood(7L, request("Phở bò"));
        service.deleteFood(7L);
        verify(events, times(4)).publishEvent(new FoodUpdatedEvent(7L));
    }

    @Test void cartCanOnlyAddExistingActiveFood() {
        when(foods.findById(1L)).thenReturn(Optional.of(food(1, 0, "ACTIVE")));
        when(foods.findById(2L)).thenReturn(Optional.of(food(2, 5, "INACTIVE")));
        assertEquals(1L, service.getAvailableFood(1).id());
        assertError(BusinessException.Type.CONFLICT, "FOOD_UNAVAILABLE", () -> service.getAvailableFood(2));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.getAvailableFood(3));
    }

    @Test void findByIdsReturnsDisplayInfoKeyedById() {
        when(foods.findAllById(List.of(1L, 2L))).thenReturn(List.of(food(1, 5, "ACTIVE"), food(2, 0, "INACTIVE")));
        var result = service.findByIds(List.of(1L, 2L));
        assertEquals(2, result.size());
        assertEquals("INACTIVE", result.get(2L).status());
    }

    @Test void reserveAllValidatesFirstThenDecrementsAtomicallyInIdOrder() {
        when(foods.findAllById(any())).thenReturn(List.of(food(5, 9, "ACTIVE"), food(1, 5, "ACTIVE")));
        when(foods.decrementStockIfAvailable(anyLong(), anyInt())).thenReturn(1);
        var cart = new java.util.LinkedHashMap<Long, Integer>();
        cart.put(5L, 2);
        cart.put(1L, 5);
        var snapshot = service.reserveAll(cart);
        assertEquals("Phở", snapshot.get(1L).name());
        assertEquals(new BigDecimal("40000.00"), snapshot.get(5L).price());
        var order = inOrder(foods);
        order.verify(foods).decrementStockIfAvailable(1, 5);
        order.verify(foods).decrementStockIfAvailable(5, 2);
        verify(foods, never()).save(any());
    }

    @Test void reserveAllFailsBeforeAnyUpdateWhenFoodMissingOrInactive() {
        when(foods.findAllById(any())).thenReturn(List.of(food(1, 5, "ACTIVE"), food(2, 5, "INACTIVE")));
        assertError(BusinessException.Type.CONFLICT, "FOOD_UNAVAILABLE", () -> service.reserveAll(java.util.Map.of(1L, 1, 2L, 1)));
        assertEquals("Món \"Phở\" đã ngừng bán.",
                assertThrows(BusinessException.class, () -> service.reserveAll(java.util.Map.of(2L, 1))).getMessage());
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.reserveAll(java.util.Map.of(1L, 1, 3L, 1)));
        verify(foods, never()).decrementStockIfAvailable(anyLong(), anyInt());
    }

    @Test void reserveAllReportsInsufficientStockWhenAtomicUpdateMatchesNoRow() {
        when(foods.findAllById(any())).thenReturn(List.of(food(1, 0, "ACTIVE")));
        when(foods.decrementStockIfAvailable(1, 1)).thenReturn(0);
        var error = assertThrows(BusinessException.class, () -> service.reserveAll(java.util.Map.of(1L, 1)));
        assertEquals("INSUFFICIENT_STOCK", error.code());
        assertEquals("Món \"Phở\" không đủ tồn kho.", error.getMessage());
    }

    @Test void releaseAllIncrementsAtomicallyEvenForInactiveFood() {
        when(foods.incrementStock(2, 3)).thenReturn(1);
        service.releaseAll(java.util.Map.of(2L, 3));
        verify(foods).incrementStock(2, 3);
        verify(foods, never()).findById(anyLong());
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.releaseAll(java.util.Map.of(3L, 1)));
    }
}
