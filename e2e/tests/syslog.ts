import { execFileSync } from 'node:child_process'

export const SPEAKER = 'NR-ACC-010'

export function sendSyslog(device: string, text: string) {
  execFileSync('../scripts/sim.sh', ['syslog', device, text])
}
