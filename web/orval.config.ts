import { defineConfig } from 'orval';

// D-51: Orval generates the fetch client and TanStack Query hooks from the committed contract
// (API.md §C3). The output is not committed (web/.gitignore); `pnpm api:generate` regenerates it
// and is a no-op until contracts/openapi.yaml exists (slice 7.1).
export default defineConfig({
  weddingflow: {
    input: {
      target: '../contracts/openapi.yaml',
    },
    output: {
      mode: 'tags-split',
      target: 'src/api/generated/endpoints',
      schemas: 'src/api/generated/model',
      client: 'react-query',
      httpClient: 'fetch',
      clean: true,
      // Lets Orval read the installed @tanstack/react-query version (v5 hooks).
      packageJson: './package.json',
      override: {
        // Every generated call goes through the shared fetch wrapper: same-origin credentials,
        // the CSRF header, RFC 9457 parsing, the D-36 retry and the 401 hook.
        mutator: {
          path: 'src/api/http/fetcher.ts',
          name: 'apiFetch',
        },
        fetch: {
          // The mutator returns the parsed body; errors are thrown as ApiProblemError.
          includeHttpResponseReturnType: false,
        },
      },
    },
  },
});
