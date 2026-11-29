ALTER TABLE buddyup.player_profile ADD COLUMN avatar_url text;

CREATE TABLE buddyup.player_game_profile (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES buddyup.player_profile(account_id),
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT uq_player_game_profile_account_game UNIQUE (account_id, source_catalog, game_id),
    CONSTRAINT uq_player_game_profile_catalog_key UNIQUE (id, source_catalog, game_id),
    CONSTRAINT fk_player_game_profile_game FOREIGN KEY (source_catalog, game_id)
        REFERENCES buddyup.catalog_games (source_catalog, id) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE buddyup.player_game_platform (
    profile_id uuid NOT NULL,
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    platform_id uuid NOT NULL,
    game_identifier text NOT NULL CHECK (length(btrim(game_identifier)) BETWEEN 1 AND 100),
    stats_url text,
    is_primary boolean NOT NULL,
    PRIMARY KEY (profile_id, platform_id),
    CONSTRAINT fk_player_game_platform_profile FOREIGN KEY (profile_id, source_catalog, game_id)
        REFERENCES buddyup.player_game_profile (id, source_catalog, game_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_game_platform_catalog FOREIGN KEY (source_catalog, game_id, platform_id)
        REFERENCES buddyup.catalog_game_platforms (source_catalog, game_id, platform_id)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE UNIQUE INDEX uq_player_game_platform_primary
    ON buddyup.player_game_platform (profile_id) WHERE is_primary;

CREATE TABLE buddyup.player_game_role (
    profile_id uuid NOT NULL,
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    role_id uuid NOT NULL,
    PRIMARY KEY (profile_id, role_id),
    CONSTRAINT fk_player_game_role_profile FOREIGN KEY (profile_id, source_catalog, game_id)
        REFERENCES buddyup.player_game_profile (id, source_catalog, game_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_game_role_catalog FOREIGN KEY (source_catalog, game_id, role_id)
        REFERENCES buddyup.catalog_game_roles (source_catalog, game_id, id)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE buddyup.player_mode_metric (
    id uuid PRIMARY KEY,
    profile_id uuid NOT NULL,
    source_catalog text NOT NULL,
    game_id uuid NOT NULL,
    mode_id uuid NOT NULL,
    platform_id uuid NOT NULL,
    context_code text NOT NULL CHECK (length(btrim(context_code)) BETWEEN 1 AND 40),
    metric_type text NOT NULL CHECK (length(btrim(metric_type)) BETWEEN 1 AND 40),
    rank_id uuid,
    numeric_value numeric(16, 4),
    map_id uuid,
    updated_at timestamptz NOT NULL,
    CONSTRAINT ck_player_mode_metric_value CHECK (rank_id IS NOT NULL OR numeric_value IS NOT NULL),
    CONSTRAINT fk_player_mode_metric_profile FOREIGN KEY (profile_id, source_catalog, game_id)
        REFERENCES buddyup.player_game_profile (id, source_catalog, game_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_mode_metric_mode FOREIGN KEY (source_catalog, game_id, mode_id)
        REFERENCES buddyup.catalog_game_modes (source_catalog, game_id, id)
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT fk_player_mode_metric_platform FOREIGN KEY (profile_id, platform_id)
        REFERENCES buddyup.player_game_platform (profile_id, platform_id)
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT fk_player_mode_metric_rank FOREIGN KEY (source_catalog, rank_id)
        REFERENCES buddyup.catalog_ranks (source_catalog, id)
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT fk_player_mode_metric_map FOREIGN KEY (source_catalog, game_id, map_id)
        REFERENCES buddyup.catalog_game_maps (source_catalog, game_id, id)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE UNIQUE INDEX uq_player_mode_metric_context
    ON buddyup.player_mode_metric
    (profile_id, mode_id, platform_id, context_code, metric_type, map_id) NULLS NOT DISTINCT;

CREATE INDEX ix_player_game_profile_account ON buddyup.player_game_profile (account_id);
CREATE INDEX ix_player_mode_metric_profile ON buddyup.player_mode_metric (profile_id);
