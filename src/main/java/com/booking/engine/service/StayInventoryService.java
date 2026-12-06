package com.booking.engine.service;

import com.booking.engine.dto.ReconcileResult;
import com.booking.engine.dto.RequestContext;
import com.booking.engine.dto.StayResult;

import java.time.LocalDate;

/**
 * Stay-level operations on top of the ledger. Each one only works out WHICH entries to send to
 * {@link RoomNightLedgerService#postEntries}; the rules live there. They read what the LEDGER says a
 * source holds (not what the caller thinks), so a repeated or stale request can never release more
 * than is really held.
 */
public interface StayInventoryService {

    /**
     * Gives back every room the ledger says the reservation holds. Refused with ARRIVAL_DATE_PASSED once the
     * arrival is before the business date. Cancelling twice returns noChange.
     */
    StayResult cancelReservation(CancelReservationCommand command);

    /**
     * Makes the reservation hold exactly the nights arrival..departure-1 with the SAME number of rooms. The number
     * of rooms cannot be changed here (ROOMS_CHANGE_NOT_ALLOWED).
     */
    StayResult changeStay(ChangeStayCommand command);

    /**
     * For bookings sold by a channel: makes the reservation hold exactly {@code rooms} per night (0 = nothing),
     * whatever it held before. Nights before the business date are never touched.
     */
    StayResult setReservationNights(SetReservationNightsCommand command);

    /** Moves the reservation's nights on or after the business date to another room type. */
    StayResult moveRoomType(MoveRoomTypeCommand command);

    /** Makes the group's block exactly {@code rooms} per night for the range; other blocked nights are released. */
    StayResult setGroupBlock(SetGroupBlockCommand command);

    /** Gives back everything the group still blocks from the business date onwards. */
    StayResult releaseGroupBlock(ReleaseGroupBlockCommand command);

    /** A group member's reservation takes its rooms out of the block. GROUP_BLOCK_EXHAUSTED if the block is short. */
    StayResult pickupGroupBlock(PickupGroupBlockCommand command);

    /** A group member cancels and the rooms go back into the group's block instead of being sold to the public. */
    StayResult returnToGroupBlock(ReturnToGroupBlockCommand command);

    /**
     * Compares the cached counters with the ledger night by night. With {@code repair} the nights that differ are
     * rewritten from the ledger; nights that have ledger entries but no inventory row are only reported.
     */
    ReconcileResult reconcile(ReconcileCommand command);

    enum CancelReason { CANCELLED, NO_SHOW }

    /** @param roomTypeId only release this room type; null = every room type the reservation holds */
    record CancelReservationCommand(RequestContext context, Long reservationId, Long roomTypeId, CancelReason reason) {
    }

    /** @param rooms optional; must equal the rooms held. @param reason optional override of the automatic reason */
    record ChangeStayCommand(
        RequestContext context, Long reservationId, Long roomTypeId, LocalDate arrivalDate, LocalDate departureDate,
        Integer rooms, String reason, boolean allowOverbook, boolean allowPast) {
    }

    record SetReservationNightsCommand(
        RequestContext context, Long reservationId, Long roomTypeId, LocalDate arrivalDate, LocalDate departureDate,
        int rooms, String reason, boolean allowOverbook) {
    }

    /** @param effectiveDate first night that moves; null or earlier than the business date = the business date */
    record MoveRoomTypeCommand(
        RequestContext context, Long reservationId, Long fromRoomTypeId, Long toRoomTypeId, LocalDate effectiveDate,
        boolean allowOverbook) {
    }

    record SetGroupBlockCommand(
        RequestContext context, Long groupId, Long roomTypeId, LocalDate arrivalDate, LocalDate departureDate,
        int rooms, boolean allowOverbook) {
    }

    /** @param roomTypeId null = every room type the group blocks */
    record ReleaseGroupBlockCommand(RequestContext context, Long groupId, Long roomTypeId) {
    }

    /** @param rooms rooms this reservation takes from the block; null = 1 */
    record PickupGroupBlockCommand(
        RequestContext context, Long groupId, Long reservationId, Long roomTypeId, LocalDate arrivalDate,
        LocalDate departureDate, Integer rooms) {
    }

    record ReturnToGroupBlockCommand(RequestContext context, Long groupId, Long reservationId, Long roomTypeId) {
    }

    /** @param fromDate default: business date. @param toDate default: one year after fromDate */
    record ReconcileCommand(Long propertyId, LocalDate fromDate, LocalDate toDate, boolean repair) {
    }
}
