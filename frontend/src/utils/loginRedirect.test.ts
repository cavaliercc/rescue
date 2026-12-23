import { expect, it } from 'vitest'
import { loginTarget } from './loginRedirect'

it.each(['/task', '/order-query?status=22', '/agent#x'])('站内页面 %s 登录后回去', (path) => {
  expect(loginTarget(path)).toBe(path)
})

it.each([
  ['别的网站', 'https://evil.example/a'],
  ['省略协议的别的网站', '//evil.example'],
  ['反斜杠写法', '/\\evil.example'],
  ['脚本', 'javascript:alert(1)'],
  ['登录页自己', '/welcome?expired=1'],
  ['没有', undefined],
  ['空', ''],
  ['重复的参数', ['/task', '/order']],
])('%s：去首页', (_, target) => {
  expect(loginTarget(target)).toBe('/dashboard')
})
