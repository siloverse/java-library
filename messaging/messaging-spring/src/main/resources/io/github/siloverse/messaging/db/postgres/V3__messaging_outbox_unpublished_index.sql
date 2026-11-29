CREATE INDEX IF NOT EXISTS messaging_outbox_unpublished
    ON messaging_outbox (id)
    WHERE published_at IS NULL;