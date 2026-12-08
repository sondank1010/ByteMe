package org.example;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.List;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.service.CachedFoodService;
import org.example.service.FoodService;
import org.example.service.FoodUpdatedEvent;
import org.example.service.Paging;
import org.junit.jupiter.api.Test;

class CachedFoodServiceTest {
    private final FoodService delegate = mock(FoodService.class);
    private final CachedFoodService cache = new CachedFoodService(delegate, 30, 100);

    private static FoodDto dto(long id) {
        return new FoodDto(id, 1L, "Phở", null, new BigDecimal("40000.00"), null, 5, "ACTIVE");
    }

    @Test void secondReadIsServedFromCache() {
        when(delegate.getActiveFoods(null, null)).thenReturn(List.of(dto(1)));
        cache.getActiveFoods(null, null);
        cache.getActiveFoods(null, null);
        verify(delegate, times(1)).getActiveFoods(null, null);
    }

    @Test void differentKeysAreCachedSeparately() {
        when(delegate.getActiveFoods(any(), any())).thenReturn(List.of());
        cache.getActiveFoods(null, null);
        cache.getActiveFoods(2L, null);
        cache.getActiveFoods(null, Paging.of(0, 10));
        verify(delegate, times(3)).getActiveFoods(any(), any());
    }

    @Test void searchKeyIgnoresSurroundingWhitespace() {
        when(delegate.searchFoods(any(), any(), any())).thenReturn(List.of());
        cache.searchFoods("phở", null, null);
        cache.searchFoods("  phở ", null, null);
        verify(delegate, times(1)).searchFoods(any(), any(), any());
    }

    @Test void foodUpdatedEventClearsListsAndDetails() {
        when(delegate.getActiveFoods(null, null)).thenReturn(List.of(dto(1)));
        when(delegate.getFoodById(1L)).thenReturn(dto(1));
        cache.getActiveFoods(null, null);
        cache.getFoodById(1L);

        cache.onFoodUpdated(new FoodUpdatedEvent(1L));
        cache.getActiveFoods(null, null);
        cache.getFoodById(1L);

        verify(delegate, times(2)).getActiveFoods(null, null);
        verify(delegate, times(2)).getFoodById(1L);
    }

    @Test void failuresAreNeverCached() {
        when(delegate.getFoodById(9L)).thenThrow(BusinessException.notFound("FOOD_NOT_FOUND", "x"));
        assertThrows(BusinessException.class, () -> cache.getFoodById(9L));
        assertThrows(BusinessException.class, () -> cache.getFoodById(9L));
        verify(delegate, times(2)).getFoodById(9L);
    }

    @Test void writesAreDelegatedUntouched() {
        cache.deleteFood(3L);
        verify(delegate).deleteFood(3L);
    }
}
