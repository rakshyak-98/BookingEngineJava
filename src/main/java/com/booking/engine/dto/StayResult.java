package com.booking.engine.dto;

import java.util.List;

/** Result of a stay-level operation. {@code noChange} means there was nothing to write. */
public record StayResult(
    boolean replayed, List<Long> entryIds, List<NightFailureDTO> forcedNights, List<NightStateDTO> nights,
    boolean noChange) {

    public static final StayResult EMPTY = new StayResult(false, List.of(), List.of(), List.of(), true);

    public static StayResult of(PostEntriesResult r) {
        return new StayResult(r.replayed(), r.entryIds(), r.forcedNights(), r.nights(), false);
    }
}
