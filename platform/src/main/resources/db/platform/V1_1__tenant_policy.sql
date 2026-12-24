create schema platform;

create function platform.apply_tenant_policy(protected regclass) returns void
language plpgsql as $$
begin
  execute format('alter table %s enable row level security', protected);
  execute format('alter table %s force row level security', protected);
  execute format(
    'create policy tenant_rows on %s
       using (tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid)
       with check (tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid)',
    protected);
end
$$;

create table tenant_ref (
  tenant_id uuid primary key,
  slug text not null unique check (slug ~ '^[a-z][a-z0-9-]{2,30}$'),
  name text not null,
  zone text not null,
  status text not null check (status in ('ACTIVE', 'SUSPENDED')),
  settings jsonb not null default '{}',
  version int not null default 1
);

do $$
begin
  execute format('grant select, insert, update on tenant_ref to %I',
    regexp_replace(current_database(), '^fl_', '') || '_app');
end
$$;
