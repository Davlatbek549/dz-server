-- Changing the address an account signs in with.
--
-- The code for it goes to the *new* address, and proving that mailbox is what
-- moves the account there. The address being proven travels with the code
-- rather than on `users`, so a change that is never confirmed leaves nothing
-- behind on the account, and asking again for a different address simply
-- retires the older code (and the address it was for) like any other resend.
--
-- Null for every other purpose.
alter table verification_codes add column new_email text;
