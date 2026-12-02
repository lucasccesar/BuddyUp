CREATE TABLE buddyup.metric_encounter_acceptance (
    interaction_id uuid PRIMARY KEY,
    area text NOT NULL CHECK (area IN ('SPOT_GROUP', 'SPOT_PLAYER', 'RECURRING_RECRUITMENT', 'RECURRING_PLAYER')),
    accepted_at timestamptz NOT NULL,
    initiator_id uuid NOT NULL REFERENCES buddyup.account (id),
    recipient_id uuid NOT NULL REFERENCES buddyup.account (id),
    CONSTRAINT ck_metric_encounter_distinct_players CHECK (initiator_id <> recipient_id)
);

CREATE INDEX ix_metric_encounter_accepted_at ON buddyup.metric_encounter_acceptance (accepted_at);
CREATE INDEX ix_metric_encounter_area_accepted_at ON buddyup.metric_encounter_acceptance (area, accepted_at);

CREATE TABLE buddyup.metric_vacancy_first_fill (
    position_id uuid NOT NULL,
    slot_number integer NOT NULL CHECK (slot_number > 0),
    interaction_id uuid NOT NULL UNIQUE REFERENCES buddyup.metric_encounter_acceptance (interaction_id),
    PRIMARY KEY (position_id, slot_number)
);

CREATE TEMPORARY TABLE prior_encounter_acceptances ON COMMIT DROP AS
SELECT a.id, 'SPOT_GROUP'::text AS area, a.accepted_at, a.applicant_id AS initiator_id, p.owner_id AS recipient_id,
       a.accepted_position_id AS position_id,
       CASE WHEN a.close_reason IN ('PARTICIPANT_LEFT', 'AUTHOR_REMOVED') THEN a.closed_at END AS released_at
FROM buddyup.spot_application a JOIN buddyup.spot_publication p ON p.id = a.publication_id
WHERE a.accepted_at IS NOT NULL
UNION ALL
SELECT i.id, 'SPOT_PLAYER', i.accepted_at, i.inviter_id, i.recipient_id, i.position_id,
       CASE WHEN i.close_reason IN ('PARTICIPANT_LEFT', 'AUTHOR_REMOVED') THEN i.closed_at END
FROM buddyup.spot_invitation i WHERE i.accepted_at IS NOT NULL
UNION ALL
SELECT a.id, 'RECURRING_RECRUITMENT', a.accepted_at, a.applicant_id, p.owner_id, a.accepted_position_id,
       CASE WHEN a.close_reason IN ('PARTICIPANT_LEFT', 'AUTHOR_REMOVED') THEN a.closed_at END
FROM buddyup.recruitment_application a JOIN buddyup.recruitment_publication p ON p.id = a.publication_id
WHERE a.accepted_at IS NOT NULL
UNION ALL
SELECT i.id, 'RECURRING_PLAYER', i.accepted_at, i.inviter_id, i.recipient_id, i.position_id,
       CASE WHEN i.close_reason IN ('PARTICIPANT_LEFT', 'AUTHOR_REMOVED') THEN i.closed_at END
FROM buddyup.recruitment_invitation i WHERE i.accepted_at IS NOT NULL;

INSERT INTO buddyup.metric_encounter_acceptance (interaction_id, area, accepted_at, initiator_id, recipient_id)
SELECT id, area, accepted_at, initiator_id, recipient_id FROM prior_encounter_acceptances;

WITH changes AS (
    SELECT position_id, id, accepted_at AS occurred_at, 1 AS delta, 1 AS event_order
    FROM prior_encounter_acceptances WHERE position_id IS NOT NULL
    UNION ALL
    SELECT position_id, id, greatest(released_at, accepted_at), -1,
           CASE WHEN released_at > accepted_at THEN 0 ELSE 1 END
    FROM prior_encounter_acceptances WHERE position_id IS NOT NULL AND released_at IS NOT NULL
), occupancy AS (
    SELECT position_id, id, occurred_at, delta,
           sum(delta) OVER (PARTITION BY position_id ORDER BY occurred_at, event_order, id, delta DESC) AS slot_number
    FROM changes
)
INSERT INTO buddyup.metric_vacancy_first_fill (position_id, slot_number, interaction_id)
SELECT DISTINCT ON (position_id, slot_number) position_id, slot_number, id
FROM occupancy WHERE delta = 1
ORDER BY position_id, slot_number, occurred_at, id;

CREATE INDEX ix_metric_encounter_initiator_accepted_at
    ON buddyup.metric_encounter_acceptance (initiator_id, accepted_at);
CREATE INDEX ix_metric_encounter_recipient_accepted_at
    ON buddyup.metric_encounter_acceptance (recipient_id, accepted_at);
