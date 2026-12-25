import { AmountInput, FormField, Input } from '../ui'
import { addressFault, nameFault, portFault, serialFault, wordsFault } from './values'

export function PlannedFields({ isElement }: { isElement: boolean }) {
  return (
    <>
      <FormField name="name" label="Name" check={nameFault}>
        <Input autoCapitalize="none" spellCheck={false} />
      </FormField>
      <FormField name="vendor" label="Vendor" check={wordsFault}>
        <Input />
      </FormField>
      <FormField name="model" label="Model" check={wordsFault}>
        <Input />
      </FormField>
      <FormField name="serial" label="Serial number" check={serialFault}>
        <Input autoCapitalize="none" spellCheck={false} />
      </FormField>
      {isElement ? (
        <>
          <FormField name={['management', 'address']} label="Management address" help="Where its SNMP agent answers." check={addressFault}>
            <Input autoCapitalize="none" spellCheck={false} />
          </FormField>
          <FormField name={['management', 'port']} label="Management port" help="Normally 161." check={portFault}>
            <AmountInput />
          </FormField>
        </>
      ) : null}
    </>
  )
}
