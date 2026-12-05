ALTER TABLE reservations
    ADD COLUMN cancelled boolean NOT NULL DEFAULT false,
    DROP CONSTRAINT reservations_spot_period_exclusion,
    ADD CONSTRAINT reservations_spot_period_exclusion
        EXCLUDE USING gist (spot_id WITH =, period WITH &&) WHERE (NOT cancelled);
