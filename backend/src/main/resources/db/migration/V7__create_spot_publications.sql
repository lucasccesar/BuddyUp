CREATE TABLE buddyup.spot_publication (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES buddyup.account (id),
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    mode_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('OPEN', 'FULL', 'CLOSED', 'EXPIRED')),
    close_reason text,
    revision bigint NOT NULL CHECK (revision > 0),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    CONSTRAINT fk_spot_publication_mode FOREIGN KEY (source_catalog, game_id, mode_id)
        REFERENCES buddyup.catalog_game_modes (source_catalog, game_id, id),
    CONSTRAINT ck_spot_publication_close_reason CHECK ((status = 'CLOSED') = (close_reason IS NOT NULL)),
    CONSTRAINT ck_spot_publication_close_reason_value CHECK (close_reason IN (
        'AUTHOR_CLOSED', 'GAME_REMOVED', 'MODE_DISABLED', 'ACCOUNT_DELETED'))
);

CREATE UNIQUE INDEX uq_spot_publication_open_owner_game
    ON buddyup.spot_publication (owner_id, source_catalog, game_id) WHERE status = 'OPEN';

CREATE TABLE buddyup.spot_publication_position (
    id uuid PRIMARY KEY,
    publication_id uuid NOT NULL REFERENCES buddyup.spot_publication (id),
    role_id uuid,
    quantity integer NOT NULL CHECK (quantity > 0),
    occupied integer NOT NULL DEFAULT 0 CHECK (occupied BETWEEN 0 AND quantity),
    requirements jsonb NOT NULL CHECK (jsonb_typeof(requirements) = 'object'),
    display_order integer CHECK (display_order >= 0),
    CONSTRAINT uq_spot_position_order UNIQUE (publication_id, display_order) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT uq_spot_position_publication_id UNIQUE (publication_id, id),
    CONSTRAINT ck_spot_position_occupied_active CHECK (occupied = 0 OR display_order IS NOT NULL)
);

CREATE TABLE buddyup.spot_application (
    id uuid PRIMARY KEY,
    publication_id uuid NOT NULL REFERENCES buddyup.spot_publication (id),
    applicant_id uuid NOT NULL REFERENCES buddyup.account (id),
    status text NOT NULL CHECK (status IN (
        'PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED', 'CLOSED', 'EXPIRED', 'RECONFIRMATION_REQUIRED')),
    close_reason text,
    created_at timestamptz NOT NULL,
    closed_at timestamptz,
    CONSTRAINT uq_spot_application_publication_id UNIQUE (publication_id, id),
    CONSTRAINT ck_spot_application_closed CHECK (status <> 'CLOSED' OR (closed_at IS NOT NULL AND close_reason IS NOT NULL))
);

CREATE INDEX ix_spot_application_pending ON buddyup.spot_application (publication_id)
    WHERE status IN ('PENDING', 'RECONFIRMATION_REQUIRED');

CREATE TABLE buddyup.spot_application_position (
    publication_id uuid NOT NULL,
    application_id uuid NOT NULL,
    position_id uuid NOT NULL,
    PRIMARY KEY (application_id, position_id),
    CONSTRAINT fk_application_position_application FOREIGN KEY (publication_id, application_id)
        REFERENCES buddyup.spot_application (publication_id, id),
    CONSTRAINT fk_application_position_position FOREIGN KEY (publication_id, position_id)
        REFERENCES buddyup.spot_publication_position (publication_id, id)
);
