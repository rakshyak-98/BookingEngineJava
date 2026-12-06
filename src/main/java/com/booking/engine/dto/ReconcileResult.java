package com.booking.engine.dto;

import java.time.LocalDate;
import java.util.List;

public record ReconcileResult(LocalDate checkedFrom, LocalDate checkedTo, List<CounterDriftDTO> drift, int repaired) {
}
