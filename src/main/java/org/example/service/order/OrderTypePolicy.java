package org.example.service.order;

import org.example.dto.CreateOrderRequest;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;

/**
 * Strategy: mọi khác biệt giữa các loại đơn nằm ở đây thay vì rải {@code if (orderType == ...)}
 * trong OrderService. Thêm loại đơn mới (vd TAKEAWAY) = thêm một lớp, không sửa luồng đặt đơn.
 */
public interface OrderTypePolicy {
    OrderType type();

    /** Kiểm tra trường bắt buộc/không được có, phương thức thanh toán hợp lệ; trả request đã chuẩn hóa. */
    CreateOrderRequest normalize(CreateOrderRequest request);

    /** Trạng thái kế tiếp sau PROCESSING (ăn tại chỗ: phục vụ xong; giao hàng: đi giao). */
    OrderStatus statusAfterProcessing();

    static OrderTypePolicy of(OrderType type) {
        return switch (type) {
            case DINE_IN -> DineInPolicy.INSTANCE;
            case DELIVERY -> DeliveryPolicy.INSTANCE;
        };
    }
}
