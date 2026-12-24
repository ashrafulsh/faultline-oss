create table probe (
  id int primary key,
  tenant_id uuid not null
);

select platform.apply_tenant_policy('probe');

grant select, insert on probe to fault_app;
