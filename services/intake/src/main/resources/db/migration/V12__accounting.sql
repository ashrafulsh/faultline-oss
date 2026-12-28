create table intake_account_minute (
  source_id uuid not null,
  minute timestamptz not null,
  tenant_id uuid not null,
  received bigint not null check (received >= 0),
  published bigint not null check (published >= 0),
  folded bigint not null check (folded >= 0),
  spooled bigint not null check (spooled >= 0),
  rejected bigint not null check (rejected >= 0),
  dropped bigint not null check (dropped >= 0),
  gap boolean not null default false,
  stored bigint check (stored >= 0),
  primary key (source_id, minute)
);

create index intake_account_minute_tenant on intake_account_minute (tenant_id, minute);
create index intake_account_minute_age on intake_account_minute (minute);

select platform.apply_tenant_policy('intake_account_minute');
create policy counts_of_all on intake_account_minute to intake_platform using (true) with check (true);

grant select on intake_account_minute to intake_app;
grant select, insert, update, delete on intake_account_minute to intake_platform;
