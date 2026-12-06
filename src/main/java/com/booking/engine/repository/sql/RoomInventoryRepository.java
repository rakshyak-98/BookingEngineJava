package com.booking.engine.repository.sql;

import com.booking.engine.entity.RoomInventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface RoomInventoryRepository extends JpaRepository<RoomInventory, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RoomInventory r where r.propertyId = :propertyId and r.roomTypeId = :roomTypeId"
        + " and r.stayDate = :stayDate")
    Optional<RoomInventory> lockNight(@Param("propertyId") Long propertyId, @Param("roomTypeId") Long roomTypeId,
                                      @Param("stayDate") LocalDate stayDate);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RoomInventory r where r.propertyId = :propertyId and r.roomTypeId = :roomTypeId"
        + " and r.stayDate between :from and :to order by r.stayDate")
    List<RoomInventory> lockRange(@Param("propertyId") Long propertyId, @Param("roomTypeId") Long roomTypeId,
                                  @Param("from") LocalDate from, @Param("to") LocalDate to);

    List<RoomInventory> findByPropertyIdAndStayDateBetween(Long propertyId, LocalDate from, LocalDate to);
}
