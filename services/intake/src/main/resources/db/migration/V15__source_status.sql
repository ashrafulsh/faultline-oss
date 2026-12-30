create table source_status (
  source_id uuid primary key,
  tenant_id uuid not null,
  state text not null default 'UNKNOWN' check (state in ('UP', 'SILENT', 'UNKNOWN')),
  last_seen_at timestamptz,
  since timestamptz not null,
  has_heartbeat boolean not null default false
);

create index source_status_tenant on source_status (tenant_id);

select platform.apply_tenant_policy('source_status');
create policy status_of_all on source_status to intake_platform using (true) with check (true);
create policy status_read_by_registry on source_status for select to intake_registry using (true);

grant select, insert, update, delete on source_status to intake_app;
grant select, insert, update on source_status to intake_platform;
grant select on source_status to intake_registry;
