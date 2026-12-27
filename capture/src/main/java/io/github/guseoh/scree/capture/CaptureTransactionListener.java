package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Tracks Spring transaction boundaries and binds transaction IDs to the active CaptureSession.
 * Owns its own ThreadLocal stack so transactions started before a capture stops are always popped
 * cleanly without leaking TransactionExecution references across requests.
 *
 * <p>Spring propagates listener exceptions to the application (after begin that can leave the transaction open),
 * so every callback is guarded and a failure only loses the observation.
 */
public final class CaptureTransactionListener implements TransactionExecutionListener {
    private final Supplier<CaptureSession> sessionSupplier;
    private final String managerType;
    private final ThreadLocal<Deque<ActiveTx>> txStack = new ThreadLocal<>();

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
        guarded(() -> onBeforeBegin(transaction));
    }

    private void onBeforeBegin(TransactionExecution transaction) {
        CaptureSession capture = CaptureSession.currentOrNull(sessionSupplier);
        Deque<ActiveTx> stack = txStack.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            txStack.set(stack);
        }
        CaptureSession.Observation event = null;
        long txId = -1L;
        if (capture != null && capture.isAccepting()) {
            event = capture.begin();
            if (event != null) {
                try {
                    txId = capture.id();
                    capture.context.beginTransaction(transaction, txId);
                } catch (Throwable measurementFailure) {
                    capture.abandon(event);
                    event = null;
                }
            }
        }
        ActiveTx entry = new ActiveTx(transaction, event != null ? capture : null, txId);
        stack.push(entry);
        if (event != null) {
            recordBoundary(capture, event, txId, "BEFORE_BEGIN", null, false);
        }
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable failure) {
        guarded(() -> onAfterBegin(transaction, failure));
    }

    private void onAfterBegin(TransactionExecution transaction, Throwable failure) {
        if (failure == null) {
            ActiveTx active = peekMatching(transaction);
            if (active != null && active.session != null) {
                emitBoundary(active, "AFTER_BEGIN", null, true);
                registerSuspensionSynchronization(active.session, transaction);
            }
        } else {
            finish(transaction, "AFTER_BEGIN", failure);
        }
    }

    private void registerSuspensionSynchronization(CaptureSession session, TransactionExecution transaction) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void suspend() {
                    guarded(() -> session.context.suspendTransaction(transaction));
                }

                @Override
                public void resume() {
                    guarded(() -> session.context.resumeTransaction(transaction));
                }
            });
        } catch (IllegalStateException ignored) {
            // Never disrupt user transaction execution if synchronization state changes unexpectedly.
        }
    }

    @Override
    public void beforeCommit(TransactionExecution transaction) {
        guarded(() -> emitBefore(transaction, "BEFORE_COMMIT"));
    }

    @Override
    public void afterCommit(TransactionExecution transaction, Throwable failure) {
        guarded(() -> finish(transaction, "AFTER_COMMIT", failure));
    }

    @Override
    public void beforeRollback(TransactionExecution transaction) {
        guarded(() -> emitBefore(transaction, "BEFORE_ROLLBACK"));
    }

    @Override
    public void afterRollback(TransactionExecution transaction, Throwable failure) {
        guarded(() -> finish(transaction, "AFTER_ROLLBACK", failure));
    }

    private void guarded(Runnable observation) {
        try {
            observation.run();
        } catch (Throwable measurementFailure) {
            CaptureSession capture = CaptureSession.currentOrNull(sessionSupplier);
            if (capture != null) {
                capture.observationFailed();
            }
        }
    }

    private void emitBefore(TransactionExecution transaction, String phase) {
        ActiveTx active = peekMatching(transaction);
        if (active != null && active.session != null) {
            emitBoundary(active, phase, null, false);
        }
    }

    private ActiveTx peekMatching(TransactionExecution transaction) {
        Deque<ActiveTx> stack = txStack.get();
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        ActiveTx top = stack.peek();
        return top.execution == transaction ? top : null;
    }

    private ActiveTx popMatching(TransactionExecution transaction) {
        Deque<ActiveTx> stack = txStack.get();
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        ActiveTx found = null;
        if (stack.peek().execution == transaction) {
            found = stack.pop();
        } else {
            var it = stack.iterator();
            while (it.hasNext()) {
                ActiveTx candidate = it.next();
                if (candidate.execution == transaction) {
                    found = candidate;
                    it.remove();
                    break;
                }
            }
        }
        if (stack.isEmpty()) {
            txStack.remove();
        }
        return found;
    }

    private void finish(TransactionExecution transaction, String phase, Throwable failure) {
        ActiveTx entry = popMatching(transaction);
        if (entry == null || entry.session == null) {
            return;
        }
        try {
            emitBoundary(entry, phase, failure, true);
        } finally {
            entry.session.context.endTransaction(transaction);
        }
    }

    private void emitBoundary(ActiveTx entry, String phase, Throwable failure, boolean after) {
        CaptureSession capture = entry.session;
        if (capture == null || !capture.isAccepting()) {
            return;
        }
        CaptureSession.Observation event = capture.begin();
        if (event == null) {
            return;
        }
        recordBoundary(capture, event, entry.txId, phase, failure, after);
    }

    private void recordBoundary(CaptureSession capture, CaptureSession.Observation event, long txId,
                                String phase, Throwable failure, boolean after) {
        TxBoundaryEvent boundary;
        try {
            boundary = new TxBoundaryEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "TX_BOUNDARY", event.start(), event.start(), 0L,
                    event.threadId(), event.requestId(), txId,
                    managerType, phase, after ? (failure == null ? "SUCCESS" : "FAILURE") : null,
                    CaptureSession.safeError(failure)
            );
        } catch (Throwable measurementFailure) {
            capture.abandon(event);
            return;
        }
        capture.record(event, boundary, 0);
    }

    private record ActiveTx(TransactionExecution execution, CaptureSession session, long txId) {}
}
