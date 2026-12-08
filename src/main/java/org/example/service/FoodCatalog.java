package org.example.service;

import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;

import java.util.List;

/**
 * Các thao tác thực đơn mà controller dùng. {@link FoodService} là bản gốc;
 * {@link CachedFoodService} là Decorator cùng interface, thêm cache ở giữa.
 */
public interface FoodCatalog {
    /** {@code paging == null}: trả toàn bộ (giữ hợp đồng API cũ). */
    List<FoodDto> getActiveFoods(Long categoryId, Paging paging);

    FoodDto getFoodById(Long id);

    List<FoodDto> searchFoods(String keyword, Long categoryId, Paging paging);

    FoodDto createFood(FoodRequest request);

    FoodDto updateFood(Long id, FoodRequest request);

    void deleteFood(Long id);
}
