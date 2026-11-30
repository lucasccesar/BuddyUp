CREATE TABLE buddyup.persistent_task (
    id uuid PRIMARY KEY,
    task_type text NOT NULL CHECK (task_type ~ '^[a-z][a-z0-9._-]{0,99}$'),
    deduplication_key text NOT NULL CHECK (length(btrim(deduplication_key)) BETWEEN 1 AND 200),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    origin_type text CHECK (origin_type ~ '^[a-z][a-z0-9._-]{0,99}$'),
    origin_id uuid,
    status text NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED', 'DEAD', 'EXPIRED')),
    created_at timestamptz NOT NULL,
    available_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts integer NOT NULL DEFAULT 8 CHECK (max_attempts BETWEEN 1 AND 100),
    lease_owner uuid,
    lease_until timestamptz,
    last_failed_at timestamptz,
    completed_at timestamptz,
    CONSTRAINT uq_persistent_task_dedup UNIQUE (task_type, deduplication_key),
    CONSTRAINT ck_persistent_task_expiration CHECK (expires_at > created_at),
    CONSTRAINT ck_persistent_task_origin CHECK ((origin_type IS NULL) = (origin_id IS NULL)),
    CONSTRAINT ck_persistent_task_lease CHECK (
        (status = 'RUNNING' AND lease_owner IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'RUNNING' AND lease_owner IS NULL AND lease_until IS NULL)
    ),
    CONSTRAINT ck_persistent_task_completion CHECK ((status = 'COMPLETED') = (completed_at IS NOT NULL))
);

CREATE INDEX ix_persistent_task_available
    ON buddyup.persistent_task (available_at, created_at, id)
    WHERE status IN ('PENDING', 'RUNNING');

CREATE INDEX ix_persistent_task_origin ON buddyup.persistent_task (origin_type, origin_id)
    WHERE origin_id IS NOT NULL;
