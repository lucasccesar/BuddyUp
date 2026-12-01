ALTER TABLE buddyup.spot_application
    ADD COLUMN expires_at timestamptz,
    ADD COLUMN accepted_at timestamptz,
    ADD COLUMN accepted_position_id uuid,
    ADD CONSTRAINT fk_spot_application_accepted_option FOREIGN KEY (id, accepted_position_id)
        REFERENCES buddyup.spot_application_position (application_id, position_id),
    ADD CONSTRAINT ck_spot_application_acceptance_pair CHECK ((accepted_at IS NULL) = (accepted_position_id IS NULL));

UPDATE buddyup.spot_application application SET expires_at = publication.expires_at
FROM buddyup.spot_publication publication WHERE application.publication_id = publication.id;

CREATE UNIQUE INDEX uq_spot_application_active_player ON buddyup.spot_application (publication_id, applicant_id)
    WHERE status IN ('PENDING', 'ACCEPTED', 'RECONFIRMATION_REQUIRED');
CREATE INDEX ix_spot_application_closed_for_slot ON buddyup.spot_application (publication_id, applicant_id, created_at DESC, id DESC)
    WHERE status = 'CLOSED' AND close_reason = 'SLOT_FILLED';

CREATE TABLE buddyup.activity_notice (
    id uuid PRIMARY KEY,
    recipient_id uuid NOT NULL REFERENCES buddyup.account (id),
    kind text NOT NULL,
    interaction_id uuid NOT NULL,
    publication_id uuid,
    publication_revision bigint NOT NULL CHECK (publication_revision >= 0),
    created_at timestamptz NOT NULL,
    actionable_until timestamptz,
    CONSTRAINT uq_activity_notice_recipient_kind_cycle
        UNIQUE (recipient_id, kind, interaction_id, publication_revision)
);

CREATE INDEX ix_activity_notice_recipient_recent ON buddyup.activity_notice (recipient_id, created_at DESC, id DESC);
