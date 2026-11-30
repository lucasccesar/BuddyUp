CREATE TABLE buddyup.recruitment_publication (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES buddyup.account (id),
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    mode_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('OPEN', 'FULL', 'CLOSED', 'EXPIRED')),
    close_reason text CHECK (close_reason IN ('AUTHOR_CLOSED', 'GAME_REMOVED', 'MODE_DISABLED', 'ACCOUNT_DELETED')),
    revision bigint NOT NULL CHECK (revision > 0),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    CONSTRAINT fk_recruitment_publication_mode FOREIGN KEY (source_catalog, game_id, mode_id)
        REFERENCES buddyup.catalog_game_modes (source_catalog, game_id, id),
    CONSTRAINT ck_recruitment_publication_closed CHECK ((status = 'CLOSED') = (close_reason IS NOT NULL))
);

CREATE UNIQUE INDEX uq_recruitment_publication_open_owner_game
    ON buddyup.recruitment_publication (owner_id, source_catalog, game_id) WHERE status = 'OPEN';

CREATE TABLE buddyup.recruitment_publication_position (
    id uuid PRIMARY KEY,
    publication_id uuid NOT NULL REFERENCES buddyup.recruitment_publication (id),
    role_id uuid,
    quantity integer NOT NULL CHECK (quantity > 0),
    occupied integer NOT NULL DEFAULT 0 CHECK (occupied BETWEEN 0 AND quantity),
    requirements jsonb NOT NULL CHECK (jsonb_typeof(requirements) = 'object'),
    display_order integer CHECK (display_order >= 0),
    CONSTRAINT uq_recruitment_position_order UNIQUE (publication_id, display_order) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT uq_recruitment_position_publication_id UNIQUE (publication_id, id),
    CONSTRAINT ck_recruitment_position_occupied_active CHECK (occupied = 0 OR display_order IS NOT NULL)
);

CREATE TABLE buddyup.recruitment_application (
    id uuid PRIMARY KEY,
    publication_id uuid NOT NULL REFERENCES buddyup.recruitment_publication (id),
    applicant_id uuid NOT NULL REFERENCES buddyup.account (id),
    status text NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED', 'CLOSED', 'EXPIRED')),
    close_reason text CHECK (close_reason IN ('RECIPIENT_DECLINED', 'ACTOR_CANCELLED', 'SLOT_FILLED',
        'REQUIREMENTS_CHANGED', 'PUBLICATION_CLOSED', 'ACCOUNT_DELETED', 'GAME_REMOVED', 'MODE_DISABLED',
        'PARTICIPANT_LEFT', 'AUTHOR_REMOVED')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    accepted_at timestamptz,
    accepted_position_id uuid,
    closed_at timestamptz,
    CONSTRAINT uq_recruitment_application_publication_id UNIQUE (publication_id, id),
    CONSTRAINT ck_recruitment_application_closed CHECK (
        status NOT IN ('CLOSED', 'DECLINED', 'CANCELLED') OR (close_reason IS NOT NULL AND closed_at IS NOT NULL)),
    CONSTRAINT ck_recruitment_application_accepted CHECK (
        (accepted_at IS NULL) = (accepted_position_id IS NULL) AND (status <> 'ACCEPTED' OR accepted_at IS NOT NULL))
);

CREATE UNIQUE INDEX uq_recruitment_application_active_player
    ON buddyup.recruitment_application (publication_id, applicant_id) WHERE status IN ('PENDING', 'ACCEPTED');
CREATE INDEX ix_recruitment_application_pending ON buddyup.recruitment_application (publication_id)
    WHERE status = 'PENDING';

CREATE TABLE buddyup.recruitment_application_position (
    publication_id uuid NOT NULL,
    application_id uuid NOT NULL,
    position_id uuid NOT NULL,
    PRIMARY KEY (application_id, position_id),
    CONSTRAINT fk_recruitment_option_application FOREIGN KEY (publication_id, application_id)
        REFERENCES buddyup.recruitment_application (publication_id, id),
    CONSTRAINT fk_recruitment_option_position FOREIGN KEY (publication_id, position_id)
        REFERENCES buddyup.recruitment_publication_position (publication_id, id)
);

ALTER TABLE buddyup.recruitment_application ADD CONSTRAINT fk_recruitment_application_accepted_option
    FOREIGN KEY (id, accepted_position_id) REFERENCES buddyup.recruitment_application_position (application_id, position_id);
