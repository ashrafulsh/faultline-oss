select platform.apply_tenant_policy('slice_event');

alter table slice_event drop constraint slice_event_pkey, add primary key (tenant_id, id);

create index slice_event_newest_of_tenant on slice_event (tenant_id, received_at desc, id desc);

drop index slice_event_newest;
