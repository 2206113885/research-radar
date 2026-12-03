// 对产品、组件测试及浏览器脚本执行相同的 TypeScript 推荐检查。
import tseslint from 'typescript-eslint'
export default [
  { ignores: ['dist/**','node_modules/**','test-results/**'] },
  ...tseslint.configs.recommended,
]
