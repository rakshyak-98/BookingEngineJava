package com.booking.engine.dto;

import com.booking.engine.entity.LedgerKind;

import java.time.LocalDate;

/**
 * One line to post: {@code change} rooms (+ taken, - given back, never 0) for one source on one night.
 *
 * @param sourceId hold id, reservation id or group id, depending on kind
 */
public record RoomLedgerEntryInput(
    LedgerKind kind, Long sourceId, Long roomTypeId, LocalDate stayDate, int change, String reason) {
}
