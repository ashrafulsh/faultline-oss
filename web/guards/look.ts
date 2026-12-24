import { globSync, readFileSync } from 'node:fs'
import { join } from 'node:path'

const COLOURED = '[\\w-]*(?:color|background|border|outline|fill|stroke|shadow)[\\w-]*'
const NAMES = [
  'aliceblue|antiquewhite|aqua|aquamarine|azure|beige|bisque|black|blanchedalmond|blue|blueviolet|brown|burlywood|cadetblue|chartreuse|chocolate|coral',
  'cornflowerblue|cornsilk|crimson|cyan|darkblue|darkcyan|darkgoldenrod|darkgr[ae]y|darkgreen|darkkhaki|darkmagenta|darkolivegreen|darkorange|darkorchid',
  'darkred|darksalmon|darkseagreen|darkslateblue|darkslategr[ae]y|darkturquoise|darkviolet|deeppink|deepskyblue|dimgr[ae]y|dodgerblue|firebrick',
  'floralwhite|forestgreen|fuchsia|gainsboro|ghostwhite|gold|goldenrod|gr[ae]y|green|greenyellow|honeydew|hotpink|indianred|indigo|ivory|khaki|lavender',
  'lavenderblush|lawngreen|lemonchiffon|lightblue|lightcoral|lightcyan|lightgoldenrodyellow|lightgr[ae]y|lightgreen|lightpink|lightsalmon|lightseagreen',
  'lightskyblue|lightslategr[ae]y|lightsteelblue|lightyellow|lime|limegreen|linen|magenta|maroon|mediumaquamarine|mediumblue|mediumorchid|mediumpurple',
  'mediumseagreen|mediumslateblue|mediumspringgreen|mediumturquoise|mediumvioletred|midnightblue|mintcream|mistyrose|moccasin|navajowhite|navy|oldlace',
  'olive|olivedrab|orange|orangered|orchid|palegoldenrod|palegreen|paleturquoise|palevioletred|papayawhip|peachpuff|peru|pink|plum|powderblue|purple',
  'rebeccapurple|red|rosybrown|royalblue|saddlebrown|salmon|sandybrown|seagreen|seashell|sienna|silver|skyblue|slateblue|slategr[ae]y|snow|springgreen',
  'steelblue|tan|teal|thistle|tomato|turquoise|violet|wheat|white|whitesmoke|yellow|yellowgreen',
].join('|')

const LOOK = [
  /#(?:[0-9a-f]{8}|[0-9a-f]{6}|[0-9a-f]{3,4})\b/i,
  /gradient\(/i,
  /\b(?:rgba?|hsla?|oklch|oklab|hwb|lab|lch|color-mix)\(/i,
  /\b(?:font|font-?size|z-?index)['"]?\s*[:=][^;,]*?(?<![\w\-[])-?\.?\d/i,
  new RegExp(`\\b${COLOURED}['"]?\\s*[:=][^;,]*\\b(?:${NAMES})\\b`, 'i'),
]

export function looksOutsideTheTheme(text: string) {
  return text.split('\n').flatMap((line, index) => (LOOK.some((look) => look.test(line)) ? [`${String(index + 1)}: ${line.trim()}`] : []))
}

export function findLooks(folder: string) {
  return globSync(join(folder, '**', '*.{ts,tsx,css}'))
    .filter((file) => !file.endsWith('/ui/theme.ts') && !file.includes('/generated/'))
    .flatMap((file) => looksOutsideTheTheme(readFileSync(file, 'utf8')).map((line) => `${file}:${line}`))
}
