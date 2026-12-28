import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { once } from 'node:events'
import { connect } from 'node:tls'

export const SPEAKER = 'NR-ACC-010'
const TLS_PORT = 21_132
const NEW_KEY = ['-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:P-256', '-noenc']

export function sendSyslog(device: string, text: string) {
  execFileSync('../scripts/sim.sh', ['syslog', device, text])
}

function openssl(...options: string[]) {
  execFileSync('openssl', options, { stdio: 'pipe' })
}

export class Authority {
  private readonly folder: string

  constructor(folder: string, name: string) {
    this.folder = folder
    openssl('req', '-x509', ...NEW_KEY, '-days', '365', '-subj', `/CN=${name}`, '-keyout', this.path('authority.key'), '-out', this.path('authority.pem'))
  }

  get certificate() {
    return this.read('authority.pem')
  }

  signedFor(name: string) {
    openssl('req', ...NEW_KEY, '-subj', `/CN=${name}`, '-keyout', this.path('device.key'), '-out', this.path('device.csr'))
    const signer = ['-CA', this.path('authority.pem'), '-CAkey', this.path('authority.key')]
    openssl('x509', '-req', '-in', this.path('device.csr'), ...signer, '-days', '1', '-out', this.path('device.pem'))
    return { cert: this.read('device.pem'), key: this.read('device.key') }
  }

  private path(name: string) {
    return `${this.folder}/${name}`
  }

  private read(name: string) {
    return readFileSync(this.path(name), 'utf8')
  }
}

export async function sendOverTls(device: { cert: string; key: string }, line: string) {
  const ca = readFileSync(`${process.env['FAULTLINE_SECRETS_DIR'] ?? '../secrets'}/intake_syslog_certificate`, 'utf8')
  const socket = connect({ host: '127.0.0.1', port: TLS_PORT, servername: 'localhost', ca, ...device })
  await once(socket, 'secureConnect')
  socket.end(`${String(Buffer.byteLength(line))} ${line}`)
  await once(socket, 'close')
}
