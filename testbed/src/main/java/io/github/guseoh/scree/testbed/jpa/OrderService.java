package io.github.guseoh.scree.testbed.jpa;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class OrderService {
    private final CustomerOrderRepository orders;
    private final OrderAuditHelper auditHelper;

    public OrderService(CustomerOrderRepository orders, OrderAuditHelper auditHelper) {
        this.orders = orders;
        this.auditHelper = auditHelper;
    }

    @Transactional(readOnly = true)
    public CustomerOrder findOrder(Long id) {
        return orders.findById(id).orElseThrow();
    }

    @Transactional(readOnly = true)
    public int countItemsWithFetchJoin(Long id) {
        return orders.findByIdWithItems(id).orElseThrow().getItems().size();
    }

    @Transactional
    public void updateStatus(Long id, String status) {
        CustomerOrder order = orders.findById(id).orElseThrow();
        order.setStatus(status);
    }

    @Transactional
    public void updateWithRequiresNew(Long id, String status) {
        CustomerOrder order = orders.findById(id).orElseThrow();
        auditHelper.readStatusInNewTx(id);
        order.setStatus(status);
        orders.saveAndFlush(order);
    }

    @Transactional(readOnly = true)
    public int countAllItemsWithNPlusOne() {
        List<CustomerOrder> all = orders.findAll();
        int total = 0;
        for (CustomerOrder order : all) {
            total += order.getItems().size();
        }
        return total;
    }

    @Transactional(readOnly = true)
    public int countAllItemsWithFetchJoin() {
        List<CustomerOrder> all = orders.findAllWithItems();
        int total = 0;
        for (CustomerOrder order : all) {
            total += order.getItems().size();
        }
        return total;
    }

    @Transactional(readOnly = true)
    public String simulateExternalIoInsideTx(Long id, long delayMs) throws InterruptedException {
        CustomerOrder order = orders.findById(id).orElseThrow();
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return order.getStatus();
    }

    @Service
    public static class OrderAuditHelper {
        private final CustomerOrderRepository orders;

        public OrderAuditHelper(CustomerOrderRepository orders) {
            this.orders = orders;
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
        public String readStatusInNewTx(Long id) {
            return orders.findById(id).map(CustomerOrder::getStatus).orElse("MISSING");
        }
    }
}
