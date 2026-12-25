import { CheckOutlined, CopyOutlined } from '@ant-design/icons'
import { Button } from 'antd'
import { useEffect, useState } from 'react'

const HEAD = 8
const TAIL = 4
const READABLE = 20

function Shortened({ id }: { id: string }) {
  return (
    <>
      <span className="fl-id-head">{id.slice(0, HEAD)}</span>
      <span className="fl-id-middle">{id.slice(HEAD, -TAIL)}</span>
      {id.slice(-TAIL)}
    </>
  )
}

export function IdText({ id, whole = false }: { id: string; whole?: boolean }) {
  const [answer, setAnswer] = useState<'copied' | 'refused'>()
  useEffect(() => {
    if (answer !== 'copied') return
    const timer = setTimeout(() => {
      setAnswer(undefined)
    }, 2000)
    return () => {
      clearTimeout(timer)
    }
  }, [answer])

  async function copy() {
    try {
      await navigator.clipboard.writeText(id)
      setAnswer('copied')
    } catch {
      setAnswer('refused')
    }
  }

  return (
    <span className="fl-id">
      <span className="fl-figures" title={id}>
        {whole || answer === 'refused' || id.length <= READABLE ? id : <Shortened id={id} />}
      </span>
      <Button
        type="text"
        size="small"
        aria-label={`Copy ${id}`}
        icon={answer === 'copied' ? <CheckOutlined aria-hidden /> : <CopyOutlined aria-hidden />}
        onClick={() => void copy()}
      />
      <span role="status" className="fl-unseen">
        {answer === 'copied' ? 'Copied' : answer === 'refused' ? 'The browser does not allow copying. Mark the text instead.' : ''}
      </span>
    </span>
  )
}
