package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.dto.AddToCartRequest;
import org.example.dto.CartDto;
import org.example.dto.CartItemDto;
import org.example.dto.UpdateCartItemRequest;
import org.example.entity.Cart;
import org.example.entity.CartItem;
import org.example.repository.CartRepository;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class CartService {

    private final CartRepository cartRepository;
    private final FoodService foodService;

    @Transactional(readOnly = true)
    public CartDto getCart(long userId) {
        return cartRepository.findByUserId(userId)
                .map(this::toCartDto)
                .orElseGet(() -> new CartDto(null, userId, List.of()));
    }

    @Transactional
    public CartDto addToCart(long userId, AddToCartRequest request) {
        Cart cart = cartRepository.findByUserIdForUpdate(userId)
                .orElseGet(() -> cartRepository.save(Cart.builder().userId(userId).build()));
        FoodDto food = foodService.getAvailableFood(request.foodId());

        Optional<CartItem> existingItem = cart.getItems().stream()
                .filter(item -> item.getFoodId().equals(food.id()))
                .findFirst();

        if (existingItem.isPresent()) {
            CartItem item = existingItem.get();
            try {
                item.setQuantity(Math.addExact(item.getQuantity(), request.quantity()));
            } catch (ArithmeticException error) {
                throw BusinessException.invalid("VALIDATION_ERROR", "Số lượng quá lớn.");
            }
        } else {
            CartItem newItem = CartItem.builder()
                    .cart(cart)
                    .foodId(food.id())
                    .quantity(request.quantity())
                    .build();
            cart.getItems().add(newItem);
        }

        cartRepository.saveChanges(cart);
        return toCartDto(cart);
    }

    @Transactional
    public CartDto updateCartItem(long userId, Long cartItemId, UpdateCartItemRequest request) {
        Cart cart = cartRepository.findByUserIdForUpdate(userId).orElseThrow(CartService::cartItemNotFound);

        CartItem cartItem = cart.getItems().stream()
                .filter(item -> item.getId().equals(cartItemId))
                .findFirst()
                .orElseThrow(CartService::cartItemNotFound);

        cartItem.setQuantity(request.quantity());
        cartRepository.saveChanges(cart);
        return toCartDto(cart);
    }

    @Transactional
    public CartDto removeCartItem(long userId, Long cartItemId) {
        Cart cart = cartRepository.findByUserIdForUpdate(userId).orElseThrow(CartService::cartItemNotFound);

        boolean removed = cart.getItems().removeIf(item -> item.getId().equals(cartItemId));
        if (!removed) {
            throw cartItemNotFound();
        }

        cartRepository.saveChanges(cart);
        return toCartDto(cart);
    }


    /**
     * Lấy món trong giỏ để checkout và khóa giỏ tới khi transaction kết thúc.
     * Bấm "Đặt hàng" hai lần cùng lúc: request thứ hai chờ khóa rồi thấy giỏ đã được dọn,
     * nên một giỏ chỉ thành một đơn. Thứ tự trả về là thứ tự món trong giỏ.
     */
    @Transactional
    public Map<Long, Integer> lockItemsForCheckout(long userId) {
        Map<Long, Integer> items = new LinkedHashMap<>();
        cartRepository.findByUserIdForUpdate(userId).ifPresent(cart ->
                cart.getItems().forEach(item -> items.put(item.getFoodId(), item.getQuantity())));
        return items;
    }

    /** Dọn giỏ sau checkout bằng một câu DELETE (giỏ đã bị khóa bởi lockItemsForCheckout). */
    @Transactional
    public void clearCart(long userId) {
        cartRepository.deleteItemsOfUser(userId);
    }

    private CartDto toCartDto(Cart cart) {
        Map<Long, FoodDto> foods = foodService.findByIds(
                cart.getItems().stream().map(CartItem::getFoodId).toList());
        List<CartItemDto> items = cart.getItems().stream()
                .map(item -> new CartItemDto(item.getId(), foods.get(item.getFoodId()), item.getQuantity()))
                .toList();
        return new CartDto(cart.getId(), cart.getUserId(), items);
    }

    private static BusinessException cartItemNotFound() {
        return BusinessException.notFound("CART_ITEM_NOT_FOUND", "Không tìm thấy món trong giỏ hàng.");
    }
}
