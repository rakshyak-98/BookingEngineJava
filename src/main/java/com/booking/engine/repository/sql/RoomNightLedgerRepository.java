package com.booking.engine.repository.sql;

import com.booking.engine.entity.LedgerKind;
import com.booking.engine.entity.RoomNightLedgerEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

/** Insert-only: nothing here updates or deletes. */
@Repository
public interface RoomNightLedgerRepository extends JpaRepository<RoomNightLedgerEntry, Long> {

    record HeldRow(Long roomTypeId, LocalDate stayDate, Long rooms) {
    }

    record KindSum(Long roomTypeId, LocalDate stayDate, LedgerKind kind, Long total) {
    }

    boolean existsByPropertyIdAndRequestId(Long propertyId, String requestId);

    List<RoomNightLedgerEntry> findByPropertyIdAndRequestIdOrderByIdAsc(Long propertyId, String requestId);

    /** Rooms this source currently holds on one night (sum of its entries). */
    @Query("select coalesce(sum(l.delta), 0) from RoomNightLedgerEntry l where l.propertyId = :propertyId"
        + " and l.kind = :kind and l.sourceId = :sourceId and l.roomTypeId = :roomTypeId and l.stayDate = :stayDate")
    long netFor(@Param("propertyId") Long propertyId, @Param("kind") LedgerKind kind,
                @Param("sourceId") Long sourceId, @Param("roomTypeId") Long roomTypeId,
                @Param("stayDate") LocalDate stayDate);

    /** What the ledger says this source holds, per room type and night, only above zero. */
    @Query("select new com.booking.engine.repository.sql.RoomNightLedgerRepository$HeldRow("
        + "l.roomTypeId, l.stayDate, sum(l.delta)) from RoomNightLedgerEntry l"
        + " where l.propertyId = :propertyId and l.kind = :kind and l.sourceId = :sourceId"
        + " group by l.roomTypeId, l.stayDate having sum(l.delta) > 0 order by l.roomTypeId, l.stayDate")
    List<HeldRow> heldBy(@Param("propertyId") Long propertyId, @Param("kind") LedgerKind kind,
                         @Param("sourceId") Long sourceId);

    @Query("select new com.booking.engine.repository.sql.RoomNightLedgerRepository$KindSum("
        + "l.roomTypeId, l.stayDate, l.kind, sum(l.delta)) from RoomNightLedgerEntry l"
        + " where l.propertyId = :propertyId and l.stayDate between :from and :to"
        + " group by l.roomTypeId, l.stayDate, l.kind")
    List<KindSum> sumsByKind(@Param("propertyId") Long propertyId, @Param("from") LocalDate from,
                             @Param("to") LocalDate to);
}
