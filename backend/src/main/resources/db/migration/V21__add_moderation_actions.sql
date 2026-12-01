ALTER TABLE buddyup.account ADD COLUMN suspended_at timestamptz;
UPDATE buddyup.account SET suspended_at = statement_timestamp() WHERE state = 'SUSPENDED';
ALTER TABLE buddyup.account ADD CONSTRAINT ck_account_suspension_time
    CHECK (state <> 'SUSPENDED' OR suspended_at IS NOT NULL);

ALTER TABLE buddyup.player_profile ADD COLUMN moderation_hidden_at timestamptz;
ALTER TABLE buddyup.chat_message
    ADD COLUMN moderation_hidden_body text,
    ADD CONSTRAINT ck_chat_moderation_hidden_body
        CHECK (moderation_hidden_body IS NULL OR (deleted_at IS NOT NULL AND char_length(moderation_hidden_body) BETWEEN 1 AND 2000));

ALTER TABLE buddyup.spot_publication
    ADD COLUMN moderation_visibility text NOT NULL DEFAULT 'VISIBLE'
        CHECK (moderation_visibility IN ('VISIBLE', 'HIDDEN', 'REMOVED')),
    ADD CONSTRAINT ck_spot_publication_moderation_visibility
        CHECK (moderation_visibility = 'VISIBLE' OR status IN ('CLOSED', 'EXPIRED')),
    DROP CONSTRAINT ck_spot_publication_close_reason_value,
    ADD CONSTRAINT ck_spot_publication_close_reason_value CHECK (close_reason IN (
        'AUTHOR_CLOSED', 'GAME_REMOVED', 'MODE_DISABLED', 'ACCOUNT_DELETED',
        'ACCOUNT_SUSPENDED', 'MODERATION_HIDDEN', 'MODERATION_REMOVED'));

ALTER TABLE buddyup.recruitment_publication
    ADD COLUMN moderation_visibility text NOT NULL DEFAULT 'VISIBLE'
        CHECK (moderation_visibility IN ('VISIBLE', 'HIDDEN', 'REMOVED')),
    ADD CONSTRAINT ck_recruitment_publication_moderation_visibility
        CHECK (moderation_visibility = 'VISIBLE' OR status IN ('CLOSED', 'EXPIRED')),
    DROP CONSTRAINT recruitment_publication_close_reason_check,
    ADD CONSTRAINT recruitment_publication_close_reason_check CHECK (close_reason IN (
        'AUTHOR_CLOSED', 'GAME_REMOVED', 'MODE_DISABLED', 'ACCOUNT_DELETED',
        'ACCOUNT_SUSPENDED', 'MODERATION_HIDDEN', 'MODERATION_REMOVED'));

ALTER TABLE buddyup.spot_availability
    DROP CONSTRAINT spot_availability_close_reason_check,
    ADD CONSTRAINT spot_availability_close_reason_check CHECK (close_reason IN (
        'PLAYER_CANCELLED', 'INVITATION_ACCEPTED', 'GAME_REMOVED', 'ACCOUNT_DELETED', 'ACCOUNT_SUSPENDED'));

ALTER TABLE buddyup.recruitment_availability
    DROP CONSTRAINT recruitment_availability_close_reason_check,
    ADD CONSTRAINT recruitment_availability_close_reason_check CHECK (close_reason IN (
        'PLAYER_CANCELLED', 'INVITATION_ACCEPTED', 'GAME_REMOVED', 'ACCOUNT_DELETED', 'ACCOUNT_SUSPENDED'));

CREATE OR REPLACE VIEW buddyup.chat_window AS
SELECT i.id, i.kind, i.publication_id, i.first_player_id, i.second_player_id,
       least(i.closes_at, first_player.deleted_at, second_player.deleted_at,
           first_player.suspended_at, second_player.suspended_at, block.created_at) AS closes_at,
       block.created_at IS NOT NULL AS blocked
FROM buddyup.matchmaking_chat_interaction i
JOIN buddyup.account first_player ON first_player.id = i.first_player_id
JOIN buddyup.account second_player ON second_player.id = i.second_player_id
LEFT JOIN LATERAL (
    SELECT min(created_at) AS created_at FROM buddyup.account_block
    WHERE (blocker_id = i.first_player_id AND blocked_id = i.second_player_id)
       OR (blocker_id = i.second_player_id AND blocked_id = i.first_player_id)
) block ON true;

CREATE TABLE buddyup.moderation_action (
    id uuid NOT NULL,
    report_id uuid NOT NULL REFERENCES buddyup.moderation_report,
    actor_id uuid NOT NULL REFERENCES buddyup.account,
    subject_id uuid NOT NULL REFERENCES buddyup.account,
    action_type text NOT NULL CHECK (action_type IN ('HIDE_CONTENT', 'REMOVE_PUBLICATION', 'SUSPEND_ACCOUNT', 'REVIEW_AGE')),
    age_outcome text CHECK (age_outcome IN ('ELIGIBLE', 'UNDERAGE', 'INCONCLUSIVE')),
    reason text NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 1000 AND length(btrim(reason)) > 0),
    changed boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (report_id, id),
    CONSTRAINT ck_moderation_action_age_review CHECK ((action_type = 'REVIEW_AGE') = (age_outcome IS NOT NULL))
);

CREATE INDEX ix_moderation_action_report ON buddyup.moderation_action (report_id, occurred_at, id);
