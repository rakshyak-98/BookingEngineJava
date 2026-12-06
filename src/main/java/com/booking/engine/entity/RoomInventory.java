package com.booking.engine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/**
 * Room counters for one property, room type and night. The booked counters (reserved, held,
 * group blocked, day use) are a cache of the room-night ledger and are only changed by
 * {@code RoomNightLedgerService}. The capacity inputs (physical, out of order, overbooking ...)
 * are changed through {@code setNightCapacity}.
 */
@Entity
@Table(name = "room_inventory", uniqueConstraints =
    @UniqueConstraint(name = "uk_room_inventory_night", columnNames = {"property_id", "room_type_id", "stay_date"}))
@Getter
@Setter
@NoArgsConstructor
public class RoomInventory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "property_id", nullable = false)
    private Long propertyId;

    @Column(name = "room_type_id", nullable = false)
    private Long roomTypeId;

    @Column(name = "stay_date", nullable = false)
    private LocalDate stayDate;

    @Column(name = "physical_rooms", nullable = false)
    private int physicalRooms;

    @Column(name = "ooo_rooms", nullable = false)
    private int oooRooms;

    @Column(name = "oos_rooms", nullable = false)
    private int oosRooms;

    @Column(name = "reserved_rooms", nullable = false)
    private int reservedRooms;

    @Column(name = "held_rooms", nullable = false)
    private int heldRooms;

    @Column(name = "group_blocked_rooms", nullable = false)
    private int groupBlockedRooms;

    @Column(name = "day_use_rooms", nullable = false)
    private int dayUseRooms;

    /** Extra rooms that may be sold above availability. */
    @Column(name = "overbooking_limit", nullable = false)
    private int overbookingLimit;

    @Column(name = "stop_sell", nullable = false)
    private boolean stopSell;

    @Column(name = "closed_to_arrival", nullable = false)
    private boolean closedToArrival;

    @Column(name = "closed_to_departure", nullable = false)
    private boolean closedToDeparture;

    @Column(name = "min_length_of_stay")
    private Integer minLengthOfStay;

    @Column(name = "max_length_of_stay")
    private Integer maxLengthOfStay;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    public static RoomInventory open(Long propertyId, Long roomTypeId, LocalDate stayDate, int physicalRooms) {
        RoomInventory r = new RoomInventory();
        r.propertyId = propertyId;
        r.roomTypeId = roomTypeId;
        r.stayDate = stayDate;
        r.physicalRooms = physicalRooms;
        return r;
    }

    /** physical - out of order - reserved - held - group blocked. May go negative when overbooked. */
    public int available() {
        return physicalRooms - oooRooms - reservedRooms - heldRooms - groupBlockedRooms;
    }

    /** The one availability formula: rooms that can still be sold on this night. */
    public int bookable() {
        if (stopSell) {
            return 0;
        }
        return Math.max(0, available() + overbookingLimit);
    }
}
