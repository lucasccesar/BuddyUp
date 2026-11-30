CREATE TABLE buddyup.friendship (
    id uuid PRIMARY KEY,
    requester_id uuid NOT NULL REFERENCES buddyup.account (id),
    recipient_id uuid NOT NULL REFERENCES buddyup.account (id),
    first_player_id uuid GENERATED ALWAYS AS (least(requester_id, recipient_id)) STORED,
    second_player_id uuid GENERATED ALWAYS AS (greatest(requester_id, recipient_id)) STORED,
    status text NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED', 'REMOVED')),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT ck_friendship_distinct_players CHECK (requester_id <> recipient_id)
);

CREATE UNIQUE INDEX uq_friendship_active_pair ON buddyup.friendship (first_player_id, second_player_id)
    WHERE status IN ('PENDING', 'ACCEPTED');
CREATE INDEX ix_friendship_active_requester ON buddyup.friendship (requester_id, created_at DESC, id DESC)
    WHERE status IN ('PENDING', 'ACCEPTED');
CREATE INDEX ix_friendship_active_recipient ON buddyup.friendship (recipient_id, created_at DESC, id DESC)
    WHERE status IN ('PENDING', 'ACCEPTED');
