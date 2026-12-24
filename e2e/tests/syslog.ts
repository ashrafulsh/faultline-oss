import { createSocket } from 'node:dgram'

export function sendSyslog(line: string | Buffer) {
  const socket = createSocket('udp4')
  return new Promise<void>((resolve, reject) => {
    socket.send(line, 21131, '127.0.0.1', (failure) => {
      socket.close()
      if (failure) reject(failure)
      else resolve()
    })
  })
}
