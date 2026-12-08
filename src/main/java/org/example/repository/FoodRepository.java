package org.example.repository;

import org.example.entity.Food;
import org.springframework.data.jpa.repository.JpaRepository;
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
}
