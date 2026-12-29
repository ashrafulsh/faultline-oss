package dev.faultline.platform.tenancy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;

final class TenantTables {

  private static final ClassPathResource EXCEPTIONS =
      new ClassPathResource("/rls-exceptions.txt", TenantTables.class);
  private static final String POLICY =
      "(tenant_id = (NULLIF(current_setting('app.tenant_id'::text, true), ''::text))::uuid)";

  private final JdbcClient database;

  TenantTables(JdbcClient database) {
    this.database = database;
  }

  void requireProtection() {
    refuse(
        "this login passes by the policies",
        """
        select current_user
         where exists (select from pg_roles where rolname = current_user and (rolsuper or rolbypassrls))
            or exists (select from pg_class c
                        where c.relnamespace::regnamespace::text !~ '^(pg_|information_schema)'
                          and pg_has_role(c.relowner, 'usage'))
        """);
    refuse(
        "these tables show the rows of every tenant",
        """
        select format('%s.%s', n.nspname, c.relname)
          from pg_class c
          join pg_namespace n on n.oid = c.relnamespace
         where c.relkind in ('r', 'p', 'v', 'm', 'f')
           and n.nspname !~ '^(pg_|information_schema)'
           and exists (select from pg_attribute a
                        where a.attrelid = c.oid and a.attname = 'tenant_id' and not a.attisdropped)
           and c.relname <> all (:exceptions)
           and case
                 when c.relispartition then
                   not exists (select from aclexplode(c.relacl) g where g.grantee <> c.relowner)
                   and not exists (select from pg_attribute a, aclexplode(a.attacl) g
                                    where a.attrelid = c.oid and g.grantee <> c.relowner)
                 when c.relkind in ('r', 'p') then
                   c.relrowsecurity
                   and c.relforcerowsecurity
                   and (select array_agg(p.polpermissive and p.polcmd = '*'
                                         and pg_get_expr(p.polqual, p.polrelid) = :policy
                                         and pg_get_expr(p.polwithcheck, p.polrelid) = :policy)
                          from pg_policy p
                         where p.polrelid = c.oid
                           and exists (select from unnest(p.polroles) role
                                        where role = 0 or pg_has_role(role, 'usage'))) = '{t}'
                 when c.relkind = 'v' then 'security_invoker=true' = any (c.reloptions)
                 else not has_any_column_privilege(c.oid, 'select')
               end is not true
         order by 1
        """);
  }

  private void refuse(String reason, String query) {
    List<String> found =
        database
            .sql(query)
            .param("exceptions", exceptions())
            .param("policy", POLICY)
            .query(String.class)
            .list();
    if (!found.isEmpty()) {
      throw new IllegalStateException(reason + ": " + String.join(", ", found));
    }
  }

  static String[] exceptions() {
    try {
      return EXCEPTIONS
          .getContentAsString(StandardCharsets.UTF_8)
          .lines()
          .map(line -> line.substring(0, line.indexOf(' ')))
          .toArray(String[]::new);
    } catch (IOException missing) {
      throw new UncheckedIOException(missing);
    }
  }
}
