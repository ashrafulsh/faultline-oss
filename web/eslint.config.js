import js from '@eslint/js'
import hooks from 'eslint-plugin-react-hooks'
import tseslint from 'typescript-eslint'

const noComments = {
  create: (context) => ({
    Program() {
      for (const comment of context.sourceCode.getAllComments()) {
        context.report({ loc: comment.loc, message: 'Say it with a name, a type or a test.' })
      }
    },
  }),
}

const behindTheDoor = {
  group: ['antd', 'antd/*', '@ant-design/*', 'echarts', 'echarts/*', 'cytoscape', '@antv/*', 'ag-grid-*', '@rc-component/*', 'rc-*'],
  message: 'Take the part from src/ui, or add it there.',
}

const loadedBehindTheDoor = 'ImportExpression:matches([source.type!="Literal"], [source.value=/^(antd|@ant-design|echarts|cytoscape|@antv|ag-grid-|@rc-component|rc-)|\\u002Fui\\u002F/])'

const singleQuotes = { selector: 'ImportDeclaration > Literal[raw=/^"/]', message: 'Write single quotes and no semicolons, as every other file does.' }

export default tseslint.config(
  { ignores: ['dist', 'coverage', 'target', 'playwright-report', 'test-results'] },
  js.configs.recommended,
  tseslint.configs.strict,
  hooks.configs.flat.recommended,
  { plugins: { faultline: { rules: { 'no-comments': noComments } } }, rules: { 'faultline/no-comments': 'error', 'no-await-in-loop': 'error', 'no-restricted-syntax': ['error', singleQuotes] } },
  {
    files: ['src/**'],
    ignores: ['src/ui/**', '**/*.test.{ts,tsx}'],
    rules: {
      'no-restricted-imports': ['error', { patterns: [behindTheDoor, { group: ['**/ui/*'], message: 'Import from the index of src/ui.' }] }],
      'no-restricted-syntax': ['error', singleQuotes, { selector: loadedBehindTheDoor, message: behindTheDoor.message }],
    },
  },
)
