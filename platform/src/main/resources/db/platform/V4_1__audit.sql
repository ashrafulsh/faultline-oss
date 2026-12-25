create table audit_event (
  id uuid primary key,
  tenant_id uuid not null,
  at timestamptz not null,
  actor_id text,
  actor_name text,
  actor_ip inet,
  action text not null,
  object_type text not null,
  object_id text not null,
  before jsonb,
  after jsonb,
  reason text,
  trace_id text,
  seq bigint,
  prev_hash text,
  hash text,
  unique (tenant_id, seq),
  check (seq > 0),
  check (num_nonnulls(seq, prev_hash, hash) in (0, 3))
);

create index audit_newest on audit_event (tenant_id, at desc, id desc);
create index audit_of_actor on audit_event (tenant_id, actor_name, at desc, id desc);
create index audit_of_object on audit_event (tenant_id, object_id, at desc, id desc);
create index audit_unsealed on audit_event (tenant_id, id) where seq is null;

create table audit_seal (
  tenant_id uuid primary key,
  last_seq bigint not null,
  last_hash text not null
);

select platform.apply_tenant_policy('audit_event');
select platform.apply_tenant_policy('audit_seal');

create function platform.refuse_second_seal() returns trigger
language plpgsql as $$
begin
  raise exception 'entry % is sealed already', old.id using errcode = 'insufficient_privilege';
end
$$;

create trigger sealed_once
  before update of seq, prev_hash, hash on audit_event
  for each row when (old.seq is not null)
  execute function platform.refuse_second_seal();

do $$
declare
  service text := regexp_replace(current_database(), '^fl_', '');
  app text := service || '_app';
  seal text := service || '_seal';
begin
  execute format('grant select on audit_event, audit_seal to %I, %I', app, seal);
  execute format('grant insert (id, tenant_id, at, actor_id, actor_name, actor_ip, action, object_type,
    object_id, before, after, reason, trace_id) on audit_event to %I', app);
  execute format('grant update (seq, prev_hash, hash) on audit_event to %I', seal);
  execute format('grant insert, update on audit_seal to %I', seal);
  execute format('create policy seal_reads on audit_event for select to %I using (true)', seal);
  execute format('create policy seal_marks on audit_event for update to %I using (true)', seal);
  execute format('create policy seal_heads on audit_seal to %I using (true) with check (true)', seal);
end
$$;
