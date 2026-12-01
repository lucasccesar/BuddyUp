ALTER TABLE buddyup.activity_notice
    ADD COLUMN read_at timestamptz,
    ADD COLUMN email_sent_at timestamptz;

CREATE TABLE buddyup.notification_preference (
    account_id uuid NOT NULL REFERENCES buddyup.account,
    kind text NOT NULL CHECK (kind IN ('INVITATION_RECEIVED', 'PARTICIPANT_REMOVED',
        'APPLICATION_RECONFIRMATION_REQUIRED', 'PUBLICATION_EXPIRING', 'AVAILABILITY_EXPIRING', 'COMPLIMENT_REMINDER')),
    push_enabled boolean NOT NULL,
    email_enabled boolean NOT NULL,
    PRIMARY KEY (account_id, kind)
);

CREATE VIEW buddyup.accounts_notification_email AS
SELECT id, email_normalized AS email FROM buddyup.account
WHERE state = 'ACTIVE' AND email_verified_at IS NOT NULL AND email_normalized IS NOT NULL;

CREATE VIEW buddyup.accounts_notification_sessions AS
SELECT session.id, session.account_id, session.remember_me, session.last_seen_at
FROM buddyup.account_session session
JOIN buddyup.account account ON account.id = session.account_id
WHERE account.state = 'ACTIVE' AND session.channel = 'MOBILE'
  AND session.revoked_at IS NULL AND session.session_epoch = account.session_epoch;

CREATE TABLE buddyup.notification_device (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES buddyup.account,
    session_id uuid NOT NULL REFERENCES buddyup.account_session,
    push_token text NOT NULL UNIQUE CHECK (char_length(push_token) BETWEEN 17 AND 256),
    disabled_at timestamptz
);

CREATE INDEX ix_notification_device_active_account ON buddyup.notification_device (account_id)
    WHERE disabled_at IS NULL;

CREATE TABLE buddyup.notification_push_delivery (
    notice_id uuid NOT NULL REFERENCES buddyup.activity_notice ON DELETE CASCADE,
    device_id uuid NOT NULL REFERENCES buddyup.notification_device ON DELETE CASCADE,
    session_id uuid NOT NULL REFERENCES buddyup.account_session,
    state text NOT NULL CHECK (state IN ('PENDING', 'TICKETED', 'DELIVERED', 'FAILED', 'CANCELLED')),
    ticket_id text,
    PRIMARY KEY (notice_id, device_id),
    CONSTRAINT ck_notification_ticket CHECK (state NOT IN ('TICKETED', 'DELIVERED') OR ticket_id IS NOT NULL)
);

CREATE INDEX ix_notification_push_delivery_device ON buddyup.notification_push_delivery (device_id);
