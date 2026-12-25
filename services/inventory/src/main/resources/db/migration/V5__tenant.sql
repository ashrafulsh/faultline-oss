create table tenant (
  id uuid primary key,
  slug text not null unique check (slug ~ '^[a-z][a-z0-9-]{2,30}$'),
  name text not null check (length(name) between 2 and 80),
  zone text not null,
  status text not null check (status in ('ACTIVE', 'SUSPENDED')),
  settings jsonb not null default '{}' check (jsonb_typeof(settings) = 'object'),
  version int not null default 1,
  created_at timestamptz not null,
  updated_at timestamptz not null
);

grant select, insert, update on tenant to inventory_app;
