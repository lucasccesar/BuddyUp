CREATE TABLE buddyup.chat_read_position (
    interaction_id uuid NOT NULL,
    reader_id uuid NOT NULL REFERENCES buddyup.account (id),
    read_through bigint NOT NULL CHECK (read_through > 0),
    PRIMARY KEY (interaction_id, reader_id),
    CONSTRAINT fk_chat_read_position_message FOREIGN KEY (interaction_id, read_through)
        REFERENCES buddyup.chat_message (interaction_id, position) ON DELETE CASCADE
);
