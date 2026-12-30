alter table loss_record
  drop constraint loss_record_reason_check,
  add constraint loss_record_reason_check check (reason in
    ('QUEUE_FULL', 'LANE_LIMIT', 'SOCKET_DROP', 'SPOOL_FULL', 'SPOOL_CORRUPT', 'REFUSED_BY_KAFKA', 'RESTART_GAP'));

create unique index loss_record_socket on loss_record (tenant_id, minute)
  where reason = 'SOCKET_DROP' and source_id is null;
