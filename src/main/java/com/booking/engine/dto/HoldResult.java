package com.booking.engine.dto;

import java.time.Instant;
import java.util.List;

public record HoldResult(Long holdId, Instant expiresAt, List<NightStateDTO> nights) {
}
