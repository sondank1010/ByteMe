package org.example.repository;

import org.example.entity.Food;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface FoodRepository extends JpaRepository<Food, Long> {
    @Query("""
            select f from Food f
            where f.status = 'ACTIVE' and (:categoryId is null or f.categoryId = :categoryId)
            order by f.id""")
    List<Food> findActive(Long categoryId);

    @Query("""
            select f from Food f
            where f.status = 'ACTIVE' and (:categoryId is null or f.categoryId = :categoryId)
              and (lower(f.name) like lower(concat('%', :keyword, '%')) escape '!'
                   or lower(f.description) like lower(concat('%', :keyword, '%')) escape '!')
            order by f.id""")
    List<Food> searchActive(String keyword, Long categoryId);

    /** Dùng FULLTEXT (ngram) thay cho LIKE '%kw%' để không quét toàn bảng; keyword đã là cụm trong dấu nháy. */
    @Query(value = """
            select * from foods f
            where f.status = 'ACTIVE' and (:categoryId is null or f.category_id = :categoryId)
              and match(f.name, f.description) against (:phrase in boolean mode)
            order by f.id""", nativeQuery = true)
    List<Food> searchActiveFullText(String phrase, Long categoryId);

    boolean existsByName(String name);
    boolean existsByNameAndIdNot(String name, Long id);

    /**
     * Giữ hàng nguyên tử: kiểm tra và trừ tồn kho trong cùng một câu UPDATE trên MySQL
     * (UPDATE ... WHERE stock_quantity >= ?). Trả 0 nếu món ngừng bán hoặc không đủ hàng.
     * Không đọc-sửa-ghi trong Java nên không có lost update và không bán quá tồn kho.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update Food f set f.stockQuantity = f.stockQuantity - :quantity
            where f.id = :id and f.status = 'ACTIVE' and f.stockQuantity >= :quantity""")
    int decrementStockIfAvailable(long id, int quantity);

    /** Hoàn tồn kho nguyên tử (kể cả món đã ngừng bán). Trả 0 nếu món không tồn tại. */
    @Modifying(flushAutomatically = true)
    @Query("update Food f set f.stockQuantity = f.stockQuantity + :quantity where f.id = :id")
    int incrementStock(long id, int quantity);
}
