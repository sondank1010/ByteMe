package org.example.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.List;

/**
 * Decorator: bọc {@link FoodService}, cùng interface {@link FoodCatalog}, thêm cache Caffeine cho
 * các thao tác đọc công khai. Không sửa nghiệp vụ; tắt bằng {@code food.cache.enabled=false}.
 *
 * <p>Độ cũ tối đa của dữ liệu cache là {@code food.cache.ttl-seconds}. Thay đổi qua {@link FoodService}
 * phát {@link FoodUpdatedEvent} (Observer) nên cache bị xóa ngay sau commit; TTL chỉ là lưới an toàn cho
 * cú race "đọc bản cũ rồi ghi vào cache sau khi đã xóa".
 */
@Service
@Primary
@ConditionalOnProperty(name = "food.cache.enabled", havingValue = "true", matchIfMissing = true)
public class CachedFoodService implements FoodCatalog {
    private record ListKey(String keyword, Long categoryId, Paging paging) {
    }

    private final FoodService delegate;
    private final Cache<ListKey, List<FoodDto>> lists;
    private final Cache<Long, FoodDto> byId;

    public CachedFoodService(FoodService delegate,
                             @Value("${food.cache.ttl-seconds:30}") long ttlSeconds,
                             @Value("${food.cache.max-entries:1000}") long maxEntries) {
        this.delegate = delegate;
        this.lists = Caffeine.newBuilder().maximumSize(maxEntries).expireAfterWrite(Duration.ofSeconds(ttlSeconds)).build();
        this.byId = Caffeine.newBuilder().maximumSize(maxEntries).expireAfterWrite(Duration.ofSeconds(ttlSeconds)).build();
    }

    // Ngoại lệ (danh mục/món không tồn tại, từ khóa sai) lan ra khỏi loader nên không bao giờ bị cache.
    @Override
    public List<FoodDto> getActiveFoods(Long categoryId, Paging paging) {
        return lists.get(new ListKey(null, categoryId, paging), k -> delegate.getActiveFoods(categoryId, paging));
    }

    @Override
    public FoodDto getFoodById(Long id) {
        return byId.get(id, delegate::getFoodById);
    }

    @Override
    public List<FoodDto> searchFoods(String keyword, Long categoryId, Paging paging) {
        String normalized = keyword == null ? null : keyword.trim();
        return lists.get(new ListKey(normalized, categoryId, paging), k -> delegate.searchFoods(keyword, categoryId, paging));
    }

    @Override
    public FoodDto createFood(FoodRequest request) {
        return delegate.createFood(request);
    }

    @Override
    public FoodDto updateFood(Long id, FoodRequest request) {
        return delegate.updateFood(id, request);
    }

    @Override
    public void deleteFood(Long id) {
        delegate.deleteFood(id);
    }

    /** Observer: chỉ xóa sau khi giao dịch ghi đã commit; không có giao dịch thì xóa ngay. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFoodUpdated(FoodUpdatedEvent event) {
        lists.invalidateAll();
        byId.invalidateAll();
    }
}
