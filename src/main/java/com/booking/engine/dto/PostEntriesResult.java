package com.booking.engine.dto;

import java.util.List;

/**
 * @param replayed true when the request id had already been applied; nothing new was written
 * @param forcedNights nights that were oversold on purpose (only possible with allowOverbook)
 */
public record PostEntriesResult(
    boolean replayed, List<Long> entryIds, List<NightFailureDTO> forcedNights, List<NightStateDTO> nights) {
}
