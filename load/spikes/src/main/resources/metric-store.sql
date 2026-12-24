create role spike_app login password '${APP_PASSWORD}' nosuperuser nobypassrls;

create table metric_sample (
  tenant_id uuid not null,
  series_id bigint not null,
  ts timestamptz not null,
  value double precision,
  quality smallint not null,
  rev int not null
) partition by range (ts);

do $$
begin
  for day in 0..13 loop
    execute format(
      'create table metric_sample_%s partition of metric_sample for values from (%L) to (%L)',
      to_char(date '2027-01-01' + day, 'YYYYMMDD'),
      timestamptz '2027-01-01 00:00:00+00' + day * interval '1 day',
      timestamptz '2027-01-02 00:00:00+00' + day * interval '1 day');
  end loop;
end
$$;

insert into metric_sample
select '11111111-1111-7111-8111-111111111111', series, timestamptz '2027-01-01 18:00:00+00' + period * interval '15 minutes', series % 1000, 0, 0
  from generate_series(0, 287) period, generate_series(1, 70000) series;

alter table metric_sample add primary key (series_id, ts);
alter table metric_sample enable row level security;
alter table metric_sample force row level security;

create policy one_tenant on metric_sample
  using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
  with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

grant select, insert, update on metric_sample to spike_app;
