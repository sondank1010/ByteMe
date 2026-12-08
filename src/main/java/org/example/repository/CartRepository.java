package org.example.repository;

import jakarta.persistence.LockModeType;
import org.example.entity.Cart;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface CartRepository extends JpaRepository<Cart, Long> {
    Optional<Cart> findByUserId(Long userId);

    /**
     * Đọc giỏ và khóa nó (SELECT ... FOR UPDATE) tới hết transaction. Dùng cho checkout và mọi thao tác sửa giỏ:
     * hai checkout cùng một giỏ chạy tuần tự (request sau thấy giỏ rỗng), và món thêm vào giỏ trong lúc checkout
     * không bị dọn mất. Lấy luôn các món bằng join fetch (1 câu SQL thay vì 2), đọc bản mới nhất đã commit.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Cart c left join fetch c.items where c.userId = :userId")
    Optional<Cart> findByUserIdForUpdate(Long userId);

    /** Xóa toàn bộ món trong giỏ bằng một câu DELETE thay vì xóa từng dòng qua orphanRemoval. */
    @Modifying(flushAutomatically = true)
    @Query("delete from CartItem i where i.cart.id in (select c.id from Cart c where c.userId = :userId)")
    int deleteItemsOfUser(Long userId);

    default void saveChanges(Cart cart) {
        saveAndFlush(cart);
    }
}
