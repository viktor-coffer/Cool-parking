ALTER TABLE tariff_versions
    ADD COLUMN hourly_rate numeric(12, 2),
    ADD COLUMN evening_rate numeric(12, 2);

UPDATE tariff_versions SET hourly_rate = 120.00;

ALTER TABLE tariff_versions
    ALTER COLUMN hourly_rate SET NOT NULL,
    ADD CHECK (hourly_rate >= 0 AND hourly_rate < 'Infinity'::numeric),
    ADD CHECK (evening_rate >= 0 AND evening_rate < 'Infinity'::numeric);

CREATE FUNCTION reject_tariff_version_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Publish a new tariff version to change a rate' USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER tariff_versions_immutable BEFORE UPDATE ON tariff_versions
    FOR EACH ROW EXECUTE FUNCTION reject_tariff_version_update();

CREATE TABLE invoices (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL UNIQUE REFERENCES parking_sessions (id),
    amount numeric(22, 2) NOT NULL CHECK (amount >= 0 AND amount < 'Infinity'::numeric),
    status text NOT NULL CHECK (status IN ('UNPAID', 'PAID'))
);

CREATE TABLE payments (
    payment_key uuid PRIMARY KEY,
    invoice_id uuid NOT NULL UNIQUE REFERENCES invoices (id),
    status text NOT NULL CHECK (status IN ('PENDING', 'CONFIRMED', 'DECLINED'))
);

CREATE TABLE payment_outbox (
    payment_key uuid PRIMARY KEY REFERENCES payments (payment_key),
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at timestamptz
);

CREATE INDEX payment_outbox_pending ON payment_outbox (next_attempt_at, payment_key)
    WHERE processed_at IS NULL;

CREATE TABLE simulated_payment_results (
    payment_key uuid PRIMARY KEY,
    amount numeric(22, 2) NOT NULL CHECK (amount >= 0 AND amount < 'Infinity'::numeric),
    result text NOT NULL CHECK (result IN ('CONFIRMED', 'DECLINED'))
);
