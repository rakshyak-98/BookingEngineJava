package com.booking.engine.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.time.LocalDate;

/**
 * One immutable line of the room-night ledger: a signed number of rooms taken (+) or given back (-)
 * for one source (hold, reservation or group), room type and night. Rows are only ever inserted.
 */
@Entity
@Immutable
@Table(name = "room_night_ledger", uniqueConstraints = @UniqueConstraint(name = "uk_room_night_ledger_request",
    columnNames = {"request_id", "kind", "source_id", "room_type_id", "stay_date"}), indexes = {
    @Index(name = "ix_room_night_ledger_night", columnList = "property_id, room_type_id, stay_date"),
    @Index(name = "ix_room_night_ledger_source", columnList = "kind, source_id"),
    @Index(name = "ix_room_night_ledger_request", columnList = "property_id, request_id")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class RoomNightLedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "property_id", nullable = false, updatable = false)
    private Long propertyId;

    @Column(name = "room_type_id", nullable = false, updatable = false)
    private Long roomTypeId;

    @Column(name = "stay_date", nullable = false, updatable = false)
    private LocalDate stayDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 20)
    private LedgerKind kind;

    /** hold id, reservation id or group id, depending on kind */
    @Column(name = "source_id", nullable = false, updatable = false)
    private Long sourceId;

    @Column(name = "quantity_delta", nullable = false, updatable = false)
    private int delta;

    @Column(name = "reason", nullable = false, updatable = false, length = 30)
    private String reason;

    /** true when the entry took rooms the night did not have (override / channel booking). */
    @Column(name = "forced", nullable = false, updatable = false)
    private boolean forced;

    @Column(name = "request_id", nullable = false, updatable = false, length = 64)
    private String requestId;

    @Column(name = "actor_user_id", updatable = false)
    private Long actorUserId;

    @Column(name = "source_system", nullable = false, updatable = false, length = 20)
    private String sourceSystem;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
