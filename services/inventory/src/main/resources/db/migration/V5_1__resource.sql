create table resource (
  id uuid primary key,
  tenant_id uuid not null,
  kind text not null check (kind in ('REGION', 'SITE', 'RACK', 'POWER_UNIT', 'MANAGED_ELEMENT', 'CARD', 'PORT', 'INTERFACE', 'CELL', 'FIBRE', 'OPTICAL_PATH', 'TUNNEL')),
  role text check (role in ('CORE_ROUTER', 'AGG_ROUTER', 'ACCESS_ROUTER', 'GNODEB', 'OLT', 'ONT_SHELF')),
  name text collate "C" not null check (length(name) between 1 and 120),
  dn text collate "C" not null constraint resource_dn_length check (octet_length(dn) <= 2000),
  parent_id uuid check (parent_id <> id),
  site_id uuid,
  element_id uuid,
  lifecycle text not null check (lifecycle in ('planned', 'installed', 'pendingRemoval', 'removed')),
  vendor text check (length(vendor) <= 80),
  model text check (length(model) <= 80),
  serial text check (serial ~ '^[A-Za-z0-9-]{4,40}$'),
  mgmt_address inet,
  mgmt_port int check (mgmt_port between 1 and 65535),
  planned jsonb not null default '{}' check (jsonb_typeof(planned) = 'object'),
  observed jsonb check (jsonb_typeof(observed) = 'object'),
  observed_at timestamptz,
  version int not null,
  created_at timestamptz not null,
  updated_at timestamptz not null,
  removed_at timestamptz,
  tombstoned_at timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, parent_id) references resource (tenant_id, id),
  check ((kind = 'MANAGED_ELEMENT') = (role is not null)),
  check ((mgmt_address is null) = (mgmt_port is null)),
  check (mgmt_address is null or kind = 'MANAGED_ELEMENT'),
  check ((lifecycle = 'removed') = (removed_at is not null)),
  check ((parent_id is null) = (kind in ('REGION', 'FIBRE', 'OPTICAL_PATH', 'TUNNEL')))
);

create unique index resource_dn on resource (tenant_id, dn) where lifecycle <> 'removed';
create unique index resource_serial on resource (tenant_id, serial)
  where serial is not null and lifecycle <> 'removed';
create unique index resource_management on resource (tenant_id, mgmt_address, mgmt_port)
  where mgmt_address is not null and lifecycle <> 'removed';
create index resource_name on resource (tenant_id, name, id);
create index resource_kind on resource (tenant_id, kind, name, id);
create index resource_site on resource (tenant_id, site_id, name, id) where site_id is not null;
create index resource_parent on resource (tenant_id, parent_id, name, id) where parent_id is not null;
create index resource_gone on resource (tenant_id, removed_at)
  where removed_at is not null and tombstoned_at is null;

create table resource_history (
  resource_id uuid not null,
  tenant_id uuid not null,
  version int not null,
  valid_from timestamptz not null,
  valid_to timestamptz,
  snapshot jsonb not null,
  actor_id text,
  actor_name text,
  primary key (resource_id, version),
  foreign key (tenant_id, resource_id) references resource (tenant_id, id)
);

create index resource_history_time on resource_history (tenant_id, valid_from);
create index resource_history_resource on resource_history (tenant_id, resource_id);

create table resource_relation (
  id uuid primary key,
  tenant_id uuid not null,
  type text not null check (type in ('CONNECTS', 'DEPENDS_ON', 'CARRIED_BY', 'POWERED_BY')),
  from_id uuid not null,
  to_id uuid not null,
  attrs jsonb not null default '{}' check (jsonb_typeof(attrs) = 'object'),
  version int not null,
  created_at timestamptz not null,
  check (from_id <> to_id),
  unique (tenant_id, type, from_id, to_id),
  foreign key (tenant_id, from_id) references resource (tenant_id, id),
  foreign key (tenant_id, to_id) references resource (tenant_id, id)
);

create index resource_relation_from on resource_relation (tenant_id, from_id);
create index resource_relation_to on resource_relation (tenant_id, to_id);

create table relation_history (
  relation_id uuid not null,
  tenant_id uuid not null,
  version int not null,
  valid_from timestamptz not null,
  valid_to timestamptz,
  type text not null,
  from_id uuid not null,
  to_id uuid not null,
  attrs jsonb not null,
  actor_id text,
  actor_name text,
  primary key (relation_id, version)
);

create index relation_history_from on relation_history (tenant_id, from_id, relation_id);
create index relation_history_to on relation_history (tenant_id, to_id, relation_id);

create table resource_external_ref (
  tenant_id uuid not null,
  resource_id uuid not null,
  parent_element_id uuid,
  scheme text not null check (scheme in ('IF_INDEX', 'IF_NAME', 'CELL_LOCAL_ID', 'VES_NAME', 'ENGINE_ID', 'HOSTNAME')),
  value text collate "C" not null check (length(value) between 1 and 200),
  valid_from timestamptz not null,
  valid_to timestamptz,
  foreign key (tenant_id, resource_id) references resource (tenant_id, id),
  foreign key (tenant_id, parent_element_id) references resource (tenant_id, id)
);

create unique index resource_external_ref_open
  on resource_external_ref (tenant_id, scheme, value, parent_element_id) nulls not distinct
  where valid_to is null;
create index resource_external_ref_resource on resource_external_ref (tenant_id, resource_id);
create index resource_external_ref_element on resource_external_ref (tenant_id, parent_element_id)
  where parent_element_id is not null;

select platform.apply_tenant_policy('resource');
select platform.apply_tenant_policy('resource_history');
select platform.apply_tenant_policy('resource_relation');
select platform.apply_tenant_policy('relation_history');
select platform.apply_tenant_policy('resource_external_ref');

grant select, insert, update on resource to inventory_app;
grant select, insert, update (valid_to) on resource_history, relation_history to inventory_app;
grant select, insert, delete on resource_relation to inventory_app;
grant select, insert, update (valid_to) on resource_external_ref to inventory_app;
