package io.github.guseoh.scree.capture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CaptureTransactionListenerTest {
    @TempDir Path temp;

    @AfterEach
    void cleanupSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void tracksSingleTransactionLifecycle() throws Exception {
        try (CaptureSession session = CaptureSession.open(temp.resolve("single.jsonl"), 128, Duration.ofSeconds(2))) {
            CaptureTransactionListener listener = new CaptureTransactionListener(() -> session, "JPA");
            TransactionExecution tx = new FakeTx(true);

            listener.beforeBegin(tx);
            Long txId = session.context.transactionId();
            assertNotNull(txId);
            listener.afterBegin(tx, null);
            assertEquals(txId, session.context.transactionId());

            listener.beforeCommit(tx);
            listener.afterCommit(tx, null);
            assertNull(session.context.transactionId());
        }
    }

    @Test
    void requiresNewWithSynchronizationRestoresOuterTransactionWithoutAmbiguity() throws Exception {
        try (CaptureSession session = CaptureSession.open(temp.resolve("requires-new.jsonl"), 128, Duration.ofSeconds(2))) {
            CaptureTransactionListener listener = new CaptureTransactionListener(() -> session, "JPA");
            TransactionExecution outer = new FakeTx(true);
            TransactionExecution inner = new FakeTx(true);

            TransactionSynchronizationManager.initSynchronization();
            listener.beforeBegin(outer);
            Long outerId = session.context.transactionId();
            assertNotNull(outerId);
            listener.afterBegin(outer, null);

            List<TransactionSynchronization> outerSyncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(1, outerSyncs.size());

            // Simulate Spring suspending outer tx before starting REQUIRES_NEW inner tx
            outerSyncs.forEach(TransactionSynchronization::suspend);
            TransactionSynchronizationManager.clearSynchronization();
            assertNull(session.context.transactionId(), "Suspended outer transaction must not leak txId");

            TransactionSynchronizationManager.initSynchronization();
            listener.beforeBegin(inner);
            Long innerId = session.context.transactionId();
            assertNotNull(innerId);
            assertNotEquals(outerId, innerId);
            listener.afterBegin(inner, null);
            listener.beforeCommit(inner);
            listener.afterCommit(inner, null);
            TransactionSynchronizationManager.clearSynchronization();

            // Simulate Spring resuming outer tx
            TransactionSynchronizationManager.initSynchronization();
            outerSyncs.forEach(TransactionSynchronization::resume);
            assertEquals(outerId, session.context.transactionId(),
                    "Resumed outer transaction must retain its original txId without ambiguity");

            listener.beforeCommit(outer);
            listener.afterCommit(outer, null);
            assertNull(session.context.transactionId());
        }
    }

    @Test
    void notSupportedSuspendsAndRestoresOuterTransactionId() throws Exception {
        try (CaptureSession session = CaptureSession.open(temp.resolve("not-supported.jsonl"), 128, Duration.ofSeconds(2))) {
            CaptureTransactionListener listener = new CaptureTransactionListener(() -> session, "JPA");
            TransactionExecution outer = new FakeTx(true);

            TransactionSynchronizationManager.initSynchronization();
            listener.beforeBegin(outer);
            Long outerId = session.context.transactionId();
            listener.afterBegin(outer, null);
            List<TransactionSynchronization> outerSyncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());

            outerSyncs.forEach(TransactionSynchronization::suspend);
            assertNull(session.context.transactionId());

            outerSyncs.forEach(TransactionSynchronization::resume);
            assertEquals(outerId, session.context.transactionId());

            listener.beforeCommit(outer);
            listener.afterCommit(outer, null);
            assertNull(session.context.transactionId());
        }
    }

    @Test
    void nestedBeginWithoutSuspensionMarksOuterTransactionAmbiguous() throws Exception {
        try (CaptureSession session = CaptureSession.open(temp.resolve("ambiguous.jsonl"), 128, Duration.ofSeconds(2))) {
            CaptureTransactionListener listener = new CaptureTransactionListener(() -> session, "JDBC");
            TransactionExecution outer = new FakeTx(true);
            TransactionExecution inner = new FakeTx(true);

            listener.beforeBegin(outer);
            listener.afterBegin(outer, null);
            listener.beforeBegin(inner);
            Long innerId = session.context.transactionId();
            assertNotNull(innerId);
            listener.afterBegin(inner, null);
            listener.beforeCommit(inner);
            listener.afterCommit(inner, null);

            assertNull(session.context.transactionId(),
                    "Without suspension synchronization, nested outer tx must stay conservatively ambiguous");
            listener.beforeRollback(outer);
            listener.afterRollback(outer, null);
            assertNull(session.context.transactionId());
        }
    }

    private record FakeTx(boolean newTx) implements TransactionExecution {
        @Override
        public String getTransactionName() {
            return "test-tx";
        }

        @Override
        public boolean isNewTransaction() {
            return newTx;
        }

        @Override
        public void setRollbackOnly() {}

        @Override
        public boolean isRollbackOnly() {
            return false;
        }

        @Override
        public boolean isCompleted() {
            return false;
        }
    }
}
