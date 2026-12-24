import type { Column, Filter, StateMap } from '../ui'

export interface Alarm {
  id: string
  state: string
  problem: string
  resource: string
  site: string
  raised: string
  repeats: number
  load: number | null
}

export const RAISED_AT = '2027-01-14T02:47:09.318Z'

export const ALARM_STATES: StateMap = {
  active: { word: 'active', tone: 'danger' },
  acknowledged: { word: 'acknowledged', tone: 'waiting' },
  suppressed: { word: 'in planned work', tone: 'quiet' },
  flapping: { word: 'flapping', tone: 'warn' },
  cleared: { word: 'cleared', tone: 'good' },
}

function alarm(serial: number, state: string, problem: string, resource: string, site: string, repeats: number, load: number | null = null): Alarm {
  return {
    id: `AL-${String(serial).padStart(6, '0')}`,
    state,
    problem,
    resource,
    site,
    raised: new Date(Date.parse(RAISED_AT) - serial * 97_403).toISOString(),
    repeats,
    load,
  }
}

export const ALARMS: Alarm[] = [
  alarm(1, 'active', 'Link down on port 1/1/7', 'dst-core-02', 'Dunmore exchange', 1204, 0),
  alarm(2, 'acknowledged', 'BGP session to 203.0.113.14 is idle', 'edge-kvl-01', 'Kverva landing', 99_999_999_999_999, 71.4),
  alarm(3, 'flapping', 'انقطاع التيار عن وحدة التغذية', 'rtr-amm-04', 'عمّان الغربية', 88_888, 11.11),
  alarm(4, 'suppressed', 'พัดลมระบายความร้อนหยุดทำงาน', 'olt-bkk-11', 'บางนา', 11_111, 88.88),
  alarm(5, 'active', `Interface${'GigabitEthernet'.repeat(13)}`, 'agg-osl-03', 'A site with a very long name that no column can hold in one line', 3, null),
  alarm(6, 'cleared', '<img src=x onerror=alert(1)>', 'sw-lab-01', 'Test bench', -0, -0),
  alarm(7, 'SOMETHING_NEW', 'Optical power low on port 2/1/3', 'dwdm-trs-06', 'Tromsøya', -12, -27.35),
]

const PROBLEMS = [
  ['Link down on port 1/1/7', 'dst-core-02', 'Dunmore exchange'],
  ['Optical power low on port 2/1/3', 'dwdm-trs-06', 'Tromsøya'],
  ['BGP session to 203.0.113.14 is idle', 'edge-kvl-01', 'Kverva landing'],
  ['Power supply B has no input', 'agg-osl-03', 'Ekeberg hall'],
  ['No answer to polling for 3 minutes', 'olt-hbg-19', 'Halberg tower'],
  ['Fan tray 2 failed', 'dst-core-01', 'Dunmore exchange'],
  ['Processor above 90% for 10 minutes', 'fw-kvl-02', 'Kverva landing'],
  ['Battery on discharge, 41 minutes left', 'site-hbg-ups', 'Halberg tower'],
] as const
const TURNS = ['active', 'active', 'acknowledged', 'active', 'flapping', 'acknowledged', 'active', 'suppressed', 'active', 'cleared', 'active'] as const

export const MANY_ALARMS: Alarm[] = Array.from({ length: 10_000 }, (_, serial) => {
  const [problem, resource, site] = PROBLEMS[(serial * 5 + Math.floor(serial / 8)) % PROBLEMS.length] ?? PROBLEMS[0]
  const spread = (serial * 48_271) % 997
  return alarm(serial + 4001, TURNS[serial % TURNS.length] ?? 'active', problem, resource, site, spread % 9 === 4 ? spread * 3 : 1 + (spread % 14), (spread % 1000) / 10)
})

const STATE: Column<Alarm> = { name: 'state', title: 'State', type: 'state', width: 160, value: (row) => row.state, states: ALARM_STATES }
const PROBLEM: Column<Alarm> = { name: 'problem', title: 'Problem', type: 'text', value: (row) => row.problem }
const RESOURCE: Column<Alarm> = { name: 'resource', title: 'Resource', type: 'text', width: 150, value: (row) => row.resource, sortable: true }
const SITE: Column<Alarm> = { name: 'site', title: 'Site', type: 'text', width: 190, value: (row) => row.site, optional: true }
const RAISED: Column<Alarm> = { name: 'raised', title: 'Raised', type: 'time', value: (row) => row.raised, sortable: true }
const REPEATS: Column<Alarm> = { name: 'repeats', title: 'Repeats', type: 'amount', value: (row) => row.repeats, sortable: true }
const LOAD: Column<Alarm> = { name: 'load', title: 'Load', type: 'amount', unit: '%', value: (row) => row.load, optional: true }
const NUMBER: Column<Alarm> = { name: 'id', title: 'Alarm', type: 'id', width: 140, value: (row) => row.id, optional: true }
const SERVICE: Column<Alarm> = { name: 'service', title: 'Service', type: 'text', width: 260, value: (row) => `Backhaul ${row.site}`, optional: true }

export const ALARM_COLUMNS: Column<Alarm>[] = [STATE, PROBLEM, RESOURCE, SITE, RAISED, REPEATS]

export const WIDE_COLUMNS: Column<Alarm>[] = [NUMBER, ...ALARM_COLUMNS, LOAD, SERVICE]

export const ALARM_FILTERS: Filter[] = [
  { type: 'search', name: 'q', label: 'Problem or resource' },
  { type: 'choice', name: 'state', label: 'State', options: Object.entries(ALARM_STATES).map(([value, { word }]) => ({ value, label: word })) },
]
