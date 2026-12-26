create function walk_graph(start uuid, towards text, depth int, most int)
  returns table (id uuid, level int)
  language plpgsql stable set plan_cache_mode = force_custom_plan as $$
declare
  reached uuid[] := array[start];
  seen uuid[] := '{}';
begin
  for step in 1 .. depth + 1 loop
    if towards = 'UPSTREAM' then
      select array_agg(distinct e.provider) into reached
        from v_edge e where e.dependent = any(reached) and e.provider <> all(seen);
    else
      select array_agg(distinct e.dependent) into reached
        from v_edge e where e.provider = any(reached) and e.dependent <> all(seen);
    end if;
    exit when reached is null;
    seen := seen || reached;
    return query select unnest(reached), step;
    exit when cardinality(seen) > most;
  end loop;
end
$$;
