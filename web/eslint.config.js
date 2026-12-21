// @ts-check
import js from '@eslint/js';
import reactHooks from 'eslint-plugin-react-hooks';
import globals from 'globals';
import tseslint from 'typescript-eslint';

// Physical-direction Tailwind classes break RTL (ACCESSIBILITY_AND_I18N §3.2): use ms/me/ps/pe,
// start/end, text-start/text-end, border-s/border-e, rounded-s/rounded-e instead.
const PHYSICAL_CLASS =
  '/(^|\\s|:)-?(ml|mr|pl|pr|left|right|border-l|border-r|rounded-l|rounded-r|rounded-tl|rounded-tr|rounded-bl|rounded-br|scroll-ml|scroll-mr|scroll-pl|scroll-pr)-|(^|\\s|:)(text-left|text-right|float-left|float-right|clear-left|clear-right|border-l|border-r)(\\s|$)/';

export default tseslint.config(
  // public/landing/assets: the tasteskill kit, copied unchanged from the skill (D-105); never edited here.
  { ignores: ['dist/', 'coverage/', 'src/api/generated/', 'playwright-report/', 'test-results/', 'public/landing/assets/'] },
  {
    files: ['**/*.{ts,tsx}'],
    extends: [js.configs.recommended, ...tseslint.configs.strictTypeChecked],
    languageOptions: {
      globals: globals.browser,
      parserOptions: {
        projectService: {
          // csp.ts is linted through tsconfig.json: src/test/cspDoc.test.ts imports it.
          allowDefaultProject: ['vite.config.ts', 'orval.config.ts'],
        },
        tsconfigRootDir: import.meta.dirname,
      },
    },
    plugins: { 'react-hooks': reactHooks },
    rules: {
      ...reactHooks.configs.recommended.rules,
      '@typescript-eslint/restrict-template-expressions': ['error', { allowNumber: true }],
      'no-restricted-syntax': [
        'error',
        {
          selector: `JSXAttribute[name.name='className'] Literal[value=${PHYSICAL_CLASS}]`,
          message: 'Use logical Tailwind classes (ms/me/ps/pe/start/end/text-start), not physical ones (RTL).',
        },
        {
          selector: `JSXAttribute[name.name='className'] TemplateElement[value.raw=${PHYSICAL_CLASS}]`,
          message: 'Use logical Tailwind classes (ms/me/ps/pe/start/end/text-start), not physical ones (RTL).',
        },
        {
          selector: "JSXAttribute[name.name='dangerouslySetInnerHTML']",
          message: 'User text is rendered as text, never as HTML (THREAT_MODEL TM-I6).',
        },
      ],
    },
  },
  {
    files: ['**/*.{js,mjs}'],
    extends: [js.configs.recommended],
    languageOptions: { globals: globals.node },
  },
  {
    // Browser scripts served as plain files (the landing page's head line).
    files: ['public/**/*.js'],
    languageOptions: { globals: globals.browser },
  },
);
