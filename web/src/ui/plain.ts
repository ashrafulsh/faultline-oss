const HIDDEN = /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\uFFFD]/gu
const PICTURES = 0x2400
const LAST_WITH_PICTURE = 0x1f
const HEX = 16

export function plain(text: string) {
  return text.replaceAll(HIDDEN, (hidden) => {
    const code = hidden.codePointAt(0) ?? 0
    return code <= LAST_WITH_PICTURE ? String.fromCodePoint(PICTURES + code) : `<U+${code.toString(HEX).toUpperCase().padStart(4, '0')}>`
  })
}
