package com.booking.engine.entity;

/** What a room-night ledger entry takes rooms for. */
public enum LedgerKind {
    HOLD(true),
    RESERVATION(true),
    GROUP_BLOCK(true),
    /** Tracked, but does not reduce overnight availability. */
    DAY_USE(false);

    private final boolean consumesAvailability;

    LedgerKind(boolean consumesAvailability) {
        this.consumesAvailability = consumesAvailability;
    }

    public boolean consumesAvailability() {
        return consumesAvailability;
    }
}
