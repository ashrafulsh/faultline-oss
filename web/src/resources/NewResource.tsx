import { useState } from 'react'
import { createResource, type ElementRole, type NewResource as Wanted, type Resource, type ResourceKind } from '../../target/generated/inventory'
import { Button, Choice, FormField, FormPage, PageHeader, useAddress } from '../ui'
import { useChanged, useSendOnce } from './network'
import { PlannedFields } from './PlannedFields'
import { agentOf, writtenOf, type Typed } from './values'
import { choices, kindsIn, ROLES } from './words'

interface Form extends Typed {
  kind: ResourceKind
  role?: ElementRole
}

function wantedOf(form: Form, place: Resource | undefined): Wanted {
  const isElement = form.kind === 'MANAGED_ELEMENT'
  const { name, ...words } = writtenOf(form)
  const optional = { ...words, parentId: place?.id, role: isElement ? form.role : undefined, management: isElement ? agentOf(form) : undefined }
  return { kind: form.kind, name, ...Object.fromEntries(Object.entries(optional).filter(([, value]) => value)) }
}

function Fields({ place, onMade }: { place: Resource | undefined; onMade: (made: Resource) => void }) {
  const kinds = kindsIn(place)
  const [kind, setKind] = useState(kinds[0]?.value)
  const changed = useChanged()
  const create = useSendOnce((wanted: Wanted, headers) => createResource(wanted, { headers }), JSON.stringify)
  const isElement = kind === 'MANAGED_ELEMENT'
  return (
    <FormPage<Form>
      submit="Add resource"
      saved="Resource added."
      initial={{ kind: kind as ResourceKind }}
      onSave={async (form) => {
        const made = await create.mutateAsync(wantedOf(form, place))
        await changed()
        onMade(made)
      }}
    >
      <FormField name="kind" label="Kind">
        <Choice options={kinds} onChange={setKind} />
      </FormField>
      {isElement ? (
        <FormField name="role" label="Role" check={(value) => (value ? undefined : 'Choose what the element does.')}>
          <Choice options={choices(ROLES)} />
        </FormField>
      ) : null}
      <PlannedFields isElement={isElement} />
    </FormPage>
  )
}

export function NewResource({ place }: { place: Resource | undefined }) {
  const { change } = useAddress()
  const leave = (open?: string) => {
    change({ new: undefined, open })
  }
  const back = (
    <Button
      onClick={() => {
        leave()
      }}
    >
      Show the list
    </Button>
  )
  return (
    <>
      <PageHeader title={place ? `Add to ${place.name}` : 'Add resource'} action={back}>
        <p className="fl-muted fl-under-title">It begins as planned. Its place in the network is {place ? place.dn : 'at the top, beside the regions'}.</p>
      </PageHeader>
      <section aria-label="Resource">
        <Fields
          place={place}
          onMade={({ id }) => {
            leave(id)
          }}
        />
      </section>
    </>
  )
}
