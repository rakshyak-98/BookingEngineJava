package com.booking.engine.dto;

import java.util.List;

public record ExpireHoldsResult(int expired, List<Failure> failed) {

    public record Failure(Long holdId, String error) {
    }
}
