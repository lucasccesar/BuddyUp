ALTER TABLE buddyup.spot_publication ADD COLUMN lifecycle_cycle bigint NOT NULL DEFAULT 1 CHECK (lifecycle_cycle > 0);
ALTER TABLE buddyup.recruitment_publication ADD COLUMN lifecycle_cycle bigint NOT NULL DEFAULT 1 CHECK (lifecycle_cycle > 0);
ALTER TABLE buddyup.spot_availability ADD COLUMN lifecycle_cycle bigint NOT NULL DEFAULT 1 CHECK (lifecycle_cycle > 0);
ALTER TABLE buddyup.recruitment_availability ADD COLUMN lifecycle_cycle bigint NOT NULL DEFAULT 1 CHECK (lifecycle_cycle > 0);

ALTER TABLE buddyup.activity_notice
    ALTER COLUMN interaction_id DROP NOT NULL,
    ADD COLUMN availability_id uuid,
    ADD COLUMN lifecycle_cycle bigint CHECK (lifecycle_cycle > 0),
    ADD CONSTRAINT ck_activity_notice_target CHECK (
        (interaction_id IS NOT NULL AND availability_id IS NULL AND lifecycle_cycle IS NULL)
        OR (interaction_id IS NULL AND num_nonnulls(publication_id, availability_id) = 1 AND lifecycle_cycle IS NOT NULL)
    );

CREATE UNIQUE INDEX uq_activity_notice_resource_cycle
    ON buddyup.activity_notice (recipient_id, kind, coalesce(publication_id, availability_id), lifecycle_cycle)
    WHERE interaction_id IS NULL;

WITH resources(kind, id, expires_at, lead) AS (
    SELECT 'SPOT_GROUP', id, expires_at, interval '5 minutes' FROM buddyup.spot_publication WHERE status = 'OPEN'
    UNION ALL
    SELECT 'RECURRING_RECRUITMENT', id, expires_at, interval '24 hours' FROM buddyup.recruitment_publication WHERE status = 'OPEN'
    UNION ALL
    SELECT 'SPOT_PLAYER', id, expires_at, interval '5 minutes' FROM buddyup.spot_availability WHERE status = 'ACTIVE'
    UNION ALL
    SELECT 'RECURRING_PLAYER', id, expires_at, interval '24 hours' FROM buddyup.recruitment_availability WHERE status = 'ACTIVE'
)
INSERT INTO buddyup.persistent_task
    (id, task_type, deduplication_key, payload, origin_type, origin_id, status, created_at, available_at, expires_at)
SELECT gen_random_uuid(), 'matchmaking.lifecycle', concat_ws(':', kind, resources.id, 1, action),
       jsonb_build_object('kind', kind, 'resourceId', resources.id, 'cycle', 1, 'action', action),
       'matchmaking.resource', resources.id, 'PENDING', now(),
       greatest(now(), case when action = 'REMIND' then expires_at - lead else expires_at end),
       case when action = 'REMIND' then expires_at else timestamptz '9999-12-31 23:59:59+00' end
FROM resources CROSS JOIN (VALUES ('REMIND'), ('EXPIRE')) AS actions(action)
WHERE action = 'EXPIRE' OR expires_at > now()
ON CONFLICT ON CONSTRAINT uq_persistent_task_dedup DO NOTHING;
