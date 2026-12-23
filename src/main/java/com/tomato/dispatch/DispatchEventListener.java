package com.tomato.dispatch;

import com.tomato.orders.OrderStatus;
import com.tomato.orders.OrderStatusChangedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class DispatchEventListener {

    private final DispatchQueue dispatchQueue;

    public DispatchEventListener(DispatchQueue dispatchQueue) {
        this.dispatchQueue = dispatchQueue;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (event.order().status() == OrderStatus.READY && event.order().assignedRiderId() == null) {
            dispatchQueue.enqueue(event.order().id());
        }
    }
}
