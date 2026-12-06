-- Create database if not exists
CREATE DATABASE IF NOT EXISTS booking_engine_dev;
USE booking_engine_dev;

-- Create users table
CREATE TABLE IF NOT EXISTS users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    email VARCHAR(255) UNIQUE NOT NULL,
    password VARCHAR(255) NOT NULL,
    first_name VARCHAR(100) NOT NULL,
    last_name VARCHAR(100) NOT NULL,
    phone VARCHAR(20),
    role ENUM('ADMIN', 'CUSTOMER', 'VENDOR', 'SUPPORT') DEFAULT 'CUSTOMER',
    active BOOLEAN DEFAULT TRUE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_email (email),
    INDEX idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Create bookings table
CREATE TABLE IF NOT EXISTS bookings (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    booking_number VARCHAR(50) UNIQUE NOT NULL,
    user_id BIGINT NOT NULL,
    service_type VARCHAR(100) NOT NULL,
    booking_date TIMESTAMP NOT NULL,
    start_date_time TIMESTAMP NOT NULL,
    end_date_time TIMESTAMP NOT NULL,
    status ENUM('PENDING', 'CONFIRMED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED', 'RESCHEDULED') DEFAULT 'PENDING',
    total_amount DECIMAL(10, 2) NOT NULL,
    paid_amount DECIMAL(10, 2) DEFAULT 0,
    payment_status ENUM('PENDING', 'PARTIAL', 'COMPLETED', 'REFUNDED', 'FAILED'),
    notes TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    INDEX idx_booking_number (booking_number),
    INDEX idx_user_id (user_id),
    INDEX idx_status (status),
    INDEX idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Create payment transactions table
CREATE TABLE IF NOT EXISTS payment_transactions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    transaction_id VARCHAR(100) UNIQUE NOT NULL,
    amount DECIMAL(10, 2) NOT NULL,
    payment_method VARCHAR(50),
    status ENUM('PENDING', 'SUCCESS', 'FAILED', 'REFUNDED') DEFAULT 'PENDING',
    gateway_response LONGTEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    INDEX idx_booking_id (booking_id),
    INDEX idx_transaction_id (transaction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Create audit logs table
CREATE TABLE IF NOT EXISTS audit_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT,
    entity_type VARCHAR(100),
    entity_id BIGINT,
    action VARCHAR(50),
    old_value LONGTEXT,
    new_value LONGTEXT,
    ip_address VARCHAR(50),
    user_agent VARCHAR(500),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_user_id (user_id),
    INDEX idx_entity (entity_type, entity_id),
    INDEX idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Create inventory ledger table (append-only)
CREATE TABLE IF NOT EXISTS inventory_ledger (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    inventory_key VARCHAR(100) NOT NULL,
    sequence_number BIGINT NOT NULL,
    entry_type VARCHAR(20) NOT NULL,
    quantity_delta BIGINT NOT NULL,
    balance_after BIGINT NOT NULL,
    reference_type VARCHAR(50),
    reference_id VARCHAR(100),
    reverses_entry_id BIGINT,
    reason VARCHAR(500),
    idempotency_key VARCHAR(100) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    previous_hash CHAR(64) NOT NULL,
    entry_hash CHAR(64) NOT NULL,
    CONSTRAINT uk_ledger_key_sequence UNIQUE (inventory_key, sequence_number),
    CONSTRAINT uk_ledger_idempotency_key UNIQUE (idempotency_key),
    CONSTRAINT uk_ledger_reverses_entry UNIQUE (reverses_entry_id),
    CONSTRAINT fk_ledger_reverses_entry FOREIGN KEY (reverses_entry_id) REFERENCES inventory_ledger(id),
    CONSTRAINT chk_ledger_balance_non_negative CHECK (balance_after >= 0),
    INDEX idx_ledger_reference (inventory_key, reference_type, reference_id),
    INDEX idx_ledger_occurred_at (inventory_key, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- The ledger is immutable: reject UPDATE and DELETE even from direct SQL.
CREATE TRIGGER trg_inventory_ledger_no_update BEFORE UPDATE ON inventory_ledger
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'inventory_ledger is append-only; post a reversal instead';

CREATE TRIGGER trg_inventory_ledger_no_delete BEFORE DELETE ON inventory_ledger
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'inventory_ledger is append-only; post a reversal instead';

-- Room-night inventory: per property, room type and night counters, an append-only ledger behind them,
-- holds and a log of capacity changes. Booked counters are a cache of the ledger.
CREATE TABLE room_inventory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    room_type_id BIGINT NOT NULL,
    stay_date DATE NOT NULL,
    physical_rooms INT NOT NULL,
    ooo_rooms INT NOT NULL DEFAULT 0,
    oos_rooms INT NOT NULL DEFAULT 0,
    reserved_rooms INT NOT NULL DEFAULT 0,
    held_rooms INT NOT NULL DEFAULT 0,
    group_blocked_rooms INT NOT NULL DEFAULT 0,
    day_use_rooms INT NOT NULL DEFAULT 0,
    overbooking_limit INT NOT NULL DEFAULT 0,
    stop_sell BOOLEAN NOT NULL DEFAULT FALSE,
    closed_to_arrival BOOLEAN NOT NULL DEFAULT FALSE,
    closed_to_departure BOOLEAN NOT NULL DEFAULT FALSE,
    min_length_of_stay INT,
    max_length_of_stay INT,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_room_inventory_night UNIQUE (property_id, room_type_id, stay_date),
    CONSTRAINT chk_inv_physical_nonneg CHECK (physical_rooms >= 0),
    CONSTRAINT chk_inv_ooo_nonneg CHECK (ooo_rooms >= 0),
    CONSTRAINT chk_inv_oos_nonneg CHECK (oos_rooms >= 0),
    CONSTRAINT chk_inv_reserved_nonneg CHECK (reserved_rooms >= 0),
    CONSTRAINT chk_inv_held_nonneg CHECK (held_rooms >= 0),
    CONSTRAINT chk_inv_group_nonneg CHECK (group_blocked_rooms >= 0),
    CONSTRAINT chk_inv_dayuse_nonneg CHECK (day_use_rooms >= 0),
    CONSTRAINT chk_inv_overbook_nonneg CHECK (overbooking_limit >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE room_night_ledger (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    room_type_id BIGINT NOT NULL,
    stay_date DATE NOT NULL,
    kind VARCHAR(20) NOT NULL,
    source_id BIGINT NOT NULL,
    quantity_delta INT NOT NULL,
    reason VARCHAR(30) NOT NULL,
    forced BOOLEAN NOT NULL DEFAULT FALSE,
    request_id VARCHAR(64) NOT NULL,
    actor_user_id BIGINT,
    source_system VARCHAR(20) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_room_night_ledger_request UNIQUE (request_id, kind, source_id, room_type_id, stay_date),
    CONSTRAINT chk_room_night_ledger_delta CHECK (quantity_delta <> 0),
    INDEX ix_room_night_ledger_night (property_id, room_type_id, stay_date),
    INDEX ix_room_night_ledger_source (kind, source_id),
    INDEX ix_room_night_ledger_request (property_id, request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TRIGGER trg_room_night_ledger_no_update BEFORE UPDATE ON room_night_ledger
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'room_night_ledger is append-only';

CREATE TRIGGER trg_room_night_ledger_no_delete BEFORE DELETE ON room_night_ledger
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'room_night_ledger is append-only';

CREATE TABLE inventory_hold (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    room_type_id BIGINT NOT NULL,
    arrival_date DATE NOT NULL,
    departure_date DATE NOT NULL,
    rooms_held INT NOT NULL,
    session_token VARCHAR(100),
    temporary_reservation_id VARCHAR(100),
    request_id VARCHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    released BOOLEAN NOT NULL DEFAULT FALSE,
    released_at DATETIME(6),
    converted_to_reservation_id BIGINT,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_inventory_hold_request UNIQUE (property_id, request_id),
    INDEX ix_inventory_hold_expiry (property_id, released, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE inventory_capacity_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    room_type_id BIGINT NOT NULL,
    stay_date DATE NOT NULL,
    before_state VARCHAR(2000) NOT NULL,
    after_state VARCHAR(2000) NOT NULL,
    actor_user_id BIGINT,
    source_system VARCHAR(20) NOT NULL,
    request_id VARCHAR(64),
    created_at DATETIME(6) NOT NULL,
    INDEX ix_capacity_log_night (property_id, room_type_id, stay_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Insert sample data
INSERT INTO users (email, password, first_name, last_name, phone, role, active)
VALUES
    ('admin@example.com', '$2a$10$N9qo8uLOickgx2ZMRZoM2OPST9/PgBkqquzi.Ss7KIUgO2t0jWMUW', 'Admin', 'User', '+1234567890', 'ADMIN', TRUE),
    ('customer@example.com', '$2a$10$N9qo8uLOickgx2ZMRZoM2OPST9/PgBkqquzi.Ss7KIUgO2t0jWMUW', 'John', 'Doe', '+1234567891', 'CUSTOMER', TRUE),
    ('vendor@example.com', '$2a$10$N9qo8uLOickgx2ZMRZoM2OPST9/PgBkqquzi.Ss7KIUgO2t0jWMUW', 'Jane', 'Smith', '+1234567892', 'VENDOR', TRUE);

-- Create index for better performance
CREATE INDEX idx_user_role ON users(role);
CREATE INDEX idx_booking_status_user ON bookings(status, user_id);
CREATE INDEX idx_booking_date_range ON bookings(start_date_time, end_date_time);
