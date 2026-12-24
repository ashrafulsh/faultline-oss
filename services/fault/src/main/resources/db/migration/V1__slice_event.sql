create table slice_event (
  id uuid primary key default uuidv7(),
  tenant_id uuid not null,
  received_at timestamptz not null,
  body text not null check (length(body) between 1 and 8192)
);

create index slice_event_newest on slice_event (received_at desc, id desc);

grant select, insert on slice_event to fault_app;
