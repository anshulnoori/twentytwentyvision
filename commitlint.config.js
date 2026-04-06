export default {
  extends: ['@commitlint/config-conventional'],
  rules: {
    'scope-case':        [2, 'always', 'kebab-case'],
    'subject-case':      [2, 'always', 'lower-case'],
    'header-max-length': [2, 'always', 72],
  }
}
