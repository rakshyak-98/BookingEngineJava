package com.booking.engine.dto;

import java.util.List;

public record CapacityChangeResult(int nightsChanged, List<NightStateDTO> nights) {
}
