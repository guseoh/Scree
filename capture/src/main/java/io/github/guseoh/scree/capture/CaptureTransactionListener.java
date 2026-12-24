package io.github.guseoh.scree.capture;

import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

import java.util.LinkedHashMap;
import java.util.Map;

public final class CaptureTransactionListener implements TransactionExecutionListener {
    private final CaptureSession capture;

    public CaptureTransactionListener(CaptureSession capture) {
        this.capture = capture;
    }

    @Override
    public void beforeBegin(TransactionExecution transaction) {
        capture.context.beginTransaction(transaction, capture.id());
        boundary(transaction, "BEFORE_BEGIN", null, false);
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable failure) {
        if (failure == null) {
            boundary(transaction, "AFTER_BEGIN", null, true);
        } else {
            end(transaction, "AFTER_BEGIN", failure);
        }
    }

    @Override
    public void beforeCommit(TransactionExecution transaction) {
        boundary(transaction, "BEFORE_COMMIT", null, false);
    }

    @Override
    public void afterCommit(TransactionExecution transaction, Throwable failure) {
        end(transaction, "AFTER_COMMIT", failure);
    }

    @Override
    public void beforeRollback(TransactionExecution transaction) {
        boundary(transaction, "BEFORE_ROLLBACK", null, false);
    }

    @Override
    public void afterRollback(TransactionExecution transaction, Throwable failure) {
        end(transaction, "AFTER_ROLLBACK", failure);
    }

    private void end(TransactionExecution transaction, String phase, Throwable failure) {
        try {
            boundary(transaction, phase, failure, true);
        } finally {
            capture.context.endTransaction(transaction);
        }
    }

    private void boundary(TransactionExecution transaction, String phase, Throwable failure, boolean after) {
        CaptureContext.Transaction trace = capture.context.trace();
        if (trace == null || trace.execution != transaction) {
            return;
        }
        CaptureSession.Observation event = capture.begin();
        if (event == null) {
            return;
        }
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("transactionId", trace.id);
        attributes.put("phase", phase);
        if (after) {
            attributes.put("outcome", failure == null ? "SUCCESS" : "FAILURE");
        }
        capture.record(event, event.start(), "TX_BOUNDARY", attributes, failure, 0);
    }
}
