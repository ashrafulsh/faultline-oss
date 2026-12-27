import { defineConfig } from 'orval'

function client(service: string) {
  return {
    input: `../contracts/openapi/${service}.yaml`,
    output: {
      target: `target/generated/${service}.ts`,
      client: 'react-query' as const,
      httpClient: 'fetch' as const,
      override: {
        mutator: { path: 'src/api/request.ts', name: 'request' },
        fetch: { includeHttpResponseReturnType: false },
      },
    },
  }
}

export default defineConfig({ audit: client('audit'), fault: client('fault'), intake: client('intake'), inventory: client('inventory') })
