import { expect, it } from 'vitest'
import { platePrefixOf, randomAccidentNo, randomName, randomPhone, randomPlate } from './mock'

const many = (make: () => string) => Array.from({ length: 200 }, make)

it('车牌前缀：地市优先，没收录的用省简称 + A，都认不出就留空', () => {
  expect(platePrefixOf('江苏省', '徐州市')).toBe('苏C')
  expect(platePrefixOf('青海省', '西宁市')).toBe('青A')
  expect(platePrefixOf('', '')).toBe('')
})

it('随机车牌：前缀 + 1 位字母 + 4 位数字，字母不用 I 和 O；没有前缀用苏A', () => {
  for (const p of many(() => randomPlate('京B'))) expect(p).toMatch(/^京B[A-HJ-NP-Z]\d{4}$/)
  expect(randomPlate('')).toMatch(/^苏A[A-HJ-NP-Z]\d{4}$/)
})

it('随机手机号能过平台的格式校验；姓名 2 到 3 个字', () => {
  for (const p of many(randomPhone)) expect(p).toMatch(/^1[3-9]\d{9}$/)
  for (const n of many(randomName)) expect(n).toMatch(/^[\u4e00-\u9fa5]{2,3}$/)
})

it('事故案件号：C0211 + 4 位 + 年份 + 6 位', () => {
  expect(randomAccidentNo(2026)).toMatch(/^C0211\d{4}2026\d{6}$/)
})
