package io.github.guseoh.scree.starter.osiv;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TestOrderRepository extends JpaRepository<TestOrder, Long> {
    @Query("SELECT o FROM TestOrder o LEFT JOIN FETCH o.items WHERE o.id = :id")
    Optional<TestOrder> findByIdWithItems(@Param("id") Long id);

    @Query("SELECT DISTINCT o FROM TestOrder o LEFT JOIN FETCH o.items")
    List<TestOrder> findAllWithItems();
}
