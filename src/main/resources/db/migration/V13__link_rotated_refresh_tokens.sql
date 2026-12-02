-- Which token a rotation handed out in place of this one. A client whose
-- renewal answer never arrived still holds the old token; while the
-- replacement it never received is unused, the old one may renew once more
-- (see RefreshTokenService.rotate).
alter table refresh_tokens
    add column replaced_by uuid references refresh_tokens (id) on delete set null;
