-- Quem desliga não conta que leu, nem vê quem leu.
ALTER TABLE users ADD COLUMN read_receipts boolean NOT NULL DEFAULT true;

-- Quando cada pessoa recebeu e leu. Cada linha vale para os envelopes depois de `after_id`, até `message_id`.
CREATE TABLE receipts (
    chat_id    uuid NOT NULL,
    user_id    uuid NOT NULL,
    read       boolean NOT NULL,
    after_id   bigint NOT NULL,
    message_id bigint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (chat_id, user_id, read, message_id),
    FOREIGN KEY (chat_id, user_id) REFERENCES chat_members ON DELETE CASCADE
);
CREATE INDEX receipts_created ON receipts (created_at);
