package com.booking.engine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/** Rooms held for a guest while they finish booking. Expires if not confirmed in time. */
@Entity
@Table(name = "inventory_hold", uniqueConstraints =
    @UniqueConstraint(name = "uk_inventory_hold_request", columnNames = {"property_id", "request_id"}))
@Getter
@Setter
@NoArgsConstructor
public class InventoryHold {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "property_id", nullable = false)
    private Long propertyId;

    @Column(name = "room_type_id", nullable = false)
    private Long roomTypeId;

    @Column(name = "arrival_date", nullable = false)
    private LocalDate arrivalDate;

    @Column(name = "departure_date", nullable = false)
    private LocalDate departureDate;

    @Column(name = "rooms_held", nullable = false)
    private int roomsHeld;

    @Column(name = "session_token", length = 100)
    private String sessionToken;

    @Column(name = "temporary_reservation_id", length = 100)
    private String temporaryReservationId;

    /** Request that created the hold, so a retry returns the same hold. */
    @Column(name = "request_id", nullable = false, length = 64)
    private String requestId;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "released", nullable = false)
    private boolean released;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "converted_to_reservation_id")
    private Long convertedToReservationId;

    @Version
    @Column(name = "version", nullable = false)
    private long version;
}
