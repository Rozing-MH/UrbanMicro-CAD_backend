import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { withP01Backend } from './p01.mjs'

const design = readFileSync(new URL('../docs/开发设计文档/数据库设计文档.md', import.meta.url), 'utf8')
const seed = design.match(/-- 6\. 初始化数据([\s\S]*?)-- 建库脚本结束/)?.[1]
assert.ok(seed && !/INSERT\s+INTO\s+sys_user/i.test(seed), 'Expected initialization without shared accounts')

await withP01Backend(async (url, sql) => {
  assert.deepEqual(await (await fetch(url + '/actuator/health')).json(), {status: 'UP'})
  assert.ok([401, 403, 404].includes((await fetch(url + '/api-docs')).status), 'OpenAPI exposed')
  sql(seed)
  assert.equal(sql('SELECT count(*) FROM sys_user'), '0')
  assert.equal(sql('SELECT count(*) FROM prj_template'), '36')
  console.log('K01 prod: healthy, API docs closed, no seed users, 9 scenes and 27 road sections')
}, {prod: true})
