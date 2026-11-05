package com.booking.engine.controller;

import com.booking.engine.dto.BookingDTO;
import com.booking.engine.entity.Booking;
import com.booking.engine.service.BookingService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/bookings")
@RequiredArgsConstructor
public class BookingController {

    private final BookingService bookingService;

    @PostMapping
    public ResponseEntity<BookingDTO> createBooking(@RequestBody BookingDTO bookingDTO) {
        return ResponseEntity.status(HttpStatus.CREATED).body(bookingService.createBooking(bookingDTO));
    }

    @GetMapping("/{id}")
    public ResponseEntity<BookingDTO> getBookingById(
        @PathVariable Long id) {
        return ResponseEntity.ok(bookingService.getBookingById(id));
    }

    @GetMapping("/number/{bookingNumber}")
    public ResponseEntity<BookingDTO> getBookingByBookingNumber(
        @PathVariable String bookingNumber) {
        return ResponseEntity.ok(bookingService.getBookingByBookingNumber(bookingNumber));
    }

    @GetMapping("/user/{userId}")
    public ResponseEntity<Page<BookingDTO>> getUserBookings(
        @PathVariable Long userId,
        Pageable pageable) {
        return ResponseEntity.ok(bookingService.getUserBookings(userId, pageable));
    }

    @GetMapping("/status/{status}")
    public ResponseEntity<Page<BookingDTO>> getBookingsByStatus(
        @PathVariable Booking.BookingStatus status,
        Pageable pageable) {
        return ResponseEntity.ok(bookingService.getBookingsByStatus(status, pageable));
    }

    @GetMapping("/date-range")
    public ResponseEntity<Page<BookingDTO>> getBookingsByDateRange(
        @RequestParam String startDate,
        @RequestParam String endDate,
        Pageable pageable) {
        LocalDateTime start = LocalDateTime.parse(startDate);
        LocalDateTime end = LocalDateTime.parse(endDate);
        return ResponseEntity.ok(bookingService.getBookingsByDateRange(start, end, pageable));
    }

    @PutMapping("/{id}")
    public ResponseEntity<BookingDTO> updateBooking(
        @PathVariable Long id,
        @RequestBody BookingDTO bookingDTO) {
        return ResponseEntity.ok(bookingService.updateBooking(id, bookingDTO));
    }

    @PatchMapping("/{id}/status")
    public ResponseEntity<BookingDTO> updateBookingStatus(
        @PathVariable Long id,
        @RequestParam Booking.BookingStatus status) {
        return ResponseEntity.ok(bookingService.updateBookingStatus(id, status));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<BookingDTO> cancelBooking(
        @PathVariable Long id) {
        bookingService.cancelBooking(id);
        return ResponseEntity.ok(bookingService.getBookingById(id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteBooking(
        @PathVariable Long id) {
        bookingService.deleteBooking(id);
        return ResponseEntity.noContent().build();
    }
}
