package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

import java.util.Objects;
import java.util.function.Supplier;

public final class CaptureTransactionListener implements TransactionExecutionListener {
    private final Supplier<CaptureSession> sessionSupplier;
    private final String managerType;

    public CaptureTransactionListener(CaptureSession capture) {
        this(() -> capture, "JDBC");
    }

    public CaptureTransactionListener(CaptureController controller) {
        this(Objects.requireNonNull(controller, "controller")::current, "JDBC");
    }

    public CaptureTransactionListener(CaptureController controller, String managerType) {
        this(Objects.requireNonNull(controller, "controller")::current, managerType);
    }

    public CaptureTransactionListener(Supplier<CaptureSession> sessionSupplier, String managerType) {
        this.sessionSupplier = Objects.requireNonNull(sessionSupplier, "sessionSupplier");
        this.managerType = (managerType == null || managerType.isBlank()) ? "JDBC" : managerType;
    }

    @Override
    public void beforeBegin(TransactionExecution transaction) {
        CaptureSession capture = sessionSupplier.get();
        if (capture == null) {
            return;
        }
        capture.context.beginTransaction(transaction, capture.id());
        boundary(capture, transaction, "BEFORE_BEGIN", null, false);
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable failure) {
        CaptureSession capture = sessionSupplier.get();
        if (capture == null) {
            return;
        }
        if (failure == null) {
            boundary(capture, transaction, "AFTER_BEGIN", null, true);
        } else {
            end(capture, transaction, "AFTER_BEGIN", failure);
        }
    }

    @Override
    public void beforeCommit(TransactionExecution transaction) {
        CaptureSession capture = sessionSupplier.get();
        if (capture != null) {
            boundary(capture, transaction, "BEFORE_COMMIT", null, false);
        }
    }

    @Override
    public void afterCommit(TransactionExecution transaction, Throwable failure) {
        CaptureSession capture = sessionSupplier.get();
        if (capture != null) {
            end(capture, transaction, "AFTER_COMMIT", failure);
        }
    }

    @Override
    public void beforeRollback(TransactionExecution transaction) {
        CaptureSession capture = sessionSupplier.get();
        if (capture != null) {
            boundary(capture, transaction, "BEFORE_ROLLBACK", null, false);
        }
    }

    @Override
    public void afterRollback(TransactionExecution transaction, Throwable failure) {
        CaptureSession capture = sessionSupplier.get();
        if (capture != null) {
            end(capture, transaction, "AFTER_ROLLBACK", failure);
        }
    }

    private void end(CaptureSession capture, TransactionExecution transaction, String phase, Throwable failure) {
        try {
            boundary(capture, transaction, phase, failure, true);
        } finally {
            capture.context.endTransaction(transaction);
        }
    }

    private void boundary(CaptureSession capture, TransactionExecution transaction,
                          String phase, Throwable failure, boolean after) {
        CaptureContext.Transaction trace = capture.context.trace();
        if (trace == null || trace.execution != transaction) {
            return;
        }
        CaptureSession.Observation event = capture.begin();
        if (event == null) {
            return;
        }
        capture.record(event, new TxBoundaryEvent(
                ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                "TX_BOUNDARY", event.start(), event.start(), 0L,
                event.threadId(), event.requestId(), trace.id,
                managerType, phase, after ? (failure == null ? "SUCCESS" : "FAILURE") : null,
                CaptureSession.safeError(failure)
        ), 0);
    }
}
