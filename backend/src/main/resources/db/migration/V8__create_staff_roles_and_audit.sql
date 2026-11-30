CREATE TABLE buddyup.account_staff_role (
    account_id uuid NOT NULL REFERENCES buddyup.account (id),
    role text NOT NULL CHECK (role IN ('CATALOG', 'MODERATION', 'OWNER')),
    PRIMARY KEY (account_id, role)
);

CREATE TABLE buddyup.staff_role_audit (
    id uuid PRIMARY KEY,
    actor_id uuid NOT NULL REFERENCES buddyup.account (id),
    target_id uuid NOT NULL REFERENCES buddyup.account (id),
    occurred_at timestamptz NOT NULL,
    reason text NOT NULL CHECK (length(btrim(reason)) > 0),
    roles_before text[] NOT NULL CHECK (roles_before <@ ARRAY['CATALOG', 'MODERATION', 'OWNER']),
    roles_after text[] NOT NULL CHECK (roles_after <@ ARRAY['CATALOG', 'MODERATION', 'OWNER'])
);

CREATE INDEX ix_staff_role_audit_target_time ON buddyup.staff_role_audit (target_id, occurred_at, id);

ALTER TABLE buddyup.auth_challenge
    DROP CONSTRAINT auth_challenge_kind_check,
    ADD CONSTRAINT auth_challenge_kind_check CHECK (kind IN (
        'REGISTRATION_EMAIL', 'REGISTRATION_PROOF', 'PASSWORD_RESET', 'REAUTH_CHANGE_EMAIL',
        'REAUTH_CHANGE_ROLES', 'EMAIL_CHANGE'
    )),
    DROP CONSTRAINT auth_challenge_account_session_check,
    ADD CONSTRAINT auth_challenge_account_session_check CHECK (
        (kind = 'PASSWORD_RESET' AND account_id IS NOT NULL AND session_id IS NULL)
        OR (kind IN ('REAUTH_CHANGE_EMAIL', 'REAUTH_CHANGE_ROLES', 'EMAIL_CHANGE')
            AND account_id IS NOT NULL AND session_id IS NOT NULL)
        OR (kind IN ('REGISTRATION_EMAIL', 'REGISTRATION_PROOF') AND session_id IS NULL)
    );

CREATE UNIQUE INDEX uq_auth_challenge_role_proof ON buddyup.auth_challenge (secret_digest)
    WHERE kind = 'REAUTH_CHANGE_ROLES';
