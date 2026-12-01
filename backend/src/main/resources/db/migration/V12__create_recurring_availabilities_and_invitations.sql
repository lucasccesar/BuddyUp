CREATE TABLE buddyup.recruitment_availability (
    id uuid PRIMARY KEY,
    player_id uuid NOT NULL REFERENCES buddyup.account (id),
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('ACTIVE', 'CLOSED', 'EXPIRED')),
    close_reason text CHECK (close_reason IN ('PLAYER_CANCELLED', 'INVITATION_ACCEPTED', 'GAME_REMOVED', 'ACCOUNT_DELETED')),
    revision bigint NOT NULL CHECK (revision > 0),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    closed_at timestamptz,
    CONSTRAINT uq_recruitment_availability_player UNIQUE (id, player_id),
    CONSTRAINT fk_recruitment_availability_game FOREIGN KEY (source_catalog, game_id)
        REFERENCES buddyup.catalog_games (source_catalog, id),
    CONSTRAINT ck_recruitment_availability_closed CHECK (
        (status = 'CLOSED') = (close_reason IS NOT NULL) AND (status = 'CLOSED') = (closed_at IS NOT NULL))
);

CREATE UNIQUE INDEX uq_recruitment_availability_active_game
    ON buddyup.recruitment_availability (player_id, source_catalog, game_id) WHERE status = 'ACTIVE';
CREATE INDEX ix_recruitment_availability_player_recent
    ON buddyup.recruitment_availability (player_id, (coalesce(closed_at, expires_at)) DESC, id DESC);
CREATE INDEX ix_recruitment_availability_player_game
    ON buddyup.recruitment_availability (player_id, source_catalog, game_id, id);

CREATE TABLE buddyup.recruitment_invitation (
    id uuid PRIMARY KEY,
    availability_id uuid NOT NULL,
    inviter_id uuid NOT NULL REFERENCES buddyup.account (id),
    recipient_id uuid NOT NULL,
    publication_id uuid NOT NULL,
    position_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED', 'CLOSED', 'EXPIRED')),
    close_reason text CHECK (close_reason IN ('RECIPIENT_DECLINED', 'ACTOR_CANCELLED', 'PARTICIPANT_LEFT',
        'AUTHOR_REMOVED', 'SLOT_FILLED', 'REQUIREMENTS_CHANGED', 'PUBLICATION_CLOSED', 'AVAILABILITY_CANCELLED',
        'GAME_REMOVED', 'MODE_DISABLED', 'OTHER_INVITATION_ACCEPTED')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    accepted_at timestamptz,
    closed_at timestamptz,
    CONSTRAINT fk_recruitment_invitation_availability FOREIGN KEY (availability_id, recipient_id)
        REFERENCES buddyup.recruitment_availability (id, player_id),
    CONSTRAINT fk_recruitment_invitation_position FOREIGN KEY (publication_id, position_id)
        REFERENCES buddyup.recruitment_publication_position (publication_id, id),
    CONSTRAINT ck_recruitment_invitation_distinct_players CHECK (inviter_id <> recipient_id),
    CONSTRAINT ck_recruitment_invitation_deadline CHECK (expires_at > created_at AND expires_at <= created_at + interval '72 hours'),
    CONSTRAINT ck_recruitment_invitation_accepted CHECK (status <> 'ACCEPTED' OR accepted_at IS NOT NULL),
    CONSTRAINT ck_recruitment_invitation_closed CHECK (status <> 'CLOSED' OR (close_reason IS NOT NULL AND closed_at IS NOT NULL))
);

CREATE INDEX ix_recruitment_invitation_pending_availability ON buddyup.recruitment_invitation (availability_id, expires_at)
    WHERE status = 'PENDING';
CREATE INDEX ix_recruitment_invitation_pending_publication ON buddyup.recruitment_invitation (publication_id, expires_at)
    WHERE status = 'PENDING';
