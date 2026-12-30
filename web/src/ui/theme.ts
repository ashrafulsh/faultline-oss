import { theme, type ThemeConfig } from 'antd'

export type Look = 'dark' | 'light'

const dark = {
  canvas: '#1C2329',
  surface: '#262F36',
  ink: '#E8EDF0',
  muted: '#A9B5BD',
  line: '#323D46',
  edge: '#788791',
  primary: '#8FBEE0',
  primaryStrong: '#B5D7EF',
  primarySoft: '#4F7FA6',
  primaryTint: '#2C3E4B',
  onStrong: '#1C2329',
  good: '#7CC49A',
  warn: '#E8B04A',
  danger: '#FF8A7A',
  dangerStrong: '#FFAEA2',
  shade: 'rgb(0 0 0 / 0.5)',
}

type Colors = Record<keyof typeof dark, string>
type ColorName = keyof Colors

const light: Colors = {
  canvas: '#F2F5F7',
  surface: '#FFFFFF',
  ink: '#1C2329',
  muted: '#54626C',
  line: '#D5DCE1',
  edge: '#75848E',
  primary: '#1F5F8B',
  primaryStrong: '#164766',
  primarySoft: '#5A8FB5',
  primaryTint: '#E1ECF4',
  onStrong: '#FFFFFF',
  good: '#1F6B45',
  warn: '#8A5200',
  danger: '#B3261E',
  dangerStrong: '#8C1C16',
  shade: 'rgb(28 35 41 / 0.2)',
}

export const color: Record<Look, Colors> = { dark, light }

export const TEXT_ON_GROUND: [text: ColorName, ground: ColorName][] = [
  ...(['ink', 'muted', 'primary', 'primaryStrong', 'good', 'warn', 'danger'] as const).flatMap((text) =>
    (['canvas', 'surface', 'primaryTint'] as const).map((ground): [ColorName, ColorName] => [text, ground]),
  ),
  ...(['primary', 'primaryStrong', 'danger', 'dangerStrong', 'muted'] as const).map((ground): [ColorName, ColorName] => ['onStrong', ground]),
]

const text = { small: 13, base: 14, lead: 16, title: 20, figure: 28 }
const space = { 1: 4, 2: 8, 3: 12, 4: 16, 5: 24, 6: 40 }
const layer = { rail: 10, skip: 1100 }
const REST = "'Noto Sans Arabic', 'Noto Sans Thai', sans-serif"
const SANS = `Barlow, 'Barlow stand-in', ${REST}`
const DENSE = `'Barlow Semi Condensed', 'Barlow Semi Condensed stand-in', ${REST}`

export const onMap = { font: SANS.replaceAll("'", '"'), part: 14, named: 13, hiddenBelow: 9, never: 0 }

function kebab(name: string) {
  return name.replace(/[A-Z]/g, (letter) => `-${letter.toLowerCase()}`)
}

function colorsOf(look: Look) {
  return [`color-scheme:${look}`, ...Object.entries(color[look]).map(([name, value]) => `--fl-${kebab(name)}:${value}`)].join(';')
}

export const themeVariables = [
  `:root{${[
    ...Object.entries(text).map(([name, value]) => `--fl-text-${name}:${String(value)}px`),
    ...Object.entries(space).map(([name, value]) => `--fl-space-${name}:${String(value)}px`),
    ...Object.entries(layer).map(([name, value]) => `--fl-layer-${name}:${String(value)}`),
    `--fl-sans:${SANS}`,
    `--fl-dense:${DENSE}`,
    colorsOf('dark'),
  ].join(';')}}`,
  `:root[data-look=light]{${colorsOf('light')}}`,
].join('')

export function antTheme(look: Look, motion: boolean): ThemeConfig {
  const own = color[look]
  const strong = { colorPrimary: own.primary, colorInfo: own.primary, colorLink: own.primary, colorSuccess: own.good, colorWarning: own.warn, colorError: own.danger }
  const float = `0 8px 24px ${own.shade}`
  return {
    algorithm: [look === 'dark' ? theme.darkAlgorithm : theme.defaultAlgorithm, (_seed, derived = theme.defaultAlgorithm(theme.defaultSeed)) => ({ ...derived, ...strong })],
    token: {
      ...strong,
      motion,
      motionDurationFast: '0.1s',
      motionDurationMid: '0.15s',
      motionDurationSlow: '0.2s',
      fontFamily: SANS,
      fontSize: text.base,
      fontSizeSM: text.small,
      fontSizeLG: text.lead,
      fontSizeXL: text.title,
      fontWeightStrong: 600,
      borderRadius: 4,
      borderRadiusSM: 4,
      borderRadiusLG: 8,
      boxShadow: float,
      boxShadowSecondary: float,
      colorPrimaryHover: own.primaryStrong,
      colorPrimaryActive: own.primaryStrong,
      colorPrimaryBg: own.primaryTint,
      colorPrimaryBgHover: own.primaryTint,
      colorLinkHover: own.primaryStrong,
      colorLinkActive: own.primaryStrong,
      colorErrorHover: own.dangerStrong,
      colorErrorActive: own.dangerStrong,
      colorErrorText: own.danger,
      colorText: own.ink,
      colorTextHeading: own.ink,
      colorTextSecondary: own.muted,
      colorTextTertiary: own.muted,
      colorTextDescription: own.muted,
      colorTextPlaceholder: own.muted,
      colorIcon: own.muted,
      colorIconHover: own.ink,
      colorBgLayout: own.canvas,
      colorBgContainer: own.surface,
      colorBgElevated: own.surface,
      colorBorder: own.edge,
      colorBorderSecondary: own.line,
      colorSplit: own.line,
    },
    components: {
      Button: {
        fontWeight: 600,
        primaryShadow: 'none',
        defaultShadow: 'none',
        dangerShadow: 'none',
        primaryColor: own.onStrong,
        dangerColor: own.onStrong,
      },
      Checkbox: { colorWhite: own.onStrong },
      Form: { itemMarginBottom: 32 },
      Input: { activeShadow: 'none' },
      Select: { activeOutlineColor: own.line, optionSelectedBg: own.primaryTint },
      Skeleton: { gradientFromColor: own.surface, gradientToColor: own.line },
      Switch: { colorTextLightSolid: own.onStrong, colorTextQuaternary: own.muted },
      Tooltip: { colorBgSpotlight: own.ink, colorTextLightSolid: own.canvas },
      Table: {
        borderColor: own.line,
        colorBgContainer: own.canvas,
        headerBg: own.canvas,
        headerColor: own.muted,
        headerBorderRadius: 0,
        headerSplitColor: 'transparent',
        headerSortActiveBg: own.canvas,
        headerSortHoverBg: own.surface,
        bodySortBg: own.canvas,
        rowHoverBg: own.surface,
        rowSelectedBg: own.primaryTint,
        rowSelectedHoverBg: own.primaryTint,
        cellPaddingBlockSM: 5,
        cellPaddingInlineSM: space[3],
      },
    },
  }
}
