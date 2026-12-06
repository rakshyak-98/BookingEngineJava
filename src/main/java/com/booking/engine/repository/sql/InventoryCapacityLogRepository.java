package com.booking.engine.repository.sql;

import com.booking.engine.entity.InventoryCapacityLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface InventoryCapacityLogRepository extends JpaRepository<InventoryCapacityLog, Long> {
}
