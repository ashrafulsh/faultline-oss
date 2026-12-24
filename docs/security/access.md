# Access

Who may see which rows, and how the product makes sure.

## One database, many operators
Each network operator is a tenant. Its rows stand in the same tables as those of the others, and Postgres decides which rows a statement may touch.

- Every table with a `tenant_id` column has row level security, forced, with one policy: the row's tenant must be the tenant of the transaction. The migration calls `platform.apply_tenant_policy('<table>')`.
- `TenantTransactionManager` tells Postgres the tenant when a transaction begins, and Postgres forgets it when the transaction ends. A pooled connection never carries the tenant of the last user.
- Without a tenant a statement sees no row and can write none. This is also what happens to a statement outside a transaction, so every class that uses the database is `@Transactional`; a test of the architecture refuses one that is not.
- A transaction keeps the tenant it began with. `TenantContext` refuses to name another one until it ends.
- The login of a service owns no table and cannot pass by the policies.

## A new table
1. Give it `tenant_id uuid not null` and call `platform.apply_tenant_policy` in the same migration.
2. Start indexes with `tenant_id`.
3. Write a row of it in `TenantIsolationIT` of the service. The test finds the tables in the catalogue of the database: a table without a row, without the policy or with a second way in fails.

A service that finds an open table does not start and names it. Open means: no forced policy, a second policy for this login, a view with the rights of its owner, or a materialized view that this login may read. A service whose own login passes by the policies does not start either. Tables that are open on purpose stand in `contracts/rls-exceptions.txt` with the reason. Shared migrations stand in `platform/src/main/resources/db/platform` and share the numbers of the service: 1.1 now, 3 and 4 later. A service starts its own tables at 5.

Partitions have no policy of their own; they are safe because nobody but the owner has a right on them, and the start checks that too.

## Where the tenant comes from
| Entry | Tenant |
|---|---|
| Record from Kafka | the tenant in the message; a tenant that `tenant_ref` does not know is refused and logged |
| Page and API | one fixed tenant until the login exists |

`tenant_ref` is the list of tenants that each service keeps for itself.
