import assert from 'node:assert/strict'
import { withP01Backend } from './p01.mjs'

import { scenes as seed } from './schema.mjs'

await withP01Backend(async (url, sql) => {
  assert.deepEqual(await (await fetch(url + '/actuator/health')).json(), {status: 'UP'})
  assert.ok([401, 403, 404].includes((await fetch(url + '/api-docs')).status), 'OpenAPI exposed')
  sql(seed)
  assert.equal(sql('SELECT count(*) FROM sys_user'), '0')
  assert.equal(sql('SELECT count(*) FROM prj_template'), '62')
  console.log('K01 prod: healthy, API docs closed, no seed users, 12 scenes, 49 sections and system settings')
}, {prod: true})
