package io.github.guseoh.scree.testbed;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class EntriesController {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    EntriesController(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @GetMapping("/entries/{id}")
    String readInTransaction(@PathVariable("id") int id) {
        return transactions.execute(status -> read(id));
    }

    @GetMapping("/direct/{id}")
    String readDirectly(@PathVariable("id") int id) {
        return read(id);
    }

    @PostMapping("/entries/{id}")
    void write(@PathVariable("id") int id, @RequestBody String value) {
        transactions.executeWithoutResult(status -> insert(id, value));
    }

    @PostMapping("/rollback/{id}")
    void rollBack(@PathVariable("id") int id, @RequestBody String value) {
        transactions.executeWithoutResult(status -> {
            insert(id, value);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Testbed rollback");
        });
    }

    private String read(int id) {
        return jdbc.queryForObject("SELECT entry_value FROM entries WHERE id = ?", String.class, id);
    }

    private void insert(int id, String value) {
        jdbc.update("INSERT INTO entries (id, entry_value) VALUES (?, ?)", id, value);
    }
}
