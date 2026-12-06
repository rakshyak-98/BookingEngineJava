package com.booking.engine.repository.sql;

import com.booking.engine.entity.InventoryHold;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface InventoryHoldRepository extends JpaRepository<InventoryHold, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from InventoryHold h where h.propertyId = :propertyId and h.id = :id")
    Optional<InventoryHold> lockById(@Param("propertyId") Long propertyId, @Param("id") Long id);

    Optional<InventoryHold> findByPropertyIdAndRequestId(Long propertyId, String requestId);

    /** Holds whose timer ran out and that were neither released nor turned into a booking, oldest first. */
    @Query("select h.id from InventoryHold h where h.propertyId = :propertyId and h.released = false"
        + " and h.convertedToReservationId is null and h.expiresAt < :now order by h.expiresAt")
    List<Long> findExpiredIds(@Param("propertyId") Long propertyId, @Param("now") Instant now, Pageable limit);
}
