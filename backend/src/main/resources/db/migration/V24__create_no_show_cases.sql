CREATE TABLE buddyup.no_show_case (
    id uuid PRIMARY KEY,
    interaction_id uuid NOT NULL,
    game_id uuid NOT NULL,
    reporter_id uuid NOT NULL REFERENCES buddyup.account,
    reported_player_id uuid NOT NULL REFERENCES buddyup.account,
    accepted_at timestamptz NOT NULL,
    missed_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    contest_until timestamptz NOT NULL,
    triage_due_at timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CONFIRMED', 'DISMISSED')),
    report_reason text NOT NULL CHECK (char_length(report_reason) BETWEEN 1 AND 1000),
    report_message_id uuid,
    report_message_revision bigint,
    contested_at timestamptz,
    contest_reason text CHECK (char_length(contest_reason) BETWEEN 1 AND 1000),
    contest_message_id uuid,
    contest_message_revision bigint,
    triaged_at timestamptz,
    triaged_by uuid REFERENCES buddyup.account,
    triage_reason text CHECK (char_length(triage_reason) BETWEEN 1 AND 1000),
    decided_at timestamptz,
    decided_by uuid REFERENCES buddyup.account,
    decision_reason text CHECK (char_length(decision_reason) BETWEEN 1 AND 1000),
    CONSTRAINT uq_no_show_case_reporter_interaction UNIQUE (reporter_id, interaction_id),
    CONSTRAINT ck_no_show_distinct_players CHECK (reporter_id <> reported_player_id),
    CONSTRAINT ck_no_show_deadlines CHECK (
        accepted_at <= missed_at AND missed_at <= created_at
        AND contest_until > created_at AND triage_due_at > created_at),
    CONSTRAINT ck_no_show_contest CHECK (
        (contested_at IS NULL) = (contest_reason IS NULL)
        AND (contested_at IS NULL OR (contested_at >= created_at AND contested_at < contest_until))),
    CONSTRAINT ck_no_show_triage CHECK (
        num_nonnulls(triaged_at, triaged_by, triage_reason) IN (0, 3)
        AND (triaged_by IS NULL OR (triaged_by <> reporter_id AND triaged_by <> reported_player_id))
        AND triaged_at >= created_at),
    CONSTRAINT ck_no_show_decision CHECK (
        (status = 'OPEN' AND num_nonnulls(decided_at, decided_by, decision_reason) = 0)
        OR (status <> 'OPEN' AND num_nonnulls(decided_at, decided_by, decision_reason, triaged_at) = 4
            AND decided_by <> reporter_id AND decided_by <> reported_player_id AND decided_at >= triaged_at
            AND (decided_at >= contest_until OR (contested_at IS NOT NULL AND decided_at >= contested_at)))),
    CONSTRAINT ck_no_show_message_pairs CHECK (
        (report_message_id IS NULL) = (report_message_revision IS NULL)
        AND (contest_message_id IS NULL) = (contest_message_revision IS NULL)
        AND (contest_message_id IS NULL OR contested_at IS NOT NULL)),
    CONSTRAINT fk_no_show_report_message FOREIGN KEY
        (interaction_id, report_message_id, reporter_id, report_message_revision)
        REFERENCES buddyup.chat_message_evidence (interaction_id, message_id, reporter_id, revision),
    CONSTRAINT fk_no_show_contest_message FOREIGN KEY
        (interaction_id, contest_message_id, reported_player_id, contest_message_revision)
        REFERENCES buddyup.chat_message_evidence (interaction_id, message_id, reporter_id, revision)
);

CREATE INDEX ix_no_show_reporter_recent ON buddyup.no_show_case (reporter_id, created_at DESC, id DESC);
CREATE INDEX ix_no_show_reported_recent ON buddyup.no_show_case (reported_player_id, created_at DESC, id DESC);
CREATE INDEX ix_no_show_queue ON buddyup.no_show_case (status, created_at, id);
CREATE INDEX ix_no_show_confirmed_player ON buddyup.no_show_case (reported_player_id) WHERE status = 'CONFIRMED';

CREATE TABLE buddyup.no_show_evidence_access (
    id uuid PRIMARY KEY,
    case_id uuid NOT NULL REFERENCES buddyup.no_show_case,
    actor_id uuid NOT NULL REFERENCES buddyup.account,
    occurred_at timestamptz NOT NULL,
    reason text NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 1000)
);
CREATE INDEX ix_no_show_evidence_access_case ON buddyup.no_show_evidence_access (case_id, occurred_at, id);

CREATE VIEW buddyup.moderation_open_no_show_cases AS
SELECT id FROM buddyup.no_show_case WHERE status = 'OPEN' AND contested_at IS NULL;

ALTER TABLE buddyup.activity_notice
    ADD COLUMN no_show_case_id uuid REFERENCES buddyup.no_show_case (id),
    DROP CONSTRAINT ck_activity_notice_target,
    ADD CONSTRAINT ck_activity_notice_target CHECK (
        (interaction_id IS NOT NULL AND availability_id IS NULL AND lifecycle_cycle IS NULL AND no_show_case_id IS NULL)
        OR (interaction_id IS NULL AND num_nonnulls(publication_id, availability_id) = 1
            AND lifecycle_cycle IS NOT NULL AND no_show_case_id IS NULL)
        OR (no_show_case_id IS NOT NULL AND num_nonnulls(interaction_id, publication_id, availability_id, lifecycle_cycle) = 0)),
    ADD CONSTRAINT ck_activity_notice_no_show_case CHECK (
        (kind = 'MODERATION_CASE_UPDATED') = (no_show_case_id IS NOT NULL)
        AND (no_show_case_id IS NULL OR publication_revision IN (0, 1)));

CREATE UNIQUE INDEX uq_activity_notice_no_show_update
    ON buddyup.activity_notice (recipient_id, no_show_case_id, publication_revision)
    WHERE no_show_case_id IS NOT NULL;

ALTER TABLE buddyup.notification_preference
    DROP CONSTRAINT ck_notification_preference_kind,
    ADD CONSTRAINT ck_notification_preference_kind CHECK (kind IN (
        'INVITATION_RECEIVED', 'PARTICIPANT_REMOVED', 'APPLICATION_RECONFIRMATION_REQUIRED',
        'PUBLICATION_EXPIRING', 'AVAILABILITY_EXPIRING', 'COMPLIMENT_REMINDER', 'FRIEND_ACTIVITY_OPENED',
        'MODERATION_CASE_UPDATED'));
