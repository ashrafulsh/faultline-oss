create table service (
  id uuid primary key,
  tenant_id uuid not null,
  name text collate "C" not null check (length(name) between 1 and 120),
  code text collate "C" not null check (code ~ '^[A-Z0-9][A-Z0-9-]{2,39}$'),
  kind text not null check (kind in ('CUSTOMER', 'RESOURCE_FACING')),
  criticality text not null check (criticality in ('emergency', 'high', 'normal')),
  state text not null check (state in ('designed', 'active', 'suspended', 'terminated')),
  customer_ref text check (length(customer_ref) between 1 and 120),
  version int not null,
  created_at timestamptz not null,
  updated_at timestamptz not null,
  unique (tenant_id, id),
  constraint service_code unique (tenant_id, code)
);

create index service_name on service (tenant_id, name, id);

create table service_history (
  service_id uuid not null,
  tenant_id uuid not null,
  version int not null,
  valid_from timestamptz not null,
  valid_to timestamptz,
  snapshot jsonb not null,
  actor_id text,
  actor_name text,
  primary key (service_id, version)
);

create index service_history_service on service_history (tenant_id, service_id);

create table redundancy_group (
  id uuid primary key,
  tenant_id uuid not null,
  service_id uuid not null,
  name text not null check (length(name) between 1 and 80),
  min_up int not null check (min_up >= 1),
  unique (tenant_id, id),
  unique (tenant_id, service_id, name),
  foreign key (tenant_id, service_id) references service (tenant_id, id) on delete cascade
);

create table service_dependency (
  id uuid primary key,
  tenant_id uuid not null,
  group_id uuid not null,
  provider_resource uuid,
  provider_service uuid,
  check (num_nonnulls(provider_resource, provider_service) = 1),
  unique (tenant_id, group_id, provider_resource),
  unique (tenant_id, group_id, provider_service),
  foreign key (tenant_id, group_id) references redundancy_group (tenant_id, id) on delete cascade,
  foreign key (tenant_id, provider_resource) references resource (tenant_id, id),
  foreign key (tenant_id, provider_service) references service (tenant_id, id)
);

create index service_dependency_resource on service_dependency (tenant_id, provider_resource)
  where provider_resource is not null;
create index service_dependency_service on service_dependency (tenant_id, provider_service)
  where provider_service is not null;

create table topology_version (
  tenant_id uuid primary key,
  version bigint not null
);

alter table resource_relation add constraint relation_group
  check (type <> 'DEPENDS_ON' or attrs ?& array['groupId', 'group', 'minUp']);

create function group_has_enough_members() returns trigger
language plpgsql set search_path = public, pg_temp as $$
declare
  wanted uuid := case tg_table_name when 'redundancy_group' then to_jsonb(new) ->> 'id'
                      else to_jsonb(old) ->> 'group_id' end;
begin
  if exists (
    select 1 from redundancy_group g
     where g.id = wanted
       and g.min_up > (select count(*) from service_dependency d where d.group_id = g.id)) then
    raise exception 'a redundancy group needs more members than it has'
      using errcode = 'check_violation';
  end if;
  return null;
end
$$;

create constraint trigger redundancy_group_size after insert or update on redundancy_group
  deferrable initially deferred for each row execute function group_has_enough_members();
create constraint trigger service_dependency_size after update or delete on service_dependency
  deferrable initially deferred for each row execute function group_has_enough_members();

create view v_edge with (security_invoker = true) as
select tenant_id, id as dependent, parent_id as provider, 'CONTAINED_IN' as reason,
       null::uuid as group_id, 1 as min_up
  from resource
 where kind <> 'SITE' and lifecycle <> 'removed'
   and parent_id is not null and parent_id is distinct from site_id
union all
select tenant_id, from_id, to_id, type,
       case type when 'POWERED_BY' then from_id else (attrs ->> 'groupId')::uuid end,
       coalesce((attrs ->> 'minUp')::int, 1)
  from resource_relation
 where type in ('DEPENDS_ON', 'CARRIED_BY', 'POWERED_BY')
union all
select r.tenant_id, r.to_id, r.from_id, 'CONNECTS', null::uuid, 1
  from resource_relation r
  join resource f on f.id = r.from_id and f.kind = 'FIBRE'
 where r.type = 'CONNECTS'
union all
select d.tenant_id, g.service_id, d.provider_resource, 'DEPENDS_ON', g.id, g.min_up
  from service_dependency d
  join redundancy_group g on g.id = d.group_id
 where d.provider_resource is not null
union all
select d.tenant_id, g.service_id, d.provider_service, 'DEPENDS_ON', g.id, g.min_up
  from service_dependency d
  join redundancy_group g on g.id = d.group_id
 where d.provider_service is not null;

select platform.apply_tenant_policy('service');
select platform.apply_tenant_policy('service_history');
select platform.apply_tenant_policy('redundancy_group');
select platform.apply_tenant_policy('service_dependency');
select platform.apply_tenant_policy('topology_version');

grant select, insert, update, delete on service to inventory_app;
grant select, insert, update (valid_to) on service_history to inventory_app;
grant select, insert, delete on redundancy_group, service_dependency to inventory_app;
grant select, insert, update on topology_version to inventory_app;
grant select on v_edge to inventory_app;
