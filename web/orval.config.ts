import { defineConfig } from 'orval'

export default defineConfig({
  fault: {
    input: '../contracts/openapi/fault.yaml',
    output: {
      target: 'target/generated/fault.ts',
      client: 'react-query',
      httpClient: 'fetch',
      clean: true,
      override: {
        mutator: { path: 'src/api/request.ts', name: 'request' },
        fetch: { includeHttpResponseReturnType: false },
      },
    },
  },
})
