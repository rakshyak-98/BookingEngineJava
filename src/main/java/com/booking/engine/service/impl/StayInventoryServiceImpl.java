package com.booking.engine.service.impl;

import com.booking.engine.dto.CounterDriftDTO;
import com.booking.engine.dto.PostEntriesCommand;
import com.booking.engine.dto.PostEntriesResult;
import com.booking.engine.dto.ReconcileResult;
import com.booking.engine.dto.RequestContext;
import com.booking.engine.dto.RoomLedgerEntryInput;
import com.booking.engine.dto.StayResult;
import com.booking.engine.entity.LedgerKind;
import com.booking.engine.entity.RoomInventory;
import com.booking.engine.entity.RoomNightLedgerEntry;
import com.booking.engine.event.InventoryChangedEvent;
import com.booking.engine.exception.RoomInventoryException;
import com.booking.engine.repository.sql.RoomInventoryRepository;
import com.booking.engine.repository.sql.RoomNightLedgerRepository;
import com.booking.engine.repository.sql.RoomNightLedgerRepository.HeldRow;
import com.booking.engine.repository.sql.RoomNightLedgerRepository.KindSum;
import com.booking.engine.service.RoomNightLedgerService;
import com.booking.engine.service.StayInventoryService;
import com.booking.engine.util.StayNights;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Concurrency: instead of a per-reservation lock, safety comes from the ledger call itself. It locks the nights and
 * refuses a give-back larger than what the source still holds (NOTHING_TO_RELEASE), so two racing cancels of one
 * reservation end with the second one refused, never with rooms released twice.
 */
@Service
@RequiredArgsConstructor
public class StayInventoryServiceImpl implements StayInventoryService {

    private final RoomNightLedgerService ledgerService;
    private final RoomNightLedgerRepository ledgerRepository;
    private final RoomInventoryRepository inventoryRepository;
    private final BusinessDateResolver businessDate;
    private final ApplicationEventPublisher events;
    private final EntityManager entityManager;

    private record Held(Long roomTypeId, LocalDate stayDate, int rooms) {
    }

    private record KindHeld(LedgerKind kind, Held held) {
    }

    // ------------------------------------------------------------------ cancel

    @Override
    @Transactional
    public StayResult cancelReservation(CancelReservationCommand cmd) {
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        String reason = (cmd.reason() == null ? CancelReason.CANCELLED : cmd.reason()).name();
        Long propertyId = cmd.context().propertyId();

        // Everything the reservation holds, in every room type: the arrival date is its first held night.
        List<KindHeld> all = new ArrayList<>();
        for (LedgerKind kind : List.of(LedgerKind.RESERVATION, LedgerKind.DAY_USE)) {
            for (Held h : heldBy(propertyId, kind, cmd.reservationId(), null, null)) {
                all.add(new KindHeld(kind, h));
            }
        }
        if (all.isEmpty()) {
            return StayResult.EMPTY;
        }
        LocalDate arrival = all.stream().map(x -> x.held().stayDate()).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate today = businessDate.currentFor(propertyId);
        if (arrival.isBefore(today)) {
            throw RoomInventoryException.unprocessable("ARRIVAL_DATE_PASSED", "Reservation arrived on " + arrival
                + ", before the business date " + today
                + ": it cannot be cancelled. Shorten the stay or check out instead.",
                Map.of("arrivalDate", arrival, "businessDate", today));
        }
        List<RoomLedgerEntryInput> entries = all.stream()
            .filter(x -> cmd.roomTypeId() == null || x.held().roomTypeId().equals(cmd.roomTypeId()))
            .map(x -> new RoomLedgerEntryInput(x.kind(), cmd.reservationId(), x.held().roomTypeId(),
                x.held().stayDate(), -x.held().rooms(), reason))
            .toList();
        return send(cmd.context(), entries, false, false);
    }

    // ------------------------------------------------------------------ change dates

    @Override
    @Transactional
    public StayResult changeStay(ChangeStayCommand cmd) {
        List<LocalDate> wanted = StayNights.of(cmd.arrivalDate(), cmd.departureDate());
        if (wanted.isEmpty()) {
            throw RoomInventoryException.unprocessable("VALIDATION_ERROR",
                "changeStay is for overnight stays; for day use cancel and book again", null);
        }
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        List<Held> current = heldBy(cmd.context().propertyId(), LedgerKind.RESERVATION, cmd.reservationId(),
            cmd.roomTypeId(), null);
        if (current.isEmpty()) {
            throw RoomInventoryException.notFound("NOT_FOUND",
                "This reservation holds no rooms in this room type; book it first", null);
        }
        Map<LocalDate, Integer> have = new TreeMap<>();
        current.forEach(h -> have.put(h.stayDate(), h.rooms()));
        int rooms = current.stream().mapToInt(Held::rooms).max().orElseThrow();
        if (cmd.rooms() != null && cmd.rooms() != rooms) {
            throw RoomInventoryException.unprocessable("ROOMS_CHANGE_NOT_ALLOWED", "This reservation holds " + rooms
                + " room(s); the number of rooms cannot be changed here (asked for " + cmd.rooms() + ")",
                Map.of("currentRooms", rooms, "requestedRooms", cmd.rooms()));
        }
        Set<LocalDate> wantedSet = new HashSet<>(wanted);

        List<RoomLedgerEntryInput> drops = new ArrayList<>();
        List<RoomLedgerEntryInput> adds = new ArrayList<>();
        have.forEach((date, n) -> {
            if (!wantedSet.contains(date)) {
                drops.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), cmd.roomTypeId(), date, -n, ""));
            }
        });
        for (LocalDate date : wanted) {
            if (!have.containsKey(date)) {
                adds.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), cmd.roomTypeId(), date, rooms, ""));
            }
        }
        String reason = cmd.reason() != null ? cmd.reason()
            : !drops.isEmpty() && !adds.isEmpty() ? "DATES_CHANGED" : !drops.isEmpty() ? "SHORTENED" : "EXTENDED";
        List<RoomLedgerEntryInput> entries = new ArrayList<>(drops);
        entries.addAll(adds);
        entries = entries.stream()
            .map(e -> entry(e.kind(), e.sourceId(), e.roomTypeId(), e.stayDate(), e.change(), reason))
            .sorted(Comparator.comparing(RoomLedgerEntryInput::stayDate))
            .toList();
        return send(cmd.context(), entries, cmd.allowOverbook(), cmd.allowPast());
    }

    // ------------------------------------------------------------------ set nights (channel bookings)

    @Override
    @Transactional
    public StayResult setReservationNights(SetReservationNightsCommand cmd) {
        if (cmd.rooms() < 0) {
            throw RoomInventoryException.validation("rooms must be a whole number of 0 or more");
        }
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        Long propertyId = cmd.context().propertyId();
        LocalDate today = businessDate.currentFor(propertyId);

        Map<String, Integer> want = new HashMap<>();
        Map<String, Held> keys = new HashMap<>();
        if (cmd.rooms() > 0) {
            for (LocalDate d : StayNights.of(cmd.arrivalDate(), cmd.departureDate())) {
                if (!d.isBefore(today)) {
                    want.put(cmd.roomTypeId() + "|" + d, cmd.rooms());
                    keys.put(cmd.roomTypeId() + "|" + d, new Held(cmd.roomTypeId(), d, cmd.rooms()));
                }
            }
        }
        Map<String, Integer> have = new HashMap<>();
        for (Held h : heldBy(propertyId, LedgerKind.RESERVATION, cmd.reservationId(), null, today)) {
            have.put(h.roomTypeId() + "|" + h.stayDate(), h.rooms());
            keys.put(h.roomTypeId() + "|" + h.stayDate(), h);
        }
        Set<String> all = new LinkedHashSet<>(want.keySet());
        all.addAll(have.keySet());
        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        for (String key : all) {
            int change = want.getOrDefault(key, 0) - have.getOrDefault(key, 0);
            if (change != 0) {
                Held h = keys.get(key);
                entries.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), h.roomTypeId(), h.stayDate(),
                    change, cmd.reason()));
            }
        }
        entries.sort(Comparator.comparing(RoomLedgerEntryInput::roomTypeId)
            .thenComparing(RoomLedgerEntryInput::stayDate));
        return send(cmd.context(), entries, cmd.allowOverbook(), false);
    }

    // ------------------------------------------------------------------ move room type

    @Override
    @Transactional
    public StayResult moveRoomType(MoveRoomTypeCommand cmd) {
        if (cmd.fromRoomTypeId().equals(cmd.toRoomTypeId())) {
            throw RoomInventoryException.unprocessable("VALIDATION_ERROR",
                "The new room type is the same as the old one", null);
        }
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        Long propertyId = cmd.context().propertyId();
        LocalDate today = businessDate.currentFor(propertyId);
        LocalDate from = cmd.effectiveDate() != null && cmd.effectiveDate().isAfter(today) ? cmd.effectiveDate() : today;
        List<Held> held = heldBy(propertyId, LedgerKind.RESERVATION, cmd.reservationId(), cmd.fromRoomTypeId(), from);
        if (held.isEmpty()) {
            throw RoomInventoryException.notFound("NOT_FOUND",
                "This reservation holds no rooms in the old room type from that date", null);
        }
        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        for (Held h : held) {
            entries.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), cmd.fromRoomTypeId(), h.stayDate(),
                -h.rooms(), "MOVED_OUT"));
            entries.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), cmd.toRoomTypeId(), h.stayDate(),
                h.rooms(), "MOVED_IN"));
        }
        return send(cmd.context(), entries, cmd.allowOverbook(), false);
    }

    // ------------------------------------------------------------------ group blocks

    @Override
    @Transactional
    public StayResult setGroupBlock(SetGroupBlockCommand cmd) {
        if (cmd.rooms() < 0) {
            throw RoomInventoryException.validation("rooms must be zero or a positive whole number");
        }
        List<LocalDate> wanted = StayNights.of(cmd.arrivalDate(), cmd.departureDate());
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        Map<LocalDate, Integer> have = new TreeMap<>();
        heldBy(cmd.context().propertyId(), LedgerKind.GROUP_BLOCK, cmd.groupId(), cmd.roomTypeId(), null)
            .forEach(h -> have.put(h.stayDate(), h.rooms()));
        Set<LocalDate> wantedSet = new HashSet<>(wanted);

        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        have.forEach((date, n) -> {
            if (!wantedSet.contains(date) || cmd.rooms() == 0) {
                entries.add(entry(LedgerKind.GROUP_BLOCK, cmd.groupId(), cmd.roomTypeId(), date, -n, "BLOCK_RELEASED"));
            }
        });
        if (cmd.rooms() > 0) {
            for (LocalDate date : wanted) {
                int n = have.getOrDefault(date, 0);
                if (n != cmd.rooms()) {
                    entries.add(entry(LedgerKind.GROUP_BLOCK, cmd.groupId(), cmd.roomTypeId(), date,
                        cmd.rooms() - n, n == 0 ? "BLOCKED" : "BLOCK_CHANGED"));
                }
            }
        }
        entries.sort(Comparator.comparing(RoomLedgerEntryInput::stayDate));
        return send(cmd.context(), entries, cmd.allowOverbook(), false);
    }

    @Override
    @Transactional
    public StayResult releaseGroupBlock(ReleaseGroupBlockCommand cmd) {
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        Long propertyId = cmd.context().propertyId();
        LocalDate today = businessDate.currentFor(propertyId);
        List<RoomLedgerEntryInput> entries = heldBy(propertyId, LedgerKind.GROUP_BLOCK, cmd.groupId(),
            cmd.roomTypeId(), today).stream()
            .map(h -> entry(LedgerKind.GROUP_BLOCK, cmd.groupId(), h.roomTypeId(), h.stayDate(), -h.rooms(),
                "BLOCK_RELEASED"))
            .toList();
        return send(cmd.context(), entries, false, false);
    }

    @Override
    @Transactional
    public StayResult pickupGroupBlock(PickupGroupBlockCommand cmd) {
        int rooms = cmd.rooms() == null ? 1 : cmd.rooms();
        if (rooms < 1) {
            throw RoomInventoryException.validation("rooms must be a positive whole number");
        }
        List<LocalDate> nights = StayNights.of(cmd.arrivalDate(), cmd.departureDate());
        if (nights.isEmpty()) {
            throw RoomInventoryException.unprocessable("VALIDATION_ERROR", "Group pickup is for overnight stays", null);
        }
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        Map<LocalDate, Integer> block = new HashMap<>();
        heldBy(cmd.context().propertyId(), LedgerKind.GROUP_BLOCK, cmd.groupId(), cmd.roomTypeId(), null)
            .forEach(h -> block.put(h.stayDate(), h.rooms()));
        List<LocalDate> shortNights = nights.stream().filter(n -> block.getOrDefault(n, 0) < rooms).toList();
        if (!shortNights.isEmpty()) {
            throw new RoomInventoryException(HttpStatus.CONFLICT, "GROUP_BLOCK_EXHAUSTED",
                "The group block has fewer than " + rooms + " room(s) left on "
                    + String.join(", ", shortNights.stream().limit(3).map(LocalDate::toString).toList())
                    + (shortNights.size() > 3 ? "…" : ""),
                Map.of("nights", shortNights.subList(0, Math.min(20, shortNights.size()))));
        }
        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        for (LocalDate date : nights) {
            entries.add(entry(LedgerKind.GROUP_BLOCK, cmd.groupId(), cmd.roomTypeId(), date, -rooms, "PICKED_UP"));
            entries.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), cmd.roomTypeId(), date, rooms,
                "BOOKED_FROM_BLOCK"));
        }
        return send(cmd.context(), entries, false, false);
    }

    @Override
    @Transactional
    public StayResult returnToGroupBlock(ReturnToGroupBlockCommand cmd) {
        StayResult replay = replayIfDone(cmd.context());
        if (replay != null) {
            return replay;
        }
        Long propertyId = cmd.context().propertyId();
        LocalDate today = businessDate.currentFor(propertyId);
        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        for (Held h : heldBy(propertyId, LedgerKind.RESERVATION, cmd.reservationId(), cmd.roomTypeId(), today)) {
            entries.add(entry(LedgerKind.RESERVATION, cmd.reservationId(), h.roomTypeId(), h.stayDate(), -h.rooms(),
                "RETURNED_TO_BLOCK"));
            entries.add(entry(LedgerKind.GROUP_BLOCK, cmd.groupId(), h.roomTypeId(), h.stayDate(), h.rooms(),
                "RETURNED_TO_BLOCK"));
        }
        return send(cmd.context(), entries, false, false);
    }

    // ------------------------------------------------------------------ reconcile

    @Override
    @Transactional
    public ReconcileResult reconcile(ReconcileCommand cmd) {
        LocalDate from = cmd.fromDate() != null ? cmd.fromDate() : businessDate.currentFor(cmd.propertyId());
        LocalDate to = cmd.toDate() != null ? cmd.toDate() : from.plusDays(365);
        List<CounterDriftDTO> found = drift(cmd.propertyId(), from, to);
        if (!cmd.repair() || found.stream().noneMatch(CounterDriftDTO::hasRow)) {
            return new ReconcileResult(from, to, found, 0);
        }

        // Lock the nights that differ (fixed order), then look again with a fresh view and fix what is still wrong.
        for (CounterDriftDTO d : found) {
            if (d.hasRow()) {
                inventoryRepository.lockNight(cmd.propertyId(), d.roomTypeId(), d.stayDate())
                    .ifPresent(r -> entityManager.refresh(r, LockModeType.PESSIMISTIC_WRITE));
            }
        }
        int repaired = 0;
        for (CounterDriftDTO d : drift(cmd.propertyId(), from, to)) {
            if (!d.hasRow()) {
                continue;
            }
            RoomInventory row = inventoryRepository.lockNight(cmd.propertyId(), d.roomTypeId(), d.stayDate())
                .orElseThrow();
            row.setReservedRooms(d.ledger().reserved());
            row.setHeldRooms(d.ledger().held());
            row.setGroupBlockedRooms(d.ledger().group());
            row.setDayUseRooms(d.ledger().dayUse());
            inventoryRepository.save(row);
            repaired++;
            events.publishEvent(new InventoryChangedEvent(cmd.propertyId(), d.roomTypeId(), List.of(d.stayDate()),
                "INVENTORY_REPAIR"));
        }
        return new ReconcileResult(from, to, found, repaired);
    }

    private List<CounterDriftDTO> drift(Long propertyId, LocalDate from, LocalDate to) {
        record Night(Long roomTypeId, LocalDate stayDate) {
        }
        Map<Night, int[]> ledger = new TreeMap<>(Comparator.comparing(Night::roomTypeId).thenComparing(Night::stayDate));
        for (KindSum s : ledgerRepository.sumsByKind(propertyId, from, to)) {
            int[] c = ledger.computeIfAbsent(new Night(s.roomTypeId(), s.stayDate()), k -> new int[4]);
            c[s.kind().ordinal()] = s.total().intValue();
        }
        Map<Night, RoomInventory> counters = new HashMap<>();
        for (RoomInventory r : inventoryRepository.findByPropertyIdAndStayDateBetween(propertyId, from, to)) {
            counters.put(new Night(r.getRoomTypeId(), r.getStayDate()), r);
            ledger.computeIfAbsent(new Night(r.getRoomTypeId(), r.getStayDate()), k -> new int[4]);
        }
        List<CounterDriftDTO> out = new ArrayList<>();
        ledger.forEach((night, l) -> {
            RoomInventory r = counters.get(night);
            int[] c = r == null ? new int[4] : new int[] {r.getHeldRooms(), r.getReservedRooms(),
                r.getGroupBlockedRooms(), r.getDayUseRooms()};
            // index order follows LedgerKind: HOLD, RESERVATION, GROUP_BLOCK, DAY_USE
            if (!java.util.Arrays.equals(c, l)) {
                out.add(new CounterDriftDTO(night.roomTypeId(), night.stayDate(), r != null,
                    new CounterDriftDTO.Counters(c[1], c[0], c[2], c[3]),
                    new CounterDriftDTO.Counters(l[1], l[0], l[2], l[3])));
            }
        });
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private List<Held> heldBy(Long propertyId, LedgerKind kind, Long sourceId, Long roomTypeId, LocalDate fromDate) {
        List<Held> out = new ArrayList<>();
        for (HeldRow r : ledgerRepository.heldBy(propertyId, kind, sourceId)) {
            if ((roomTypeId == null || roomTypeId.equals(r.roomTypeId()))
                && (fromDate == null || !r.stayDate().isBefore(fromDate))) {
                out.add(new Held(r.roomTypeId(), r.stayDate(), r.rooms().intValue()));
            }
        }
        return out;
    }

    private static RoomLedgerEntryInput entry(LedgerKind kind, Long sourceId, Long roomTypeId, LocalDate date,
                                              int change, String reason) {
        return new RoomLedgerEntryInput(kind, sourceId, roomTypeId, date, change, reason);
    }

    /**
     * If this request id already wrote entries, run them again through postEntries: that returns the stored result
     * (replayed = true) and writes nothing. Returns null when the request is new.
     */
    private StayResult replayIfDone(RequestContext ctx) {
        List<RoomNightLedgerEntry> prior =
            ledgerRepository.findByPropertyIdAndRequestIdOrderByIdAsc(ctx.propertyId(), ctx.requestId());
        if (prior.isEmpty()) {
            return null;
        }
        List<RoomLedgerEntryInput> again = prior.stream().map(e -> new RoomLedgerEntryInput(
            e.getKind(), e.getSourceId(), e.getRoomTypeId(), e.getStayDate(), e.getDelta(), e.getReason())).toList();
        return StayResult.of(ledgerService.postEntries(new PostEntriesCommand(
            ctx.propertyId(), ctx.requestId(), ctx.actorUserId(), ctx.sourceSystem(), again)));
    }

    private StayResult send(RequestContext ctx, List<RoomLedgerEntryInput> entries, boolean allowOverbook,
                            boolean allowPast) {
        if (entries.isEmpty()) {
            return StayResult.EMPTY;
        }
        PostEntriesResult res = ledgerService.postEntries(new PostEntriesCommand(
            ctx.propertyId(), ctx.requestId(), ctx.actorUserId(), ctx.sourceSystem(), allowOverbook, allowPast,
            entries));
        return StayResult.of(res);
    }
}
