package com.booking.engine.service;

import com.booking.engine.dto.ExpireHoldsResult;
import com.booking.engine.dto.HoldResult;
import com.booking.engine.dto.NightStateDTO;
import com.booking.engine.dto.RequestContext;

import java.time.LocalDate;
import java.util.List;

/** Rooms held for a guest while they finish booking: place, release, confirm, expire. */
public interface InventoryHoldService {

    /** A retry with the same request id returns the same hold instead of creating a second one. */
    HoldResult hold(HoldCommand command);

    /** Abandon or expiry: gives the held rooms back and marks the hold released. Releasing twice is harmless. */
    ReleaseResult releaseHold(ReleaseHoldCommand command);

    /**
     * Confirm: gives the hold back and takes one reservation per room per night, in one ledger call. If the hold
     * already expired only the reservation entries are written and availability is checked normally.
     */
    BookResult book(BookCommand command);

    /** Sweep: releases every hold whose timer ran out. One failing hold does not stop the others. */
    ExpireHoldsResult expireHolds(ExpireHoldsCommand command);

    record HoldCommand(
        RequestContext context, Long roomTypeId, LocalDate arrivalDate, LocalDate departureDate, int rooms,
        String sessionToken, String temporaryReservationId, int holdMinutes) {
    }

    enum ReleaseReason { RELEASED, EXPIRED }

    record ReleaseHoldCommand(RequestContext context, Long holdId, ReleaseReason reason) {
    }

    record ReleaseResult(boolean released, List<NightStateDTO> nights) {
    }

    /** @param reservationIds one reservation per room; the count must equal the rooms held */
    record BookCommand(RequestContext context, Long holdId, List<Long> reservationIds, boolean allowOverbook) {
    }

    record BookResult(List<NightStateDTO> nights, boolean holdConverted) {
    }

    record ExpireHoldsCommand(Long propertyId, Long actorUserId, String sourceSystem, int limit) {
    }
}
