CREATE TABLE buddyup.account_login_identity (
    provider text NOT NULL CHECK (provider IN ('google', 'apple')),
    subject text NOT NULL CHECK (length(subject) BETWEEN 1 AND 255),
    account_id uuid NOT NULL REFERENCES buddyup.account (id),
    linked_at timestamptz NOT NULL,
    PRIMARY KEY (provider, subject),
    CONSTRAINT uq_account_login_identity_provider UNIQUE (account_id, provider)
);

CREATE TABLE buddyup.social_authorization_flow (
    id uuid PRIMARY KEY,
    provider text NOT NULL CHECK (provider IN ('google', 'apple')),
    channel text NOT NULL CHECK (channel IN ('WEB', 'MOBILE')),
    state_digest text NOT NULL UNIQUE,
    nonce_digest text NOT NULL,
    code_challenge text NOT NULL,
    code_digest text,
    expires_at timestamptz NOT NULL
);

CREATE INDEX ix_social_authorization_flow_expiry ON buddyup.social_authorization_flow (expires_at, id);

CREATE TABLE buddyup.social_identity_proof (
    digest text PRIMARY KEY,
    provider text NOT NULL CHECK (provider IN ('google', 'apple')),
    channel text NOT NULL CHECK (channel IN ('WEB', 'MOBILE')),
    subject text NOT NULL CHECK (length(subject) BETWEEN 1 AND 255),
    email text,
    email_authoritative boolean NOT NULL CHECK (NOT email_authoritative OR email IS NOT NULL),
    expires_at timestamptz NOT NULL
);

CREATE INDEX ix_social_identity_proof_expiry ON buddyup.social_identity_proof (expires_at, digest);

ALTER TABLE buddyup.auth_challenge
    ALTER COLUMN email_normalized DROP NOT NULL,
    DROP CONSTRAINT auth_challenge_kind_check,
    DROP CONSTRAINT auth_challenge_account_session_check,
    ADD CONSTRAINT auth_challenge_kind_check CHECK (
        kind IN ('REGISTRATION_EMAIL', 'REGISTRATION_PROOF', 'PASSWORD_RESET', 'EMAIL_CHANGE',
                 'REAUTH_CHANGE_EMAIL', 'REAUTH_CHANGE_ROLES', 'REAUTH_LINK_IDENTITY',
                 'REAUTH_UNLINK_IDENTITY', 'REAUTH_SET_PASSWORD', 'REAUTH_DELETE_ACCOUNT')
    ),
    ADD CONSTRAINT auth_challenge_account_session_check CHECK (
        (kind = 'PASSWORD_RESET' AND email_normalized IS NOT NULL AND account_id IS NOT NULL AND session_id IS NULL)
        OR (kind = 'EMAIL_CHANGE' AND email_normalized IS NOT NULL AND account_id IS NOT NULL AND session_id IS NOT NULL)
        OR (kind LIKE 'REAUTH_%' AND account_id IS NOT NULL AND session_id IS NOT NULL)
        OR (kind IN ('REGISTRATION_EMAIL', 'REGISTRATION_PROOF') AND email_normalized IS NOT NULL AND session_id IS NULL)
    );

CREATE UNIQUE INDEX uq_auth_challenge_social_account_token ON buddyup.auth_challenge (kind, secret_digest)
    WHERE kind IN ('REAUTH_LINK_IDENTITY', 'REAUTH_UNLINK_IDENTITY', 'REAUTH_SET_PASSWORD', 'REAUTH_DELETE_ACCOUNT');
