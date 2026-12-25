package io.github.guseoh.scree.starter.osiv;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "test_orders")
public class TestOrder {
    @Id
    private Long id;

    private String status;

    @OneToMany(cascade = CascadeType.ALL, fetch = FetchType.LAZY, orphanRemoval = true)
    @JoinColumn(name = "order_id")
    private List<TestOrderItem> items = new ArrayList<>();

    protected TestOrder() {}

    public TestOrder(Long id, String status, List<TestOrderItem> items) {
        this.id = id;
        this.status = status;
        this.items.addAll(items);
    }

    public Long getId() {
        return id;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public List<TestOrderItem> getItems() {
        return items;
    }
}
