ALTER TABLE buddyup.spot_invitation
    DROP CONSTRAINT spot_invitation_close_reason_check,
    ADD CONSTRAINT ck_spot_invitation_close_reason CHECK (close_reason IN (
        'RECIPIENT_DECLINED', 'ACTOR_CANCELLED', 'PARTICIPANT_LEFT', 'AUTHOR_REMOVED', 'SLOT_FILLED',
        'REQUIREMENTS_CHANGED', 'PUBLICATION_CLOSED', 'AVAILABILITY_CANCELLED', 'GAME_REMOVED',
        'MODE_DISABLED', 'OTHER_INVITATION_ACCEPTED', 'PLAYER_BLOCKED'));

ALTER TABLE buddyup.recruitment_invitation
    DROP CONSTRAINT recruitment_invitation_close_reason_check,
    ADD CONSTRAINT ck_recruitment_invitation_close_reason CHECK (close_reason IN (
        'RECIPIENT_DECLINED', 'ACTOR_CANCELLED', 'PARTICIPANT_LEFT', 'AUTHOR_REMOVED', 'SLOT_FILLED',
        'REQUIREMENTS_CHANGED', 'PUBLICATION_CLOSED', 'AVAILABILITY_CANCELLED', 'GAME_REMOVED',
        'MODE_DISABLED', 'OTHER_INVITATION_ACCEPTED', 'PLAYER_BLOCKED'));

ALTER TABLE buddyup.recruitment_application
    DROP CONSTRAINT recruitment_application_close_reason_check,
    ADD CONSTRAINT ck_recruitment_application_close_reason CHECK (close_reason IN (
        'RECIPIENT_DECLINED', 'ACTOR_CANCELLED', 'SLOT_FILLED', 'REQUIREMENTS_CHANGED', 'PUBLICATION_CLOSED',
        'ACCOUNT_DELETED', 'GAME_REMOVED', 'MODE_DISABLED', 'PARTICIPANT_LEFT', 'AUTHOR_REMOVED', 'PLAYER_BLOCKED'));

CREATE INDEX ix_spot_invitation_pending_pair ON buddyup.spot_invitation (inviter_id, recipient_id, id)
    WHERE status = 'PENDING';
CREATE INDEX ix_recruitment_invitation_pending_pair ON buddyup.recruitment_invitation (inviter_id, recipient_id, id)
    WHERE status = 'PENDING';
CREATE INDEX ix_spot_application_pending_applicant ON buddyup.spot_application (applicant_id, publication_id)
    WHERE status IN ('PENDING', 'RECONFIRMATION_REQUIRED');
CREATE INDEX ix_recruitment_application_pending_applicant ON buddyup.recruitment_application (applicant_id, publication_id)
    WHERE status = 'PENDING';

CREATE VIEW buddyup.social_accepted_friends AS
SELECT id AS friendship_id, requester_id AS player_id, recipient_id AS friend_id
FROM buddyup.friendship WHERE status = 'ACCEPTED'
UNION ALL
SELECT id, recipient_id, requester_id
FROM buddyup.friendship WHERE status = 'ACCEPTED';

CREATE VIEW buddyup.matchmaking_open_activities AS
SELECT id, expires_at FROM buddyup.spot_publication WHERE status = 'OPEN'
UNION ALL SELECT id, expires_at FROM buddyup.recruitment_publication WHERE status = 'OPEN'
UNION ALL SELECT id, expires_at FROM buddyup.spot_availability WHERE status = 'ACTIVE'
UNION ALL SELECT id, expires_at FROM buddyup.recruitment_availability WHERE status = 'ACTIVE';

ALTER TABLE buddyup.activity_notice
    ADD COLUMN friendship_id uuid REFERENCES buddyup.friendship (id),
    ADD CONSTRAINT ck_activity_notice_friendship CHECK (
        (kind = 'FRIEND_ACTIVITY_OPENED') = (friendship_id IS NOT NULL)
        AND (friendship_id IS NULL OR (interaction_id IS NULL AND lifecycle_cycle = 1))
    );

ALTER TABLE buddyup.notification_preference
    DROP CONSTRAINT notification_preference_kind_check,
    ADD CONSTRAINT ck_notification_preference_kind CHECK (kind IN (
        'INVITATION_RECEIVED', 'PARTICIPANT_REMOVED', 'APPLICATION_RECONFIRMATION_REQUIRED',
        'PUBLICATION_EXPIRING', 'AVAILABILITY_EXPIRING', 'COMPLIMENT_REMINDER', 'FRIEND_ACTIVITY_OPENED'));
