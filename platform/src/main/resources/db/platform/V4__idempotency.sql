create table idempotency_key (
  tenant_id uuid not null,
  actor text not null,
  key text not null,
  request_hash bytea not null,
  status int not null,
  headers jsonb not null,
  body text not null,
  created_at timestamptz not null,
  primary key (tenant_id, actor, key)
);

create index idempotency_old on idempotency_key (tenant_id, created_at);

select platform.apply_tenant_policy('idempotency_key');

do $$
begin
  execute format('grant select, insert, update, delete on idempotency_key to %I',
    regexp_replace(current_database(), '^fl_', '') || '_app');
end
$$;
