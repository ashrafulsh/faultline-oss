create table outbox_event (
  id uuid primary key,
  seq bigint generated always as identity,
  broker text not null check (broker in ('KAFKA', 'RABBIT')),
  tenant_id uuid not null,
  topic text not null,
  msg_key text not null,
  type text not null,
  payload json not null,
  payload_bytes int not null,
  headers jsonb not null,
  created_at timestamptz not null,
  published_at timestamptz
);

create index outbox_waiting on outbox_event (broker, seq) where published_at is null;
create index outbox_published on outbox_event (tenant_id, published_at) where published_at is not null;

create table inbox_message (
  consumer text not null,
  message_id uuid not null,
  tenant_id uuid not null,
  processed_at timestamptz not null,
  primary key (tenant_id, consumer, message_id)
);

create index inbox_processed on inbox_message (tenant_id, processed_at);

select platform.apply_tenant_policy('outbox_event');
select platform.apply_tenant_policy('inbox_message');

do $$
declare
  service text := regexp_replace(current_database(), '^fl_', '');
begin
  execute format('grant select, insert, delete on outbox_event, inbox_message to %I', service || '_app');
  execute format('grant usage on schema public to %I', service || '_relay');
  execute format('grant select, update (published_at) on outbox_event to %I', service || '_relay');
  execute format('create policy relay_reads on outbox_event for select to %I using (true)', service || '_relay');
  execute format('create policy relay_marks on outbox_event for update to %I using (true)', service || '_relay');
end
$$;
