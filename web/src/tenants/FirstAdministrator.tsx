import { IdText } from '../ui'

export function FirstAdministrator({ slug }: { slug: string }) {
  return (
    <>
      <p>Its first administrator is made on the computer that runs Faultline, with this command:</p>
      <p>
        <IdText id={`scripts/people.py admin ${slug}`} whole />
      </p>
    </>
  )
}
