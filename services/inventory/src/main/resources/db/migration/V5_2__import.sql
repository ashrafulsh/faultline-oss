create table import_batch (
  id uuid primary key,
  tenant_id uuid not null,
  file_name text not null check (length(file_name) between 1 and 200),
  sha256 text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  mode text not null check (mode in ('DRY_RUN', 'APPLY')),
  state text not null check (state in ('WAITING', 'RUNNING', 'DONE', 'STOPPED')),
  row_count int not null check (row_count > 0),
  rows_done int not null default 0,
  last_row int not null default 0,
  created int not null default 0,
  updated int not null default 0,
  same int not null default 0,
  failed int not null default 0,
  created_by text not null,
  created_by_name text,
  created_at timestamptz not null,
  moved_at timestamptz not null,
  unique (tenant_id, id)
);

create index import_batch_time on import_batch (tenant_id, created_at);

create table import_row (
  tenant_id uuid not null,
  import_id uuid not null,
  row_number int not null check (row_number > 1),
  dn text collate "C" not null check (octet_length(dn) <= 2000),
  cells jsonb not null,
  outcome text check (outcome in ('CREATE', 'UPDATE', 'SAME', 'ERROR')),
  code text,
  fault_column text,
  detail text,
  primary key (import_id, row_number),
  foreign key (tenant_id, import_id) references import_batch (tenant_id, id) on delete cascade
);

create index import_row_dn on import_row (import_id, dn);
create index import_row_outcome on import_row (import_id, outcome, row_number);

select platform.apply_tenant_policy('import_batch');
select platform.apply_tenant_policy('import_row');

grant select, insert, update, delete on import_batch, import_row to inventory_app;
