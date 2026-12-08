ALTER TABLE reservations
    ADD COLUMN admitted boolean NOT NULL DEFAULT false,
    ADD COLUMN assignment_start timestamptz,
    ADD COLUMN assignment_period tstzrange GENERATED ALWAYS AS (
        tstzrange(coalesce(assignment_start, lower(period)), upper(period), '[)')
    ) STORED,
    ADD CHECK (NOT (admitted AND cancelled)),
    ADD CHECK (assignment_start IS NULL OR (admitted AND period @> assignment_start)),
    DROP CONSTRAINT reservations_spot_period_exclusion,
    ADD CONSTRAINT reservations_spot_period_exclusion
        EXCLUDE USING gist (spot_id WITH =, assignment_period WITH &&) WHERE (NOT cancelled);

CREATE TABLE tariff_versions (
    id text PRIMARY KEY,
    effective_at timestamptz NOT NULL UNIQUE
);

INSERT INTO tariff_versions (id, effective_at)
VALUES ('initial-v1', '0001-01-01 00:00:00+00');

CREATE TABLE parking_sessions (
    id uuid PRIMARY KEY,
    reservation_id uuid NOT NULL UNIQUE REFERENCES reservations (id),
    original_spot_id text NOT NULL REFERENCES parking_spots (id),
    spot_id text NOT NULL REFERENCES parking_spots (id),
    entered_at timestamptz NOT NULL,
    exited_at timestamptz CHECK (exited_at >= entered_at),
    tariff_version_id text NOT NULL REFERENCES tariff_versions (id)
);

CREATE UNIQUE INDEX parking_sessions_open_spot ON parking_sessions (spot_id) WHERE exited_at IS NULL;
