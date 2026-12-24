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
        return trace == null || trace.ambiguous ? null : trace.id;
    }

    void beginTransaction(TransactionExecution execution, long id) {
        State state = current.get();
        if (state == null) {
            state = new State(null);
            current.set(state);
        }
        Transaction previous = state.transactions.peek();
        if (previous != null) {
            // The listener does not expose resource suspension/resumption boundaries.
            previous.ambiguous = true;
        }
        state.transactions.push(new Transaction(execution, id));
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

        Transaction(TransactionExecution execution, long id) {
            this.execution = execution;
            this.id = id;
        }
    }
}
