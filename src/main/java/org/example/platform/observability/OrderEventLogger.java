package org.example.platform.observability;

import org.example.service.order.OrderEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class OrderEventLogger {
    private static final Logger LOG = LoggerFactory.getLogger(OrderEventLogger.class);

    @TransactionalEventListener
    void log(OrderEvent event) {
        LOG.info("order_event type={} order_id={} previous_status={} status={}",
                event.previousStatus() == null ? "created" : "status_changed",
                event.orderId(), event.previousStatus(), event.status());
    }
}
