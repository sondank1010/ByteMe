package org.example.service;

/** Phát sau mỗi thay đổi dữ liệu món (thông tin, trạng thái, tồn kho); cache lắng nghe để tự xóa. */
public record FoodUpdatedEvent(Long foodId) {
}
