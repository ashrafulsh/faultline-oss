import { Button } from 'antd'
import { useRef } from 'react'

interface FilePickProps {
  label: string
  accept: string
  file: File | undefined
  nothing: string
  disabled?: boolean
  onPick: (file: File) => void
}

export function FilePick({ label, accept, file, nothing, disabled = false, onPick }: FilePickProps) {
  const field = useRef<HTMLInputElement>(null)
  return (
    <div className="fl-file">
      <input
        ref={field}
        type="file"
        aria-label={label}
        accept={accept}
        hidden
        onChange={(event) => {
          const picked = event.target.files?.[0]
          event.target.value = ''
          if (picked) onPick(picked)
        }}
      />
      <Button disabled={disabled} onClick={() => field.current?.click()}>
        {label}
      </Button>
      <span className={file ? 'fl-long-text' : 'fl-muted'}>{file ? file.name : nothing}</span>
    </div>
  )
}
