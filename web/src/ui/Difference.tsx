type State = Record<string, unknown> | null

const NOTHING = '–'

function shown(state: State, name: string) {
  const value = state?.[name]
  if (value === undefined || value === null) return NOTHING
  return typeof value === 'string' ? value : JSON.stringify(value)
}

export function Difference({ before, after }: { before: State; after: State }) {
  const names = [...new Set([...Object.keys(before ?? {}), ...Object.keys(after ?? {})])]
  return (
    <table className="fl-difference">
      <thead>
        <tr>
          <th scope="col">Field</th>
          <th scope="col">Before</th>
          <th scope="col">After</th>
        </tr>
      </thead>
      <tbody>
        {names.map((name) => {
          const [old, now] = [shown(before, name), shown(after, name)]
          return (
            <tr key={name} className={old === now ? undefined : 'fl-changed'}>
              <th scope="row">{name}</th>
              <td>{old}</td>
              <td>{now}</td>
            </tr>
          )
        })}
      </tbody>
    </table>
  )
}
