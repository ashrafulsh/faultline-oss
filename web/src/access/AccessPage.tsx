import { matrix, type Permission, type Scope } from '../session/permissions'
import { DataTable, PageHeader, type Column } from '../ui'

interface Line {
  permission: Permission
  scopes: Partial<Record<string, Scope>>
}

const SCOPES: Record<Scope, string> = { tenant: 'Yes', own: 'Own only', 'four-eyes': 'Not own request', platform: 'Platform' }

const ROLES = {
  noc_operator: 'NOC operator',
  noc_supervisor: 'NOC supervisor',
  network_engineer: 'Network engineer',
  service_manager: 'Service manager',
  tenant_admin: 'Tenant admin',
  auditor: 'Auditor',
  nbi_client: 'API client',
  platform_admin: 'Platform admin',
}

const LINES: Line[] = Object.entries(matrix).map(([permission, scopes]) => ({ permission: permission as Permission, scopes }))

const COLUMNS: Column<Line>[] = [
  { name: 'permission', title: 'Permission', type: 'text', value: (line) => line.permission },
  ...Object.entries(ROLES).map(
    ([role, title]): Column<Line> => ({
      name: role,
      title,
      type: 'text',
      width: 128,
      value: ({ scopes }) => {
        const scope = scopes[role]
        return scope && SCOPES[scope]
      },
    }),
  ),
]

export function AccessPage() {
  return (
    <>
      <PageHeader title="Access">
        <p className="fl-muted fl-under-title">
          What each role may do. “Own only” means what is assigned to the person, “Not own request” means that somebody else asked for it. The list is part of the installation and cannot be changed here.
        </p>
      </PageHeader>
      <DataTable
        name="access"
        label="Permissions"
        answer={{ data: LINES, error: null, isPending: false, dataUpdatedAt: 0, refetch: () => undefined }}
        columns={COLUMNS}
        rowId={(line) => line.permission}
        empty={{ title: 'No permissions' }}
      />
    </>
  )
}
