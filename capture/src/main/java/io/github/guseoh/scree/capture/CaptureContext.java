package io.github.guseoh.scree.capture;

import org.springframework.transaction.TransactionExecution;

import java.util.ArrayDeque;
import java.util.Deque;

final class CaptureContext {
    private final ThreadLocal<State> current = new ThreadLocal<>();

    State enterRequest(long requestId) {
        State previous = current.get();
        current.set(new State(requestId));
        return previous;
    }

    void leaveRequest(State previous) {
        if (previous == null) {
            current.remove();
        } else {
            current.set(previous);
        }
    }

    Long requestId() {
        State state = current.get();
        return state == null ? null : state.requestId;
    }

    Long transactionId() {
        Transaction trace = trace();
        return trace == null || trace.ambiguous || trace.suspended ? null : trace.id;
    }

    void beginTransaction(TransactionExecution execution, long id) {
        State state = current.get();
        if (state == null) {
            state = new State(null);
            current.set(state);
        }
        Transaction previous = state.transactions.peek();
        if (previous != null && !previous.suspended) {
            // The listener did not observe a suspension boundary before the nested begin.
            previous.ambiguous = true;
        }
        state.transactions.push(new Transaction(execution, id));
    }

    void suspendTransaction(TransactionExecution execution) {
        setSuspended(execution, true);
    }

    void resumeTransaction(TransactionExecution execution) {
        setSuspended(execution, false);
    }

    private void setSuspended(TransactionExecution execution, boolean suspended) {
        State state = current.get();
        if (state == null) {
            return;
        }
        for (Transaction trace : state.transactions) {
            if (trace.execution == execution) {
                trace.suspended = suspended;
                return;
            }
        }
    }

    Transaction trace() {
        State state = current.get();
        return state == null ? null : state.transactions.peek();
    }

    void endTransaction(TransactionExecution execution) {
        State state = current.get();
        if (state == null) {
            return;
        }
        state.transactions.removeIf(trace -> trace.execution == execution);
        if (state.requestId == null && state.transactions.isEmpty()) {
            current.remove();
        }
    }

    static final class State {
        final Long requestId;
        final Deque<Transaction> transactions = new ArrayDeque<>();

        State(Long requestId) {
            this.requestId = requestId;
        }
    }

    static final class Transaction {
        final TransactionExecution execution;
        final long id;
        boolean ambiguous;
        boolean suspended;

        Transaction(TransactionExecution execution, long id) {
            this.execution = execution;
            this.id = id;
        }
    }
}
