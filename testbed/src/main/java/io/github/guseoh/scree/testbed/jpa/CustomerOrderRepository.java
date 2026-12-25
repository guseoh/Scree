package io.github.guseoh.scree.testbed.jpa;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CustomerOrderRepository extends JpaRepository<CustomerOrder, Long> {
    @Query("SELECT o FROM CustomerOrder o LEFT JOIN FETCH o.items WHERE o.id = :id")
    Optional<CustomerOrder> findByIdWithItems(@Param("id") Long id);

    @Query("SELECT DISTINCT o FROM CustomerOrder o LEFT JOIN FETCH o.items")
    List<CustomerOrder> findAllWithItems();
}
