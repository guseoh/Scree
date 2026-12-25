package io.github.guseoh.scree.starter.osiv;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TestOrderService {
    private final TestOrderRepository repo;
    private final TestAuditService audit;

    public TestOrderService(TestOrderRepository repo, TestAuditService audit) {
        this.repo = repo;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public TestOrder loadOrderOnly(Long id) {
        return repo.findById(id).orElseThrow();
    }

    @Transactional(readOnly = true)
    public int loadOrderWithItemsCount(Long id) {
        return repo.findByIdWithItems(id).orElseThrow().getItems().size();
    }

    @Transactional
    public void updateStatus(Long id, String status) {
        TestOrder order = repo.findById(id).orElseThrow();
        order.setStatus(status);
    }

    @Transactional
    public void updateWithRequiresNew(Long id, String status) {
        TestOrder order = repo.findById(id).orElseThrow();
        audit.recordAudit(id);
        order.setStatus(status);
        repo.saveAndFlush(order);
    }

    @Transactional(readOnly = true)
    public int countAllItemsNPlusOne() {
        int total = 0;
        for (TestOrder order : repo.findAll()) {
            total += order.getItems().size();
        }
        return total;
    }

    @Transactional(readOnly = true)
    public int countAllItemsFetchJoin() {
        int total = 0;
        for (TestOrder order : repo.findAllWithItems()) {
            total += order.getItems().size();
        }
        return total;
    }

    @Transactional(readOnly = true)
    public String simulateExternalIoInsideTx(Long id, long delayMs) throws InterruptedException {
        TestOrder order = repo.findById(id).orElseThrow();
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return order.getStatus();
    }
}
