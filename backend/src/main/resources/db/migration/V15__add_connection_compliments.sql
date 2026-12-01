CREATE TABLE buddyup.compliment_category (
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    code text NOT NULL CHECK (code ~ '^[a-z][a-z0-9_-]{0,39}$'),
    is_active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (source_catalog, game_id, code),
    CONSTRAINT fk_compliment_category_game FOREIGN KEY (source_catalog, game_id)
        REFERENCES buddyup.catalog_games (source_catalog, id)
);

CREATE TABLE buddyup.compliment (
    id uuid PRIMARY KEY,
    interaction_id uuid NOT NULL,
    sender_id uuid NOT NULL REFERENCES buddyup.account (id),
    recipient_id uuid NOT NULL REFERENCES buddyup.account (id),
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    CONSTRAINT uq_compliment_interaction_direction UNIQUE (interaction_id, sender_id),
    CONSTRAINT uq_compliment_game UNIQUE (id, source_catalog, game_id),
    CONSTRAINT ck_compliment_distinct_players CHECK (sender_id <> recipient_id),
    CONSTRAINT fk_compliment_game FOREIGN KEY (source_catalog, game_id)
        REFERENCES buddyup.catalog_games (source_catalog, id)
);

CREATE INDEX ix_compliment_recipient_game ON buddyup.compliment (recipient_id, source_catalog, game_id, id);

CREATE TABLE buddyup.compliment_selection (
    compliment_id uuid NOT NULL,
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    category_code text NOT NULL,
    PRIMARY KEY (compliment_id, category_code),
    CONSTRAINT fk_compliment_selection_submission FOREIGN KEY (compliment_id, source_catalog, game_id)
        REFERENCES buddyup.compliment (id, source_catalog, game_id),
    CONSTRAINT fk_compliment_selection_category FOREIGN KEY (source_catalog, game_id, category_code)
        REFERENCES buddyup.compliment_category (source_catalog, game_id, code)
);

WITH accepted_connections AS (
    SELECT id, accepted_at FROM buddyup.spot_application WHERE status = 'ACCEPTED'
    UNION ALL
    SELECT id, accepted_at FROM buddyup.recruitment_application WHERE status = 'ACCEPTED'
    UNION ALL
    SELECT id, accepted_at FROM buddyup.spot_invitation WHERE status = 'ACCEPTED'
    UNION ALL
    SELECT id, accepted_at FROM buddyup.recruitment_invitation WHERE status = 'ACCEPTED'
)
INSERT INTO buddyup.persistent_task
    (id, task_type, deduplication_key, payload, origin_type, origin_id, status, created_at, available_at, expires_at)
SELECT gen_random_uuid(), 'recognition.compliment-reminder', id::text, jsonb_build_object('interactionId', id),
       'matchmaking.interaction', id, 'PENDING', now(),
       greatest(now(), accepted_at + interval '24 hours'), accepted_at + interval '168 hours'
FROM accepted_connections
WHERE accepted_at + interval '168 hours' > now()
ON CONFLICT ON CONSTRAINT uq_persistent_task_dedup DO NOTHING;
