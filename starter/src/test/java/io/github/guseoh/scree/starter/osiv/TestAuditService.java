package io.github.guseoh.scree.starter.osiv;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TestAuditService {
    private final TestOrderRepository repo;

    public TestAuditService(TestOrderRepository repo) {
        this.repo = repo;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public String recordAudit(Long id) {
        return repo.findById(id).map(TestOrder::getStatus).orElse("MISSING");
    }
}
