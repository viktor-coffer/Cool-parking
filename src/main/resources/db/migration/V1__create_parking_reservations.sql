CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE parking_spots (
    id text PRIMARY KEY,
    max_length_mm integer NOT NULL CHECK (max_length_mm > 0),
    max_width_mm integer NOT NULL CHECK (max_width_mm > 0),
    charging_connector text
);

CREATE TABLE reservations (
    id uuid PRIMARY KEY,
    spot_id text NOT NULL REFERENCES parking_spots (id),
    period tstzrange NOT NULL CHECK (
        NOT isempty(period)
        AND lower_inc(period)
        AND NOT upper_inc(period)
        AND NOT upper_inf(period)
        AND isfinite(lower(period))
        AND isfinite(upper(period))
    ),
    vehicle_length_mm integer NOT NULL CHECK (vehicle_length_mm > 0),
    vehicle_width_mm integer NOT NULL CHECK (vehicle_width_mm > 0),
    charging_connector text,
    CONSTRAINT reservations_spot_period_exclusion
        EXCLUDE USING gist (spot_id WITH =, period WITH &&)
);
