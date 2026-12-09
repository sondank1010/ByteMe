package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.entity.Food;
import org.example.repository.CategoryRepository;
import org.example.repository.FoodRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class FoodService implements FoodCatalog {

    private static final String ACTIVE = "ACTIVE";
    private static final int FULLTEXT_MIN_LENGTH = 2;

    private final FoodRepository foodRepository;
    private final CategoryRepository categoryRepository;
    private final ApplicationEventPublisher events;

    @Override
    @Transactional(readOnly = true)
    public List<FoodDto> getActiveFoods(Long categoryId, Paging paging) {
        if (categoryId != null) requireCategory(categoryId);
        return Paging.apply(paging, foodRepository.findActive(categoryId).stream().map(FoodDto::fromEntity).toList());
    }

    @Override
    @Transactional(readOnly = true)
    public FoodDto getFoodById(Long id) {
        Food food = findFood(id);
        if (!ACTIVE.equals(food.getStatus())) {
            throw foodNotFound();
        }
        return FoodDto.fromEntity(food);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FoodDto> searchFoods(String keyword, Long categoryId, Paging paging) {
        if (keyword == null || keyword.trim().isEmpty() || keyword.trim().length() > 100) {
            throw BusinessException.invalid("VALIDATION_ERROR", "Từ khóa phải có từ 1 đến 100 ký tự.");
        }

        if (categoryId != null) requireCategory(categoryId);
        String term = keyword.trim();
        // ngram_token_size mặc định là 2: từ khóa 1 ký tự không có token để FULLTEXT khớp, dùng LIKE.
        List<Food> found = term.length() >= FULLTEXT_MIN_LENGTH
                ? foodRepository.searchActiveFullText(phrase(term), categoryId)
                : foodRepository.searchActive(escapeLike(term), categoryId);
        return Paging.apply(paging, found.stream().map(FoodDto::fromEntity).toList());
    }

    @Override
    @Transactional
    public FoodDto createFood(FoodRequest request) {
        requireCategory(request.categoryId());

        String name = request.name().trim();
        if (foodRepository.existsByName(name)) {
            throw duplicateName();
        }

        Food food = Food.builder()
                .categoryId(request.categoryId())
                .name(name)
                .description(request.description())
                .price(request.price())
                .imageUrl(request.imageUrl())
                .stockQuantity(request.stockQuantity() != null ? request.stockQuantity() : 0)
                .status(request.status() != null ? request.status() : ACTIVE)
                .build();
        Food saved = foodRepository.save(food);
        events.publishEvent(new FoodUpdatedEvent(saved.getId()));
        return FoodDto.fromEntity(saved);
    }

    @Override
    @Transactional
    public FoodDto updateFood(Long id, FoodRequest request) {
        Food food = findFood(id);
        requireCategory(request.categoryId());

        String name = request.name().trim();
        if (foodRepository.existsByNameAndIdNot(name, id)) {
            throw duplicateName();
        }

        food.setCategoryId(request.categoryId());
        food.setName(name);
        food.setDescription(request.description());
        food.setPrice(request.price());
        food.setImageUrl(request.imageUrl());
        if (request.stockQuantity() != null) food.setStockQuantity(request.stockQuantity());
        if (request.status() != null) food.setStatus(request.status());
        events.publishEvent(new FoodUpdatedEvent(id));
        return FoodDto.fromEntity(food);
    }

    @Override
    @Transactional
    public void deleteFood(Long id) {
        findFood(id).setStatus("INACTIVE");
        events.publishEvent(new FoodUpdatedEvent(id));
    }


    @Transactional(readOnly = true)
    public FoodDto getAvailableFood(long id) {
        Food food = findFood(id);
        requireActive(food);
        return FoodDto.fromEntity(food);
    }

    @Transactional(readOnly = true)
    public Map<Long, FoodDto> findByIds(Collection<Long> ids) {
        return foodRepository.findAllById(ids).stream()
                .map(FoodDto::fromEntity)
                .collect(Collectors.toMap(FoodDto::id, Function.identity()));
    }


    /**
     * Giữ hàng cho cả giỏ trong transaction của checkout.
     * 1 câu SELECT lấy tên/giá snapshot của mọi món, kiểm tra tồn tại/đang bán trước khi khóa gì,
     * rồi mỗi món một câu UPDATE nguyên tử theo thứ tự id tăng dần (mọi transaction khóa hàng
     * foods theo cùng thứ tự nên không deadlock giữa các giỏ có nhiều món).
     */
    @Transactional
    public Map<Long, FoodDto> reserveAll(Map<Long, Integer> quantities) {
        Map<Long, Food> foods = foodRepository.findAllById(quantities.keySet()).stream()
                .collect(Collectors.toMap(Food::getId, Function.identity()));
        for (Long id : quantities.keySet()) {
            Food food = foods.get(id);
            if (food == null) throw foodNotFound();
            requireActive(food);
        }
        new TreeMap<>(quantities).forEach((id, quantity) -> {
            if (foodRepository.decrementStockIfAvailable(id, quantity) == 0) throw insufficientStock(foods.get(id));
        });
        quantities.keySet().forEach(id -> events.publishEvent(new FoodUpdatedEvent(id)));
        return foods.values().stream().map(FoodDto::fromEntity)
                .collect(Collectors.toMap(FoodDto::id, Function.identity()));
    }

    /** Hoàn tồn kho khi hủy đơn: cộng nguyên tử, cùng thứ tự id tăng dần như lúc giữ hàng. */
    @Transactional
    public void releaseAll(Map<Long, Integer> quantities) {
        new TreeMap<>(quantities).forEach((id, quantity) -> {
            if (foodRepository.incrementStock(id, quantity) == 0) throw foodNotFound();
        });
        quantities.keySet().forEach(id -> events.publishEvent(new FoodUpdatedEvent(id)));
    }

    private Food findFood(long id) {
        return foodRepository.findById(id).orElseThrow(FoodService::foodNotFound);
    }

    private void requireCategory(Long categoryId) {
        if (!categoryRepository.existsById(categoryId)) {
            throw BusinessException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục.");
        }
    }

    private static void requireActive(Food food) {
        if (!ACTIVE.equals(food.getStatus())) {
            throw BusinessException.conflict("FOOD_UNAVAILABLE", "Món \"" + food.getName() + "\" đã ngừng bán.");
        }
    }

    private static BusinessException insufficientStock(Food food) {
        return BusinessException.conflict("INSUFFICIENT_STOCK", "Món \"" + food.getName() + "\" không đủ tồn kho.");
    }

    private static BusinessException foodNotFound() {
        return BusinessException.notFound("FOOD_NOT_FOUND", "Không tìm thấy món ăn.");
    }

    private static BusinessException duplicateName() {
        return BusinessException.conflict("FOOD_NAME_CONFLICT", "Tên món ăn đã tồn tại trong thực đơn.");
    }

    /** Boolean mode: bọc trong dấu nháy để khớp cả cụm; bỏ dấu nháy trong từ khóa vì nó là toán tử duy nhất còn hiệu lực. */
    private static String phrase(String keyword) {
        return "\"" + keyword.replace('"', ' ') + "\"";
    }

    private static String escapeLike(String keyword) {
        return keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
