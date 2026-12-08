package org.example.service;

import org.example.common.BusinessException;

import java.util.List;

/** Phân trang tùy chọn: page đánh số từ 0, size từ 1 đến {@value #MAX_SIZE}. */
public record Paging(int page, int size) {
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    /** Cả hai null nghĩa là không phân trang; chỉ một tham số thì tham số kia lấy mặc định. */
    public static Paging of(Integer page, Integer size) {
        if (page == null && size == null) return null;
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 0 || s < 1 || s > MAX_SIZE) {
            throw BusinessException.invalid("VALIDATION_ERROR",
                    "page phải >= 0 và size phải từ 1 đến " + MAX_SIZE + ".");
        }
        return new Paging(p, s);
    }

    public static <T> List<T> apply(Paging paging, List<T> all) {
        if (paging == null) return all;
        long from = (long) paging.page() * paging.size();
        if (from >= all.size()) return List.of();
        return all.subList((int) from, (int) Math.min(all.size(), from + paging.size()));
    }
}
