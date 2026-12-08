package org.example.service.order;

import org.example.common.BusinessException;

final class RequestFields {
    private RequestFields() {}

    static String required(String value, String field) {
        String result = trimToNull(value);
        if (result == null) throw BusinessException.invalid("VALIDATION_ERROR", field + " là bắt buộc với loại đơn này.");
        return result;
    }

    // Chuỗi rỗng/khoảng trắng coi như không có.
    static String trimToNull(String value) {
        String result = value == null ? null : value.trim();
        return result == null || result.isEmpty() ? null : result;
    }
}
