alter table intake_account_minute
  drop constraint intake_account_minute_spooled_check,
  drop constraint intake_account_minute_folded_check;

create table loss_record (
  id uuid primary key default uuidv7(),
  tenant_id uuid not null,
  source_id uuid,
  element_id uuid,
  minute timestamptz not null,
  from_at timestamptz not null,
  to_at timestamptz not null,
  count bigint check (count > 0),
  reason text not null
    check (reason in ('QUEUE_FULL', 'SPOOL_FULL', 'SPOOL_CORRUPT', 'REFUSED_BY_KAFKA', 'RESTART_GAP')),
  resolved_by uuid,
  created_at timestamptz not null default now(),
  changed_at timestamptz not null default now(),
  announced_at timestamptz,
  check (from_at <= to_at)
);

create unique index loss_record_counted on loss_record (tenant_id, source_id, minute, reason)
  where source_id is not null;
create index loss_record_tenant on loss_record (tenant_id, to_at);
create index loss_record_age on loss_record (to_at);
create index loss_record_unannounced on loss_record (minute)
  where announced_at is null and count is not null;

create table intake_run (
  id uuid primary key,
  instance text not null,
  started_at timestamptz not null,
  last_flush_at timestamptz not null,
  safe_until timestamptz not null,
  listening_at timestamptz not null,
  gap_from timestamptz,
  closed_at timestamptz,
  clean boolean not null default false
);

create index intake_run_last on intake_run (instance, started_at desc);

create table spool_position (
  instance text not null,
  lane text not null,
  file bigint not null check (file >= 0),
  position bigint not null check (position >= 0),
  updated_at timestamptz not null default now(),
  primary key (instance, lane)
);

select platform.apply_tenant_policy('loss_record');
create policy losses_of_all on loss_record to intake_platform using (true) with check (true);

grant select on loss_record to intake_app;
grant select, insert, update, delete on loss_record, intake_run to intake_platform;
grant select, insert, update on spool_position to intake_platform;
grant select on tenant_ref to intake_platform;
