-- The person a notification is about, so the app can open the chat with them.
-- Null where nobody is (goals, store), and for every row older than this
-- column: the only trace of a sender those have is a name in the title, and
-- names aren't unique.
--
-- Set null rather than cascade: when the sender deletes their account the
-- notification stays, it just no longer leads to anyone.
alter table notifications
    add column sender_id uuid references users (id) on delete set null;

-- Chat notifications used to carry a copy of the message, which stayed
-- readable after the message was edited or deleted. New ones don't; this
-- clears the old ones, for good. Other categories keep their text.
update notifications set message = '' where category = 'Chat';
