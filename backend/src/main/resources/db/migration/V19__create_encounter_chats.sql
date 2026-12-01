CREATE VIEW buddyup.matchmaking_chat_interaction AS
SELECT a.id, 'SPOT_APPLICATION'::text AS kind, a.publication_id,
       a.applicant_id AS first_player_id, p.owner_id AS second_player_id,
       CASE a.status
           WHEN 'ACCEPTED' THEN coalesce(a.accepted_at + interval '30 minutes', a.expires_at, p.expires_at)
           WHEN 'PENDING' THEN coalesce(a.expires_at, p.expires_at)
           WHEN 'RECONFIRMATION_REQUIRED' THEN coalesce(a.closed_at, a.expires_at - interval '20 minutes')
           ELSE least(a.closed_at, coalesce(a.accepted_at + interval '30 minutes', a.expires_at, p.expires_at))
       END AS closes_at
FROM buddyup.spot_application a
JOIN buddyup.spot_publication p ON p.id = a.publication_id
UNION ALL
SELECT a.id, 'RECURRING_APPLICATION', a.publication_id, a.applicant_id, p.owner_id,
       CASE a.status
           WHEN 'ACCEPTED' THEN a.accepted_at + interval '30 minutes'
           WHEN 'DECLINED' THEN a.closed_at + interval '30 minutes'
           WHEN 'PENDING' THEN a.expires_at
           ELSE least(a.closed_at, coalesce(a.accepted_at + interval '30 minutes', a.expires_at))
       END
FROM buddyup.recruitment_application a
JOIN buddyup.recruitment_publication p ON p.id = a.publication_id
UNION ALL
SELECT i.id, 'SPOT_INVITATION', i.publication_id, i.inviter_id, i.recipient_id,
       least(i.expires_at, i.created_at + interval '30 minutes', i.closed_at,
           CASE WHEN i.status = 'PENDING' AND p.status IN ('OPEN', 'EXPIRED') THEN p.expires_at END)
FROM buddyup.spot_invitation i
LEFT JOIN buddyup.spot_publication p ON p.id = i.publication_id
UNION ALL
SELECT i.id, 'RECURRING_INVITATION', i.publication_id, i.inviter_id, i.recipient_id,
       CASE i.status
           WHEN 'ACCEPTED' THEN i.accepted_at + interval '30 minutes'
           WHEN 'DECLINED' THEN i.closed_at + interval '30 minutes'
           ELSE least(coalesce(i.accepted_at + interval '30 minutes', i.expires_at), i.closed_at,
               CASE WHEN i.status = 'PENDING' AND p.status IN ('OPEN', 'EXPIRED') THEN p.expires_at END)
       END
FROM buddyup.recruitment_invitation i
JOIN buddyup.recruitment_publication p ON p.id = i.publication_id;

CREATE VIEW buddyup.chat_window AS
SELECT i.id, i.kind, i.publication_id, i.first_player_id, i.second_player_id,
       least(i.closes_at, first_player.deleted_at, second_player.deleted_at, block.created_at) AS closes_at,
       block.created_at IS NOT NULL AS blocked
FROM buddyup.matchmaking_chat_interaction i
JOIN buddyup.account first_player ON first_player.id = i.first_player_id
JOIN buddyup.account second_player ON second_player.id = i.second_player_id
LEFT JOIN LATERAL (
    SELECT min(created_at) AS created_at FROM buddyup.account_block
    WHERE (blocker_id = i.first_player_id AND blocked_id = i.second_player_id)
       OR (blocker_id = i.second_player_id AND blocked_id = i.first_player_id)
) block ON true;

CREATE TABLE buddyup.chat_conversation (
    interaction_id uuid PRIMARY KEY,
    last_change bigint NOT NULL DEFAULT 0 CHECK (last_change >= 0)
);

CREATE TABLE buddyup.chat_message (
    interaction_id uuid NOT NULL REFERENCES buddyup.chat_conversation ON DELETE CASCADE,
    id uuid NOT NULL,
    author_id uuid NOT NULL REFERENCES buddyup.account,
    position bigint NOT NULL CHECK (position > 0),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
    body text CHECK (char_length(body) BETWEEN 1 AND 2000),
    created_at timestamptz NOT NULL,
    edited_at timestamptz,
    deleted_at timestamptz,
    PRIMARY KEY (interaction_id, id),
    UNIQUE (interaction_id, position),
    CONSTRAINT ck_chat_message_deletion CHECK ((body IS NULL) = (deleted_at IS NOT NULL))
);

CREATE TABLE buddyup.chat_change (
    interaction_id uuid NOT NULL REFERENCES buddyup.chat_conversation ON DELETE CASCADE,
    position bigint NOT NULL CHECK (position > 0),
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (interaction_id, position)
);

CREATE INDEX ix_chat_change_expiry ON buddyup.chat_change (occurred_at);

CREATE TABLE buddyup.chat_message_evidence (
    id uuid PRIMARY KEY,
    interaction_id uuid NOT NULL,
    message_id uuid NOT NULL,
    reporter_id uuid NOT NULL REFERENCES buddyup.account,
    author_id uuid NOT NULL REFERENCES buddyup.account,
    revision bigint NOT NULL CHECK (revision > 0),
    body text NOT NULL CHECK (char_length(body) BETWEEN 1 AND 2000),
    message_created_at timestamptz NOT NULL,
    captured_at timestamptz NOT NULL,
    UNIQUE (interaction_id, message_id, reporter_id, revision)
);
