CREATE TABLE buddyup.moderation_report (
    id uuid PRIMARY KEY,
    reporter_id uuid NOT NULL REFERENCES buddyup.account,
    target_type text NOT NULL CHECK (target_type IN ('PROFILE', 'PUBLICATION', 'CHAT_MESSAGE')),
    target_id uuid NOT NULL,
    interaction_id uuid,
    source_revision bigint CHECK (source_revision > 0),
    reason text NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 1000 AND length(btrim(reason)) > 0),
    created_at timestamptz NOT NULL,
    evidence_schema_version integer NOT NULL CHECK (evidence_schema_version > 0),
    evidence_snapshot jsonb CHECK (jsonb_typeof(evidence_snapshot) = 'object'),
    CONSTRAINT fk_moderation_report_chat_revision FOREIGN KEY (interaction_id, target_id, reporter_id, source_revision)
        REFERENCES buddyup.chat_message_evidence (interaction_id, message_id, reporter_id, revision),
    CONSTRAINT ck_moderation_report_evidence CHECK (
        (target_type = 'PROFILE' AND interaction_id IS NULL AND source_revision IS NULL
            AND evidence_snapshot IS NOT NULL)
        OR (target_type = 'PUBLICATION' AND interaction_id IS NULL AND source_revision IS NOT NULL
            AND evidence_snapshot IS NOT NULL)
        OR (target_type = 'CHAT_MESSAGE' AND interaction_id IS NOT NULL AND source_revision IS NOT NULL
            AND evidence_snapshot IS NULL))
);

CREATE INDEX ix_moderation_report_queue ON buddyup.moderation_report (created_at DESC, id DESC);
CREATE INDEX ix_moderation_report_chat_evidence
    ON buddyup.moderation_report (interaction_id, target_id, reporter_id, source_revision)
    WHERE interaction_id IS NOT NULL;

CREATE TABLE buddyup.moderation_evidence_access (
    id uuid PRIMARY KEY,
    report_id uuid NOT NULL REFERENCES buddyup.moderation_report,
    actor_id uuid NOT NULL REFERENCES buddyup.account,
    occurred_at timestamptz NOT NULL,
    reason text NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 1000 AND length(btrim(reason)) > 0)
);

CREATE INDEX ix_moderation_evidence_access_report ON buddyup.moderation_evidence_access (report_id, occurred_at, id);
