import assert from 'node:assert/strict'
import { withCluster } from './p01.mjs'
import { init, sections, upgradeSections } from './schema.mjs'

await withCluster(async ({sql, backup, restore}) => {
  const count = "SELECT count(*) FROM prj_template WHERE user_id IS NULL AND category='ROAD_SECTION' AND NOT is_deleted"
  const catalog = "SELECT jsonb_agg(snapshot_data->'profile' ORDER BY id) FROM prj_template WHERE category='ROAD_SECTION'"
  sql(init, 'postgres', true)
  const initial = sql(catalog)
  const profiles = JSON.parse(initial)
  assert.equal(profiles.length, 27)
  assert.equal(new Set(profiles.map(p=>p.id)).size, 27)
  for (const p of profiles) {
    const width = p.lanes.reduce((total, lane)=>total+lane.width, p.median.width+p.sidewalk.leftWidth+p.sidewalk.rightWidth)
    assert.ok(Math.abs(width-p.totalWidth)<1e-6, p.id)
  }
  sql("CREATE DATABASE legacy TEMPLATE template0")
  const legacy = query=>sql(query,'legacy')
  const old = init.replace(sections,'').replace(/'ROAD_SECTION',\s*'CUSTOM'/,"'CUSTOM'")
  sql(old,'legacy',true)
  assert.equal(legacy("SELECT count(*) FROM pg_enum WHERE enumlabel='ROAD_SECTION'"),'0')
  const originals = "SELECT jsonb_agg(t ORDER BY id) FROM prj_template t WHERE category::text <> 'ROAD_SECTION'"
  const before = legacy(originals)
  backup('legacy','before.dump')
  legacy(upgradeSections)
  assert.equal(legacy(catalog),initial)
  legacy("UPDATE prj_template SET name='自定义桥面名' WHERE snapshot_data->'profile'->>'id'='bridge-4'")
  legacy(upgradeSections)
  assert.equal(legacy(count),'27')
  assert.equal(legacy("SELECT count(*) FROM prj_template WHERE name='自定义桥面名'"),'1')
  assert.equal(legacy(originals),before)
  restore('before.dump','reverted')
  assert.equal(sql(originals,'reverted'),before)
  assert.equal(sql("SELECT count(*) FROM pg_enum WHERE enumlabel='ROAD_SECTION'",'reverted'),'0')
  console.log('P04-A OK: fresh install, legacy upgrade twice, edits preserved, backup restored')
})
