create table probe_effect (
  id bigint generated always as identity primary key,
  tenant_id uuid not null,
  consumer text not null,
  message_id uuid not null,
  msg_key text not null,
  number int not null
);

create index probe_effect_key on probe_effect (tenant_id, consumer, msg_key, id);

select platform.apply_tenant_policy('probe_effect');

grant select, insert on probe_effect to fault_app;
