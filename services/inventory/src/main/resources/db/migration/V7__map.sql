create table map_position (
  tenant_id uuid not null,
  region_id uuid not null,
  level text not null check (level in ('site', 'element')),
  node_id uuid not null,
  x int not null,
  y int not null,
  primary key (tenant_id, region_id, level, node_id),
  foreign key (tenant_id, region_id) references resource (tenant_id, id),
  foreign key (tenant_id, node_id) references resource (tenant_id, id)
);

create index map_position_node on map_position (tenant_id, node_id);

select platform.apply_tenant_policy('map_position');

grant select, insert on map_position to inventory_app;
