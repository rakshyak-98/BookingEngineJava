package com.booking.engine.dto;

import java.util.List;

/**
 * @param requestId unique per call; a retry with the same id returns the current state and writes nothing
 * @param allowOverbook true only for channel bookings or an explicit override permission
 * @param allowPast true only with an explicit permission: allow entries on nights before the business date
 */
public record PostEntriesCommand(
    Long propertyId, String requestId, Long actorUserId, String sourceSystem,
    boolean allowOverbook, boolean allowPast, List<RoomLedgerEntryInput> entries) {

    public PostEntriesCommand(Long propertyId, String requestId, Long actorUserId, String sourceSystem,
                              List<RoomLedgerEntryInput> entries) {
        this(propertyId, requestId, actorUserId, sourceSystem, false, false, entries);
    }

    public PostEntriesCommand withEntries(List<RoomLedgerEntryInput> newEntries) {
        return new PostEntriesCommand(propertyId, requestId, actorUserId, sourceSystem,
            allowOverbook, allowPast, newEntries);
    }
}
