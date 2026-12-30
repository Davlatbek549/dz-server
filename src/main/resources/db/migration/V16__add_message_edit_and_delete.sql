-- When the sender last changed the text, and when they deleted the message.
-- Both null for a message left as it was sent.
--
-- Deleting is soft: the row stays, but every read filters on deleted_at, so to
-- the API a deleted message no longer exists.
alter table messages
    add column edited_at  timestamptz null,
    add column deleted_at timestamptz null;
