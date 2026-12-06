package com.booking.engine.service;

import com.booking.engine.dto.CapacityChangeResult;
import com.booking.engine.dto.PostEntriesCommand;
import com.booking.engine.dto.PostEntriesResult;
import com.booking.engine.dto.RequestContext;
import com.booking.engine.dto.SetNightCapacityCommand;

import java.time.LocalDate;
import java.util.List;

/**
 * The only code allowed to change the booked-room counters on {@code room_inventory}. Every module
 * that takes or gives back rooms goes through {@link #postEntries}.
 */
public interface RoomNightLedgerService {

    /**
     * Writes signed entries to the ledger and moves the night counters by the same amounts, in one
     * transaction. All nights are checked on their net change; a failing night refuses the whole call.
     */
    PostEntriesResult postEntries(PostEntriesCommand command);

    /** Changes the inputs of a night range: physical, out of order, overbooking, stop sell, restrictions. */
    CapacityChangeResult setNightCapacity(SetNightCapacityCommand command);

    /** Books one or more rooms without a hold (front desk, walk-in, API, channel). Day use when arrival = departure. */
    PostEntriesResult bookDirect(BookDirectCommand command);

    record BookDirectCommand(
        RequestContext context, Long roomTypeId, LocalDate arrivalDate, LocalDate departureDate,
        List<Long> reservationIds, boolean allowOverbook) {
    }
}
