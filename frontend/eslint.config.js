import js from '@eslint/js'
import globals from 'globals'
import reactHooks from 'eslint-plugin-react-hooks'
import reactRefresh from 'eslint-plugin-react-refresh'
import tseslint from 'typescript-eslint'

// Flat configuration for ESLint 10 with typescript-eslint 8.
// All application TypeScript/TSX source under frontend/ is linted,
// including vite.config.ts. The only ignored path is dist/ because it
// holds generated build output, not source; no rule is disabled
// globally and no source file is excluded.
export default tseslint.config(
  { ignores: ['dist'] },
  {
    // Application source: React SPA code running in the browser.
    files: ['**/*.{ts,tsx}'],
    extends: [
      js.configs.recommended,
      ...tseslint.configs.recommended,
      reactHooks.configs.flat.recommended,
      reactRefresh.configs.vite,
    ],
    languageOptions: {
      ecmaVersion: 2020,
      globals: globals.browser,
    },
  },
  {
    // ESM build-tool configuration files at the frontend root
    // (eslint.config.js, postcss.config.js, tailwind.config.js).
    // No .js/.jsx application files exist under src/, so browser
    // globals are not applied here, and Node globals are not needed
    // because these files reference neither Node nor browser APIs.
    files: ['*.config.js'],
    extends: [js.configs.recommended],
    languageOptions: {
      ecmaVersion: 2022,
      sourceType: 'module',
    },
  },
)
