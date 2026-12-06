package com.booking.engine.service;

import com.booking.engine.dto.CapacityChangeResult;
import com.booking.engine.dto.ExpireHoldsResult;
import com.booking.engine.dto.HoldResult;
import com.booking.engine.dto.NightCapacityChanges;
import com.booking.engine.dto.NightFailureDTO;
import com.booking.engine.dto.PostEntriesCommand;
import com.booking.engine.dto.PostEntriesResult;
import com.booking.engine.dto.ReconcileResult;
import com.booking.engine.dto.RequestContext;
import com.booking.engine.dto.RoomLedgerEntryInput;
import com.booking.engine.dto.SetNightCapacityCommand;
import com.booking.engine.dto.StayResult;
import com.booking.engine.entity.LedgerKind;
import com.booking.engine.entity.RoomInventory;
import com.booking.engine.exception.RoomInventoryException;
import com.booking.engine.repository.sql.RoomInventoryRepository;
import com.booking.engine.service.InventoryHoldService.*;
import com.booking.engine.service.RoomNightLedgerService.BookDirectCommand;
import com.booking.engine.service.StayInventoryService.*;
import com.booking.engine.service.impl.BusinessDateResolver;
import com.booking.engine.service.impl.InventoryHoldServiceImpl;
import com.booking.engine.service.impl.RoomNightLedgerServiceImpl;
import com.booking.engine.service.impl.StayInventoryServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the real services against H2, outside a test transaction, so every service call commits or rolls back on
 * its own exactly as in production.
 */
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ContextConfiguration(classes = RoomInventoryLedgerIntegrationTest.Cfg.class)
@DisplayName("Room-night inventory ledger")
class RoomInventoryLedgerIntegrationTest {

    static final Long PROPERTY = 1L;
    static final Long DELUXE = 10L;
    static final Long SUITE = 20L;
    static final LocalDate TODAY = LocalDate.of(2026, 12, 6);

    static class MutableClock extends Clock {
        Instant now = TODAY.atStartOfDay().toInstant(ZoneOffset.UTC);

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan("com.booking.engine.entity")
    @EnableJpaRepositories("com.booking.engine.repository.sql")
    @Import({RoomNightLedgerServiceImpl.class, InventoryHoldServiceImpl.class, StayInventoryServiceImpl.class,
        BusinessDateResolver.class})
    static class Cfg {
        @Bean MutableClock clock() { return new MutableClock(); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @Autowired RoomNightLedgerService ledger;
    @Autowired InventoryHoldService holds;
    @Autowired StayInventoryService stays;
    @Autowired RoomInventoryRepository inventory;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;

    @BeforeEach
    void openInventory() {
        for (String t : List.of("room_night_ledger", "inventory_hold", "inventory_capacity_log", "room_inventory")) {
            jdbc.update("delete from " + t);
        }
        clock.now = TODAY.atStartOfDay().toInstant(ZoneOffset.UTC);
        for (int i = -2; i < 10; i++) {
            inventory.save(RoomInventory.open(PROPERTY, DELUXE, TODAY.plusDays(i), 3));
            inventory.save(RoomInventory.open(PROPERTY, SUITE, TODAY.plusDays(i), 2));
        }
    }

    static RequestContext ctx() {
        return new RequestContext(PROPERTY, UUID.randomUUID().toString(), 7L, "TEST");
    }

    static RequestContext ctx(String requestId) {
        return new RequestContext(PROPERTY, requestId, 7L, "TEST");
    }

    RoomInventory night(Long roomType, int offset) {
        return inventory.findAll().stream()
            .filter(r -> r.getRoomTypeId().equals(roomType) && r.getStayDate().equals(TODAY.plusDays(offset)))
            .findFirst().orElseThrow();
    }

    PostEntriesResult book(Long roomType, int fromOffset, int toOffset, long reservationId, boolean overbook) {
        return ledger.bookDirect(new BookDirectCommand(ctx(), roomType, TODAY.plusDays(fromOffset),
            TODAY.plusDays(toOffset), List.of(reservationId), overbook));
    }

    long ledgerRows() {
        return jdbc.queryForObject("select count(*) from room_night_ledger", Long.class);
    }

    RoomInventoryException refused(Runnable r) {
        return assertThrows(RoomInventoryException.class, r::run);
    }

    // ------------------------------------------------------------------ postEntries

    @Test
    @DisplayName("bookDirect takes one room per night and updates the counters")
    void bookDirectTakesRooms() {
        PostEntriesResult r = book(DELUXE, 0, 3, 501, false);

        assertFalse(r.replayed());
        assertEquals(3, r.entryIds().size());
        assertEquals(3, ledgerRows());
        for (int i = 0; i < 3; i++) {
            assertEquals(1, night(DELUXE, i).getReservedRooms());
            assertEquals(2, night(DELUXE, i).available());
        }
        assertEquals(0, night(DELUXE, 3).getReservedRooms());
    }

    @Test
    @DisplayName("a sold-out night refuses the whole call and writes nothing")
    void soldOutRefusesEverything() {
        book(DELUXE, 1, 2, 501, false);
        book(DELUXE, 1, 2, 502, false);
        book(DELUXE, 1, 2, 503, false);

        RoomInventoryException e = refused(() -> book(DELUXE, 0, 3, 504, false));

        assertEquals("INSUFFICIENT_INVENTORY", e.getCode());
        assertEquals(3, ledgerRows());
        assertEquals(0, night(DELUXE, 0).getReservedRooms());
        assertEquals(0, night(DELUXE, 2).getReservedRooms());
        @SuppressWarnings("unchecked") List<NightFailureDTO> failures = (List<NightFailureDTO>) e.getDetails();
        assertEquals(1, failures.size());
        assertEquals(NightFailureDTO.Reason.SOLD_OUT, failures.get(0).reason());
        assertEquals(TODAY.plusDays(1), failures.get(0).stayDate());
    }

    @Test
    @DisplayName("the overbooking allowance sells extra rooms; allowOverbook forces and flags them")
    void overbooking() {
        ledger.setNightCapacity(new SetNightCapacityCommand(PROPERTY, SUITE, TODAY, TODAY.plusDays(1),
            new NightCapacityChanges(null, null, null, 1, null, null, null, null, null), 7L, "TEST", null, false, false));
        book(SUITE, 0, 1, 601, false);
        book(SUITE, 0, 1, 602, false);
        book(SUITE, 0, 1, 603, false); // third room is inside the allowance of 1
        assertEquals(-1, night(SUITE, 0).available());

        assertEquals("INSUFFICIENT_INVENTORY", refused(() -> book(SUITE, 0, 1, 604, false)).getCode());

        PostEntriesResult forced = book(SUITE, 0, 1, 605, true);
        assertEquals(1, forced.forcedNights().size());
        assertEquals(-2, night(SUITE, 0).available());
        assertEquals(Long.valueOf(1), jdbc.queryForObject(
            "select count(*) from room_night_ledger where forced = true", Long.class));
    }

    @Test
    @DisplayName("stop sell refuses new rooms with STOP_SELL")
    void stopSell() {
        ledger.setNightCapacity(new SetNightCapacityCommand(PROPERTY, DELUXE, TODAY, TODAY,
            new NightCapacityChanges(null, null, null, null, true, null, null, null, null), 7L, "TEST", null, false, false));

        RoomInventoryException e = refused(() -> book(DELUXE, 0, 1, 701, false));

        @SuppressWarnings("unchecked") List<NightFailureDTO> failures = (List<NightFailureDTO>) e.getDetails();
        assertEquals(NightFailureDTO.Reason.STOP_SELL, failures.get(0).reason());
        assertEquals(0, night(DELUXE, 0).bookable());
    }

    @Test
    @DisplayName("repeating a request id returns the current state and writes nothing")
    void replay() {
        RequestContext c = ctx();
        BookDirectCommand cmd = new BookDirectCommand(c, DELUXE, TODAY, TODAY.plusDays(2), List.of(801L), false);

        PostEntriesResult first = ledger.bookDirect(cmd);
        PostEntriesResult again = ledger.bookDirect(cmd);

        assertFalse(first.replayed());
        assertTrue(again.replayed());
        assertEquals(2, ledgerRows());
        assertEquals(1, night(DELUXE, 0).getReservedRooms());
    }

    @Test
    @DisplayName("nights before the business date are closed")
    void pastNightsClosed() {
        RoomInventoryException e = refused(() -> book(DELUXE, -1, 1, 901, false));
        assertEquals("PAST_BUSINESS_DATE", e.getCode());
        assertEquals(0, ledgerRows());

        PostEntriesResult ok = ledger.postEntries(new PostEntriesCommand(PROPERTY, UUID.randomUUID().toString(), 7L,
            "TEST", false, true, List.of(new RoomLedgerEntryInput(LedgerKind.RESERVATION, 901L, DELUXE,
                TODAY.minusDays(1), 1, "BOOKED"))));
        assertFalse(ok.replayed());
        assertEquals(1, night(DELUXE, -1).getReservedRooms());
    }

    @Test
    @DisplayName("a source cannot give back more rooms than it holds")
    void cannotOverRelease() {
        book(DELUXE, 0, 1, 1001, false);
        book(DELUXE, 0, 1, 1002, false);

        RoomInventoryException e = refused(() -> ledger.postEntries(new PostEntriesCommand(PROPERTY,
            UUID.randomUUID().toString(), 7L, "TEST", List.of(new RoomLedgerEntryInput(LedgerKind.RESERVATION, 1003L,
                DELUXE, TODAY, -1, "CANCELLED")))));

        assertEquals("NOTHING_TO_RELEASE", e.getCode());
        assertEquals(2, night(DELUXE, 0).getReservedRooms());
    }

    @Test
    @DisplayName("inventory that is not open for a night is refused")
    void inventoryNotOpen() {
        RoomInventoryException e = refused(() -> book(DELUXE, 8, 12, 1101, false));
        assertEquals("INVENTORY_NOT_OPEN", e.getCode());
    }

    @Test
    @DisplayName("duplicate or zero entries are rejected before anything is touched")
    void validation() {
        RoomLedgerEntryInput e1 = new RoomLedgerEntryInput(LedgerKind.RESERVATION, 1L, DELUXE, TODAY, 1, "BOOKED");
        assertEquals("VALIDATION_ERROR", refused(() -> ledger.postEntries(new PostEntriesCommand(PROPERTY,
            "r", 7L, "TEST", List.of(e1, e1)))).getCode());
        assertEquals("VALIDATION_ERROR", refused(() -> ledger.postEntries(new PostEntriesCommand(PROPERTY,
            "r", 7L, "TEST", List.of(new RoomLedgerEntryInput(LedgerKind.RESERVATION, 1L, DELUXE, TODAY, 0, "X")))))
            .getCode());
    }

    @Test
    @DisplayName("day use is tracked but does not reduce overnight availability")
    void dayUse() {
        ledger.bookDirect(new BookDirectCommand(ctx(), DELUXE, TODAY, TODAY, List.of(1201L), false));

        assertEquals(1, night(DELUXE, 0).getDayUseRooms());
        assertEquals(3, night(DELUXE, 0).available());
    }

    // ------------------------------------------------------------------ holds

    HoldResult hold(String requestId, int rooms, int from, int to) {
        return holds.hold(new HoldCommand(ctx(requestId), DELUXE, TODAY.plusDays(from), TODAY.plusDays(to), rooms,
            "session", null, 15));
    }

    @Test
    @DisplayName("a hold takes rooms; a retry of the same request returns the same hold")
    void holdAndRetry() {
        HoldResult first = hold("hold-1", 2, 0, 2);
        HoldResult again = hold("hold-1", 2, 0, 2);

        assertEquals(first.holdId(), again.holdId());
        assertEquals(2, night(DELUXE, 0).getHeldRooms());
        assertEquals(1, night(DELUXE, 0).available());
        assertEquals(2, ledgerRows());
        assertEquals(1, jdbc.queryForObject("select count(*) from inventory_hold", Long.class));
    }

    @Test
    @DisplayName("booking a hold swaps the held rooms for reservations in one step")
    void bookHold() {
        HoldResult h = hold("hold-2", 2, 0, 2);

        BookResult r = holds.book(new BookCommand(ctx(), h.holdId(), List.of(11L, 12L), false));

        assertTrue(r.holdConverted());
        assertEquals(0, night(DELUXE, 0).getHeldRooms());
        assertEquals(2, night(DELUXE, 0).getReservedRooms());
        assertEquals(1, night(DELUXE, 1).available());
        assertEquals("HOLD_ALREADY_CONVERTED", refused(() ->
            holds.book(new BookCommand(ctx(), h.holdId(), List.of(11L, 12L), false))).getCode());
    }

    @Test
    @DisplayName("booking needs one reservation per held room")
    void bookNeedsRightCount() {
        HoldResult h = hold("hold-3", 2, 0, 1);
        assertEquals("VALIDATION_ERROR", refused(() ->
            holds.book(new BookCommand(ctx(), h.holdId(), List.of(11L), false))).getCode());
    }

    @Test
    @DisplayName("releasing a hold gives the rooms back, and twice is harmless")
    void releaseHold() {
        HoldResult h = hold("hold-4", 2, 0, 2);

        ReleaseResult r1 = holds.releaseHold(new ReleaseHoldCommand(ctx(), h.holdId(), ReleaseReason.RELEASED));
        ReleaseResult r2 = holds.releaseHold(new ReleaseHoldCommand(ctx(), h.holdId(), ReleaseReason.RELEASED));

        assertTrue(r1.released());
        assertFalse(r2.released());
        assertEquals(0, night(DELUXE, 0).getHeldRooms());
        assertEquals(3, night(DELUXE, 0).available());
    }

    @Test
    @DisplayName("the expiry sweep releases only holds whose timer ran out, and is safe to repeat")
    void expireHolds() {
        hold("hold-5", 1, 0, 1);
        clock.now = clock.now.plus(Duration.ofMinutes(10));
        hold("hold-6", 1, 0, 1);
        clock.now = clock.now.plus(Duration.ofMinutes(10)); // hold-5 is 20 min old (expired), hold-6 is 10 min old

        ExpireHoldsResult r = holds.expireHolds(new ExpireHoldsCommand(PROPERTY, null, null, 50));
        ExpireHoldsResult again = holds.expireHolds(new ExpireHoldsCommand(PROPERTY, null, null, 50));

        assertEquals(1, r.expired());
        assertEquals(0, again.expired());
        assertTrue(r.failed().isEmpty());
        assertEquals(1, night(DELUXE, 0).getHeldRooms());
    }

    @Test
    @DisplayName("booking an expired hold re-checks availability and can fail")
    void bookAfterExpiry() {
        HoldResult h = hold("hold-7", 1, 0, 1);
        clock.now = clock.now.plus(Duration.ofMinutes(30));
        holds.expireHolds(new ExpireHoldsCommand(PROPERTY, null, null, 50));
        book(DELUXE, 0, 1, 21, false);
        book(DELUXE, 0, 1, 22, false);
        book(DELUXE, 0, 1, 23, false);

        assertEquals("INSUFFICIENT_INVENTORY", refused(() ->
            holds.book(new BookCommand(ctx(), h.holdId(), List.of(24L), false))).getCode());
    }

    // ------------------------------------------------------------------ stays

    @Test
    @DisplayName("cancel gives back everything held; cancelling again changes nothing")
    void cancel() {
        book(DELUXE, 0, 3, 2001, false);

        StayResult first = stays.cancelReservation(new CancelReservationCommand(ctx(), 2001L, null, null));
        StayResult second = stays.cancelReservation(new CancelReservationCommand(ctx(), 2001L, null, null));

        assertFalse(first.noChange());
        assertTrue(second.noChange());
        assertEquals(0, night(DELUXE, 0).getReservedRooms());
        assertEquals(0, night(DELUXE, 2).getReservedRooms());
        assertEquals(6, ledgerRows());
    }

    @Test
    @DisplayName("a reservation whose arrival is before the business date cannot be cancelled")
    void cancelAfterArrival() {
        ledger.postEntries(new PostEntriesCommand(PROPERTY, UUID.randomUUID().toString(), 7L, "TEST", false, true,
            List.of(new RoomLedgerEntryInput(LedgerKind.RESERVATION, 2002L, DELUXE, TODAY.minusDays(1), 1, "BOOKED"),
                new RoomLedgerEntryInput(LedgerKind.RESERVATION, 2002L, DELUXE, TODAY, 1, "BOOKED"))));

        assertEquals("ARRIVAL_DATE_PASSED", refused(() ->
            stays.cancelReservation(new CancelReservationCommand(ctx(), 2002L, null, null))).getCode());
    }

    @Test
    @DisplayName("changeStay sends only the difference, and never changes the room count")
    void changeStay() {
        book(DELUXE, 0, 3, 3001, false); // nights 0,1,2

        stays.changeStay(new ChangeStayCommand(ctx(), 3001L, DELUXE, TODAY.plusDays(1), TODAY.plusDays(5), null, null,
            false, false)); // drop night 0, add nights 3,4

        assertEquals(0, night(DELUXE, 0).getReservedRooms());
        assertEquals(1, night(DELUXE, 1).getReservedRooms());
        assertEquals(1, night(DELUXE, 4).getReservedRooms());
        assertEquals(3 + 3, ledgerRows());
        assertEquals("ROOMS_CHANGE_NOT_ALLOWED", refused(() -> stays.changeStay(new ChangeStayCommand(ctx(), 3001L,
            DELUXE, TODAY.plusDays(1), TODAY.plusDays(5), 2, null, false, false))).getCode());
    }

    @Test
    @DisplayName("moveRoomType swaps room type for the nights still open, checked together")
    void moveRoomType() {
        book(DELUXE, 0, 2, 4001, false);

        stays.moveRoomType(new MoveRoomTypeCommand(ctx(), 4001L, DELUXE, SUITE, null, false));

        assertEquals(0, night(DELUXE, 0).getReservedRooms());
        assertEquals(1, night(SUITE, 0).getReservedRooms());
        assertEquals(1, night(SUITE, 1).getReservedRooms());
    }

    @Test
    @DisplayName("setReservationNights makes the ledger match a channel booking, repeatedly")
    void setReservationNights() {
        SetReservationNightsCommand base = new SetReservationNightsCommand(ctx(), 5001L, DELUXE, TODAY,
            TODAY.plusDays(2), 1, "CHANNEL_SYNC", true);
        stays.setReservationNights(base);
        StayResult same = stays.setReservationNights(new SetReservationNightsCommand(ctx(), 5001L, DELUXE, TODAY,
            TODAY.plusDays(2), 1, "CHANNEL_SYNC", true));
        assertTrue(same.noChange());

        stays.setReservationNights(new SetReservationNightsCommand(ctx(), 5001L, DELUXE, TODAY, TODAY.plusDays(2), 0,
            "CANCELLED", true));
        assertEquals(0, night(DELUXE, 0).getReservedRooms());
    }

    // ------------------------------------------------------------------ group blocks

    @Test
    @DisplayName("a group block is taken, picked up by members, returned and released")
    void groupBlock() {
        stays.setGroupBlock(new SetGroupBlockCommand(ctx(), 9L, DELUXE, TODAY, TODAY.plusDays(2), 2, false));
        assertEquals(2, night(DELUXE, 0).getGroupBlockedRooms());
        assertEquals(1, night(DELUXE, 0).available());

        stays.pickupGroupBlock(new PickupGroupBlockCommand(ctx(), 9L, 6001L, DELUXE, TODAY, TODAY.plusDays(2), 1));
        assertEquals(1, night(DELUXE, 0).getGroupBlockedRooms());
        assertEquals(1, night(DELUXE, 0).getReservedRooms());
        assertEquals(1, night(DELUXE, 0).available()); // availability does not change on pickup

        stays.pickupGroupBlock(new PickupGroupBlockCommand(ctx(), 9L, 6002L, DELUXE, TODAY, TODAY.plusDays(2), 1));
        assertEquals("GROUP_BLOCK_EXHAUSTED", refused(() -> stays.pickupGroupBlock(new PickupGroupBlockCommand(
            ctx(), 9L, 6003L, DELUXE, TODAY, TODAY.plusDays(2), 1))).getCode());

        stays.returnToGroupBlock(new ReturnToGroupBlockCommand(ctx(), 9L, 6002L, DELUXE));
        assertEquals(1, night(DELUXE, 0).getGroupBlockedRooms());

        stays.releaseGroupBlock(new ReleaseGroupBlockCommand(ctx(), 9L, null));
        assertEquals(0, night(DELUXE, 0).getGroupBlockedRooms());
        assertEquals(1, night(DELUXE, 0).getReservedRooms());
    }

    @Test
    @DisplayName("shrinking a block gives back only the difference")
    void shrinkBlock() {
        stays.setGroupBlock(new SetGroupBlockCommand(ctx(), 9L, DELUXE, TODAY, TODAY.plusDays(3), 3, false));
        stays.setGroupBlock(new SetGroupBlockCommand(ctx(), 9L, DELUXE, TODAY, TODAY.plusDays(2), 1, false));

        assertEquals(1, night(DELUXE, 0).getGroupBlockedRooms());
        assertEquals(1, night(DELUXE, 1).getGroupBlockedRooms());
        assertEquals(0, night(DELUXE, 2).getGroupBlockedRooms());
    }

    // ------------------------------------------------------------------ capacity

    SetNightCapacityCommand capacity(Long roomType, int from, int to, NightCapacityChanges c, boolean belowBooked) {
        return new SetNightCapacityCommand(PROPERTY, roomType, TODAY.plusDays(from), TODAY.plusDays(to), c, 7L,
            "TEST", UUID.randomUUID().toString(), belowBooked, false);
    }

    @Test
    @DisplayName("capacity cannot drop below rooms already booked unless overridden; every change is logged")
    void capacityBelowBooked() {
        book(DELUXE, 0, 1, 7001, false);
        book(DELUXE, 0, 1, 7002, false);
        NightCapacityChanges oneRoom = new NightCapacityChanges(1, null, null, null, null, null, null, null, null);

        assertEquals("CAPACITY_BELOW_BOOKED", refused(() ->
            ledger.setNightCapacity(capacity(DELUXE, 0, 0, oneRoom, false))).getCode());
        assertEquals(3, night(DELUXE, 0).getPhysicalRooms());

        CapacityChangeResult r = ledger.setNightCapacity(capacity(DELUXE, 0, 0, oneRoom, true));
        assertEquals(1, r.nightsChanged());
        assertEquals(1, night(DELUXE, 0).getPhysicalRooms());
        assertEquals(1, jdbc.queryForObject("select count(*) from inventory_capacity_log", Long.class));
        String after = jdbc.queryForObject("select after_state from inventory_capacity_log", String.class);
        assertTrue(after.contains("\"physicalRooms\":1"));
    }

    @Test
    @DisplayName("out-of-order rooms cannot exceed physical rooms, and ranges must be fully open")
    void capacityValidation() {
        assertEquals("VALIDATION_ERROR", refused(() -> ledger.setNightCapacity(capacity(DELUXE, 0, 0,
            new NightCapacityChanges(null, 4, null, null, null, null, null, null, null), false))).getCode());
        RoomInventoryException e = refused(() -> ledger.setNightCapacity(capacity(DELUXE, 8, 12,
            new NightCapacityChanges(null, 1, null, null, null, null, null, null, null), false)));
        assertEquals("INVENTORY_NOT_OPEN", e.getCode());
        assertEquals(3, night(DELUXE, 8).getPhysicalRooms() - night(DELUXE, 8).getOooRooms());
        assertEquals("VALIDATION_ERROR", refused(() -> ledger.setNightCapacity(capacity(DELUXE, 0, 500,
            new NightCapacityChanges(null, null, null, 1, null, null, null, null, null), false))).getCode());
        assertEquals("VALIDATION_ERROR", refused(() -> ledger.setNightCapacity(capacity(DELUXE, 0, 1,
            new NightCapacityChanges(null, null, null, null, null, null, null, 5, 2), false))).getCode());
    }

    @Test
    @DisplayName("taking rooms away may not use the overbooking allowance")
    void supplyIgnoresOverbookingAllowance() {
        ledger.setNightCapacity(capacity(DELUXE, 0, 0,
            new NightCapacityChanges(null, null, null, 2, null, null, null, null, null), false));
        book(DELUXE, 0, 1, 7101, false);
        book(DELUXE, 0, 1, 7102, false);
        book(DELUXE, 0, 1, 7103, false); // all 3 sold; allowance of 2 unused

        // dropping a physical room would leave available at -1: inside the allowance but still refused
        assertEquals("CAPACITY_BELOW_BOOKED", refused(() -> ledger.setNightCapacity(capacity(DELUXE, 0, 0,
            new NightCapacityChanges(2, null, null, null, null, null, null, null, null), false))).getCode());
    }

    // ------------------------------------------------------------------ reconcile

    @Test
    @DisplayName("reconcile finds counters that drifted from the ledger and repairs them on request")
    void reconcile() {
        book(DELUXE, 0, 2, 8001, false);
        assertTrue(stays.reconcile(new ReconcileCommand(PROPERTY, null, null, false)).drift().isEmpty());

        jdbc.update("update room_inventory set reserved_rooms = 3 where room_type_id = ? and stay_date = ?",
            DELUXE, java.sql.Date.valueOf(TODAY));

        ReconcileResult report = stays.reconcile(new ReconcileCommand(PROPERTY, null, null, false));
        assertEquals(1, report.drift().size());
        assertEquals(3, report.drift().get(0).counters().reserved());
        assertEquals(1, report.drift().get(0).ledger().reserved());
        assertEquals(0, report.repaired());

        ReconcileResult fixed = stays.reconcile(new ReconcileCommand(PROPERTY, null, null, true));
        assertEquals(1, fixed.repaired());
        assertEquals(1, night(DELUXE, 0).getReservedRooms());
        assertTrue(stays.reconcile(new ReconcileCommand(PROPERTY, null, null, false)).drift().isEmpty());
    }
}
