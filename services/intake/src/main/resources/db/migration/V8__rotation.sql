alter table credential_profile
  add column next_user_name text check (next_user_name ~ '^[A-Za-z0-9._-]{1,32}$'),
  add column next_auth_secret_enc text check (next_auth_secret_enc ~ '^v[0-9]+:'),
  add column next_priv_secret_enc text check (next_priv_secret_enc ~ '^v[0-9]+:'),
  add column next_until timestamptz,
  add constraint credential_profile_next check (
    num_nulls(next_user_name, next_auth_secret_enc, next_priv_secret_enc, next_until) in (0, 4)
    and next_user_name is distinct from user_name);

create index credential_profile_next_until on credential_profile (next_until)
  where next_until is not null;

alter table source_binding add column seen_at timestamptz;

grant update (generation, seen_at) on source_binding to intake_app;
