CREATE TABLE IF NOT EXISTS messaging_inbox
(
    consumer_id  VARCHAR     NOT NULL,
    message_id   UUID        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (consumer_id, message_id)
);