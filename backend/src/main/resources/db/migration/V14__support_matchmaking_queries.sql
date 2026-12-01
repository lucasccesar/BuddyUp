CREATE TABLE buddyup.account_block (
    blocker_id uuid NOT NULL REFERENCES buddyup.account (id),
    blocked_id uuid NOT NULL REFERENCES buddyup.account (id),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT ck_account_block_distinct CHECK (blocker_id <> blocked_id)
);

CREATE INDEX ix_account_block_reverse ON buddyup.account_block (blocked_id, blocker_id);

CREATE VIEW buddyup.social_hidden_players AS
SELECT blocker_id AS viewer_id, blocked_id AS player_id FROM buddyup.account_block
UNION ALL
SELECT blocked_id, blocker_id FROM buddyup.account_block;

CREATE VIEW buddyup.accounts_active_players AS
SELECT id FROM buddyup.account WHERE state = 'ACTIVE';

CREATE VIEW buddyup.accounts_player_languages AS
SELECT profile.account_id AS player_id, language.language_code
FROM buddyup.player_profile profile
JOIN buddyup.profile_language language ON language.profile_id = profile.account_id;

CREATE VIEW buddyup.accounts_player_games AS
SELECT account_id AS player_id, source_catalog, game_id FROM buddyup.player_game_profile;

CREATE VIEW buddyup.catalog_discovery_games AS
SELECT source_catalog, id AS game_id, md5(jsonb_build_array('games', source_catalog, id)::text)::uuid AS public_id
FROM buddyup.catalog_games WHERE is_active;

CREATE VIEW buddyup.catalog_discovery_modes AS
SELECT source_catalog, game_id, id AS mode_id, md5(jsonb_build_array('game_modes', source_catalog, id)::text)::uuid AS public_id
FROM buddyup.catalog_game_modes WHERE is_active;

ALTER TABLE buddyup.spot_publication ADD COLUMN finished_at timestamptz;
ALTER TABLE buddyup.recruitment_publication ADD COLUMN finished_at timestamptz;

UPDATE buddyup.spot_publication publication SET finished_at = CASE publication.status
    WHEN 'FULL' THEN coalesce((
        SELECT max(accepted_at) FROM (
            SELECT accepted_at FROM buddyup.spot_application WHERE publication_id = publication.id
            UNION ALL
            SELECT accepted_at FROM buddyup.spot_invitation WHERE publication_id = publication.id
        ) acceptance
    ), least(publication.expires_at, now()))
    WHEN 'EXPIRED' THEN publication.expires_at
    ELSE least(publication.expires_at, now())
END WHERE status <> 'OPEN';

UPDATE buddyup.recruitment_publication publication SET finished_at = CASE publication.status
    WHEN 'FULL' THEN coalesce((
        SELECT max(accepted_at) FROM (
            SELECT accepted_at FROM buddyup.recruitment_application WHERE publication_id = publication.id
            UNION ALL
            SELECT accepted_at FROM buddyup.recruitment_invitation WHERE publication_id = publication.id
        ) acceptance
    ), least(publication.expires_at, now()))
    WHEN 'EXPIRED' THEN publication.expires_at
    ELSE least(publication.expires_at, now())
END WHERE status <> 'OPEN';

UPDATE buddyup.spot_invitation SET closed_at = least(expires_at, now())
WHERE status IN ('DECLINED', 'CANCELLED') AND closed_at IS NULL;

UPDATE buddyup.recruitment_invitation SET closed_at = least(expires_at, now())
WHERE status IN ('DECLINED', 'CANCELLED') AND closed_at IS NULL;

CREATE INDEX ix_spot_publication_discovery ON buddyup.spot_publication (created_at DESC, id DESC) WHERE status = 'OPEN';
CREATE INDEX ix_recruitment_publication_discovery ON buddyup.recruitment_publication (created_at DESC, id DESC) WHERE status = 'OPEN';
CREATE INDEX ix_spot_availability_discovery ON buddyup.spot_availability (created_at DESC, id DESC) WHERE status = 'ACTIVE';
CREATE INDEX ix_recruitment_availability_discovery ON buddyup.recruitment_availability (created_at DESC, id DESC) WHERE status = 'ACTIVE';

CREATE INDEX ix_spot_publication_game_discovery
    ON buddyup.spot_publication (source_catalog, game_id, created_at DESC, id DESC) WHERE status = 'OPEN';
CREATE INDEX ix_recruitment_publication_game_discovery
    ON buddyup.recruitment_publication (source_catalog, game_id, created_at DESC, id DESC) WHERE status = 'OPEN';
CREATE INDEX ix_spot_availability_game_discovery
    ON buddyup.spot_availability (source_catalog, game_id, created_at DESC, id DESC) WHERE status = 'ACTIVE';
CREATE INDEX ix_recruitment_availability_game_discovery
    ON buddyup.recruitment_availability (source_catalog, game_id, created_at DESC, id DESC) WHERE status = 'ACTIVE';

CREATE INDEX ix_spot_publication_owner_recent ON buddyup.spot_publication (owner_id, created_at DESC, id DESC);
CREATE INDEX ix_recruitment_publication_owner_recent ON buddyup.recruitment_publication (owner_id, created_at DESC, id DESC);
CREATE INDEX ix_spot_application_applicant_recent ON buddyup.spot_application (applicant_id, created_at DESC, id DESC);
CREATE INDEX ix_recruitment_application_applicant_recent ON buddyup.recruitment_application (applicant_id, created_at DESC, id DESC);
CREATE INDEX ix_spot_invitation_inviter_recent ON buddyup.spot_invitation (inviter_id, created_at DESC, id DESC);
CREATE INDEX ix_spot_invitation_recipient_recent ON buddyup.spot_invitation (recipient_id, created_at DESC, id DESC);
CREATE INDEX ix_recruitment_invitation_inviter_recent ON buddyup.recruitment_invitation (inviter_id, created_at DESC, id DESC);
CREATE INDEX ix_recruitment_invitation_recipient_recent ON buddyup.recruitment_invitation (recipient_id, created_at DESC, id DESC);

CREATE VIEW buddyup.matchmaking_discovery_items AS
SELECT id, 'SPOT_GROUP'::text AS kind, owner_id AS player_id, source_catalog, game_id, mode_id, created_at, expires_at
FROM buddyup.spot_publication WHERE status = 'OPEN'
UNION ALL
SELECT id, 'RECURRING_RECRUITMENT', owner_id, source_catalog, game_id, mode_id, created_at, expires_at
FROM buddyup.recruitment_publication WHERE status = 'OPEN'
UNION ALL
SELECT id, 'SPOT_PLAYER', player_id, source_catalog, game_id, NULL::uuid, created_at, expires_at
FROM buddyup.spot_availability WHERE status = 'ACTIVE'
UNION ALL
SELECT id, 'RECURRING_PLAYER', player_id, source_catalog, game_id, NULL::uuid, created_at, expires_at
FROM buddyup.recruitment_availability WHERE status = 'ACTIVE';
