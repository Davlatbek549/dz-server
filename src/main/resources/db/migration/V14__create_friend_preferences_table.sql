-- One user's private view of one friend: whether they've muted or archived
-- them. Deliberately not columns on friend_requests -- that row belongs to
-- both people, while this is one-sided. Muting someone never shows up on
-- their end. A row exists only once the user has changed something; no row
-- reads as "neither muted nor archived".
create table friend_preferences (
    user_id    uuid        not null references users (id) on delete cascade,
    friend_id  uuid        not null references users (id) on delete cascade,
    muted      boolean     not null default false,
    archived   boolean     not null default false,
    updated_at timestamptz not null default now(),
    primary key (user_id, friend_id),
    check (user_id <> friend_id)
);

-- The primary key already serves "my preferences" (user_id leads it) and the
-- mute check before a chat notification (both columns), so no extra index.
