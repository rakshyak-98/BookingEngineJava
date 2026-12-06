package com.booking.engine.service.impl;

import com.booking.engine.dto.ExpireHoldsResult;
import com.booking.engine.dto.HoldResult;
import com.booking.engine.dto.NightStateDTO;
import com.booking.engine.dto.PostEntriesCommand;
import com.booking.engine.dto.PostEntriesResult;
import com.booking.engine.dto.RequestContext;
import com.booking.engine.dto.RoomLedgerEntryInput;
import com.booking.engine.entity.InventoryHold;
import com.booking.engine.entity.LedgerKind;
import com.booking.engine.exception.RoomInventoryException;
import com.booking.engine.repository.sql.InventoryHoldRepository;
import com.booking.engine.service.InventoryHoldService;
import com.booking.engine.service.RoomNightLedgerService;
import com.booking.engine.util.StayNights;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Thin caller on top of the ledger: it only works out which entries to send. Two simultaneous sends of the same
 * new hold request can race on the insert of the hold; the unique (property, request) constraint stops the second
 * one and the caller's retry is then answered as a replay.
 */
@Service
@Slf4j
public class InventoryHoldServiceImpl implements InventoryHoldService {

    private static final int DEFAULT_EXPIRE_LIMIT = 200;

    private final InventoryHoldRepository holdRepository;
    private final RoomNightLedgerService ledgerService;
    private final Clock clock;
    /** Each expired hold is released in its own transaction so one failure does not undo the others. */
    private final TransactionTemplate perHoldTransaction;

    public InventoryHoldServiceImpl(InventoryHoldRepository holdRepository, RoomNightLedgerService ledgerService,
                                    Clock clock, PlatformTransactionManager transactionManager) {
        this.holdRepository = holdRepository;
        this.ledgerService = ledgerService;
        this.clock = clock;
        this.perHoldTransaction = new TransactionTemplate(transactionManager);
        this.perHoldTransaction.setPropagationBehavior(
            org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    @Transactional
    public HoldResult hold(HoldCommand cmd) {
        if (cmd.rooms() < 1) {
            throw RoomInventoryException.validation("rooms must be a positive whole number");
        }
        if (cmd.holdMinutes() < 1) {
            throw RoomInventoryException.validation("holdMinutes must be a positive whole number");
        }
        List<LocalDate> nights = StayNights.of(cmd.arrivalDate(), cmd.departureDate());
        RequestContext ctx = cmd.context();

        // A retry of the same request must give back the SAME hold, not create a second one.
        InventoryHold prior = holdRepository.findByPropertyIdAndRequestId(ctx.propertyId(), ctx.requestId()).orElse(null);
        InventoryHold hold = prior;
        if (hold == null) {
            hold = new InventoryHold();
            hold.setPropertyId(ctx.propertyId());
            hold.setRoomTypeId(cmd.roomTypeId());
            hold.setArrivalDate(cmd.arrivalDate());
            hold.setDepartureDate(cmd.departureDate());
            hold.setRoomsHeld(cmd.rooms());
            hold.setSessionToken(cmd.sessionToken());
            hold.setTemporaryReservationId(cmd.temporaryReservationId());
            hold.setRequestId(ctx.requestId());
            hold.setExpiresAt(clock.instant().plus(cmd.holdMinutes(), ChronoUnit.MINUTES));
            hold = holdRepository.saveAndFlush(hold);
        }

        // Day use has no overnight nights and does not reduce availability: record the hold only.
        if (nights.isEmpty()) {
            return new HoldResult(hold.getId(), hold.getExpiresAt(), List.of());
        }
        // For a replay this posts the same entries again, which returns the current state and writes nothing.
        Long holdId = hold.getId();
        PostEntriesResult res = ledgerService.postEntries(new PostEntriesCommand(
            ctx.propertyId(), ctx.requestId(), ctx.actorUserId(), ctx.sourceSystem(),
            nights.stream().map(d -> new RoomLedgerEntryInput(
                LedgerKind.HOLD, holdId, cmd.roomTypeId(), d, cmd.rooms(), "HOLD_PLACED")).toList()));
        return new HoldResult(hold.getId(), hold.getExpiresAt(), res.nights());
    }

    @Override
    @Transactional
    public ReleaseResult releaseHold(ReleaseHoldCommand cmd) {
        RequestContext ctx = cmd.context();
        InventoryHold hold = holdRepository.lockById(ctx.propertyId(), cmd.holdId())
            .orElseThrow(() -> RoomInventoryException.notFound("NOT_FOUND", "Hold not found", null));
        if (hold.isReleased()) {
            return new ReleaseResult(false, List.of());
        }
        List<LocalDate> nights = StayNights.of(hold.getArrivalDate(), hold.getDepartureDate());
        List<NightStateDTO> states = List.of();
        if (!nights.isEmpty()) {
            states = ledgerService.postEntries(new PostEntriesCommand(
                ctx.propertyId(), ctx.requestId(), ctx.actorUserId(), ctx.sourceSystem(),
                nights.stream().map(d -> new RoomLedgerEntryInput(LedgerKind.HOLD, hold.getId(),
                    hold.getRoomTypeId(), d, -hold.getRoomsHeld(), cmd.reason().name())).toList())).nights();
        }
        hold.setReleased(true);
        hold.setReleasedAt(clock.instant());
        holdRepository.save(hold);
        return new ReleaseResult(true, states);
    }

    @Override
    @Transactional
    public BookResult book(BookCommand cmd) {
        RequestContext ctx = cmd.context();
        InventoryHold hold = holdRepository.lockById(ctx.propertyId(), cmd.holdId())
            .orElseThrow(() -> RoomInventoryException.notFound("NOT_FOUND", "Hold not found", null));
        if (hold.getConvertedToReservationId() != null) {
            throw new RoomInventoryException(HttpStatus.CONFLICT, "HOLD_ALREADY_CONVERTED",
                "This hold has already been booked");
        }
        List<Long> reservationIds = cmd.reservationIds() == null ? List.of() : cmd.reservationIds();
        if (reservationIds.size() != hold.getRoomsHeld()) {
            throw RoomInventoryException.unprocessable("VALIDATION_ERROR", "Hold is for " + hold.getRoomsHeld()
                + " room(s) but " + reservationIds.size() + " reservation(s) were given", null);
        }

        List<LocalDate> nights = StayNights.of(hold.getArrivalDate(), hold.getDepartureDate());
        boolean holdStillActive = !hold.isReleased();
        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        if (nights.isEmpty()) {
            for (Long reservationId : reservationIds) {
                entries.add(new RoomLedgerEntryInput(LedgerKind.DAY_USE, reservationId, hold.getRoomTypeId(),
                    hold.getArrivalDate(), 1, "BOOKED"));
            }
        } else {
            for (LocalDate d : nights) {
                if (holdStillActive) {
                    entries.add(new RoomLedgerEntryInput(LedgerKind.HOLD, hold.getId(), hold.getRoomTypeId(), d,
                        -hold.getRoomsHeld(), "CONVERTED"));
                }
                for (Long reservationId : reservationIds) {
                    entries.add(new RoomLedgerEntryInput(LedgerKind.RESERVATION, reservationId,
                        hold.getRoomTypeId(), d, 1, "BOOKED"));
                }
            }
        }
        PostEntriesResult res = ledgerService.postEntries(new PostEntriesCommand(
            ctx.propertyId(), ctx.requestId(), ctx.actorUserId(), ctx.sourceSystem(),
            cmd.allowOverbook(), false, entries));

        hold.setReleased(true);
        if (hold.getReleasedAt() == null) {
            hold.setReleasedAt(clock.instant());
        }
        hold.setConvertedToReservationId(reservationIds.get(0));
        holdRepository.save(hold);
        return new BookResult(res.nights(), holdStillActive);
    }

    @Override
    public ExpireHoldsResult expireHolds(ExpireHoldsCommand cmd) {
        int limit = cmd.limit() > 0 ? cmd.limit() : DEFAULT_EXPIRE_LIMIT;
        String source = cmd.sourceSystem() != null ? cmd.sourceSystem() : "HOLD_EXPIRY";
        List<Long> due = holdRepository.findExpiredIds(cmd.propertyId(), clock.instant(), PageRequest.of(0, limit));
        int expired = 0;
        List<ExpireHoldsResult.Failure> failed = new ArrayList<>();
        for (Long holdId : due) {
            try {
                ReleaseResult r = perHoldTransaction.execute(status -> releaseHold(new ReleaseHoldCommand(
                    new RequestContext(cmd.propertyId(), expireRequestId(cmd.propertyId(), holdId),
                        cmd.actorUserId(), source), holdId, ReleaseReason.EXPIRED)));
                if (r != null && r.released()) {
                    expired++;
                }
            } catch (RuntimeException e) {
                log.warn("Could not expire hold {}: {}", holdId, e.getMessage());
                failed.add(new ExpireHoldsResult.Failure(holdId, e.getMessage()));
            }
        }
        return new ExpireHoldsResult(expired, failed);
    }

    /** A stable id for "expire hold N", so running the sweep twice never writes twice. */
    static String expireRequestId(Long propertyId, Long holdId) {
        return UUID.nameUUIDFromBytes(("expire-hold:" + propertyId + ":" + holdId).getBytes(StandardCharsets.UTF_8))
            .toString();
    }
}
