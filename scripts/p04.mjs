import { randomUUID } from 'node:crypto'
import assert from 'node:assert/strict'
import { withCluster } from './p01.mjs'
import { ddl, init, privateInit, upgradeCatalog } from './schema.mjs'
import { legacyScenes, legacyCentury, profiles, assets, defaults } from './catalog.mjs'

await withCluster(async ({sql, backup, restore, serve}) => {
  const inventory = `SELECT category,count(*) FROM prj_template WHERE user_id IS NULL AND NOT is_deleted
    GROUP BY category ORDER BY category::text`
  const variants = `SELECT count(*) FROM prj_template t CROSS JOIN LATERAL jsonb_each(t.snapshot_data->'variants') v
    WHERE t.user_id IS NULL AND NOT t.is_deleted`
  sql(init,'postgres',true)
  assert.equal(sql('SELECT count(*) FROM sys_user'),'0')
  assert.equal(sql('SELECT count(*) FROM prj_template WHERE user_id IS NULL'),'62')
  const config = " WHERE category='SYSTEM_CONFIG' AND user_id IS NULL"
  const settings = ()=>JSON.parse(sql('SELECT snapshot_data FROM prj_template'+config))
  assert.deepEqual(settings(),defaults)
  for (const remove of ["-'roadEditing'", "-'roadEditing'-'defaultProfileId'"]) {
    sql("UPDATE prj_template SET snapshot_data=snapshot_data"+remove+config)
    sql(upgradeCatalog)
    assert.deepEqual(settings(),defaults)
  }
  sql(`UPDATE prj_template SET snapshot_data=jsonb_set(snapshot_data-'roadEditing','{defaultProfileId}','"bridge-4"')`+config)
  const customDefault=settings()
  sql(upgradeCatalog)
  assert.deepEqual(settings(),customDefault)
  sql("UPDATE prj_template SET snapshot_data='"+JSON.stringify(defaults)+"'::jsonb"+config)
  sql("UPDATE prj_template SET snapshot_data=jsonb_set(snapshot_data-'defaultProfileId','{simulation,flow}','901')"+config)
  const editedSettings=settings()
  sql(upgradeCatalog)
  assert.deepEqual(settings(),editedSettings)
  sql("UPDATE prj_template SET snapshot_data='"+JSON.stringify(defaults)+"'::jsonb"+config)
  const counts = sql(inventory)
  assert.equal(sql(variants),'22')
  assert.equal(profiles.length,49)
  assert.equal(assets.length,12)
  assert.equal(sql("SELECT count(*) FROM prj_template WHERE category='ROAD_SECTION'"),String(profiles.length))
  for (const {id,profile} of profiles.filter(row=>['ramp-1lane','ramp-2lane','viaduct-approach'].includes(row.profile.id))) {
    const where = " WHERE id='"+id+"'"
    const readRow = ()=>JSON.parse(sql('SELECT snapshot_data FROM prj_template'+where))
    assert.deepEqual(readRow(),{profile})
    const reset = "UPDATE prj_template SET snapshot_data=snapshot_data #- '{profile,ramp}' #- '{profile,junctionGuides}'"+where
    sql(reset)
    assert.notDeepEqual(readRow(),{profile})
    sql(upgradeCatalog)
    assert.deepEqual(readRow(),{profile})
    sql(reset)
    sql(`UPDATE prj_template SET snapshot_data=jsonb_set(snapshot_data,'{profile,name}','"改过的断面"')`+where)
    const edited = readRow()
    sql(upgradeCatalog)
    assert.deepEqual(readRow(),edited)
    sql(`UPDATE prj_template SET snapshot_data='${JSON.stringify({profile})}'::jsonb`+where)
  }
  const century=assets.find(a=>a.snapshotData.key==='builtin:century')
  for (const {id,snapshotData} of assets.filter(a=>a.snapshotData.sceneSettings)) {
    const where = " WHERE id='"+id+"'"
    const readRow = ()=>JSON.parse(sql('SELECT snapshot_data FROM prj_template'+where))
    assert.deepEqual(readRow(),snapshotData)
    const removeSettings = "UPDATE prj_template SET snapshot_data=snapshot_data-'sceneSettings'"+where
    sql(removeSettings)
    sql(upgradeCatalog)
    assert.deepEqual(readRow(),snapshotData)
    sql(removeSettings)
    sql(`UPDATE prj_template SET snapshot_data=jsonb_set(snapshot_data,'{detail}','"私有说明"')`+where)
    const edited = readRow()
    sql(upgradeCatalog)
    assert.deepEqual(readRow(),edited)
    sql(`UPDATE prj_template SET snapshot_data='${JSON.stringify(snapshotData)}'::jsonb`+where)
  }
  const whereCentury=" WHERE id='"+century.id+"'"
  const readCentury=()=>JSON.parse(sql('SELECT snapshot_data FROM prj_template'+whereCentury))
  assert.equal(readCentury().variants[2].topologyData.segments.length,39)
  const resetCentury=`UPDATE prj_template SET snapshot_data='${JSON.stringify(legacyCentury)}'::jsonb`+whereCentury
  sql(resetCentury)
  sql(upgradeCatalog)
  assert.deepEqual(readCentury(),century.snapshotData)
  sql(resetCentury)
  sql(`UPDATE prj_template SET snapshot_data=jsonb_set(snapshot_data,'{detail}','"自定义"')`+whereCentury)
  sql(upgradeCatalog)
  assert.deepEqual(readCentury(),{...legacyCentury,detail:'自定义'})
  // Direct database writes must meet the same rules as deployment seeds.
  const rejectInvalid = (path,value) => assert.throws(()=>sql(
    `UPDATE prj_template SET snapshot_data=jsonb_set(snapshot_data,'{variants,2,topologyData,segments,0,${path}}','${value}')
      WHERE snapshot_data->>'key'='builtin:bayi'`,'postgres',true),/Unresolved or inline system road section/)
  rejectInvalid('profileId','"missing-section"')
  rejectInvalid('profile','{}')

  sql('CREATE DATABASE legacy TEMPLATE template0')
  const legacy = statement=>sql(statement,'legacy')
  const old = ddl.replace(/'ROAD_SECTION',[\s\S]*?'SYSTEM_CONFIG',/,'')
  sql(old+legacyScenes,'legacy',true)
  // A personal copy can match the original factory name, category and JSON exactly.
  legacy(`INSERT INTO sys_user(username,password_hash) VALUES ('owner','fixture');
    INSERT INTO prj_template(name,category,snapshot_data,user_id)
    SELECT name,category,snapshot_data,(SELECT id FROM sys_user WHERE username='owner')
    FROM prj_template WHERE name='标准十字路口'`)
  const originals = "SELECT jsonb_agg(t ORDER BY id) FROM prj_template t"
  const personal = originals + ' WHERE user_id IS NOT NULL'
  const copy = legacy(personal)
  assert.equal(JSON.parse(copy).length,1)
  const before = legacy(originals)
  const identities = "SELECT jsonb_agg(id ORDER BY id) FROM prj_template WHERE category::text NOT IN ('ROAD_SECTION','SYSTEM_CONFIG','VIADUCT','BRIDGE_INTERCHANGE')"
  const oldIds = legacy(identities)
  backup('legacy','before.dump')
  legacy(upgradeCatalog)
  assert.equal(legacy(personal),copy)
  assert.equal(legacy(inventory),counts)
  assert.equal(legacy(identities),oldIds)
  assert.equal(legacy(variants),'22')
  legacy(`UPDATE prj_template SET name='自定义桥面名' WHERE snapshot_data->'profile'->>'id'='bridge-4';
    INSERT INTO prj_template(name,category,snapshot_data,user_id)
    SELECT '标准十字路口','CUSTOM','{"profile":{"id":"bridge-4"}}',id FROM sys_user WHERE username='owner'`)
  const edited = legacy(originals)
  legacy(upgradeCatalog)
  assert.equal(legacy(originals),edited)
  backup('legacy','after.dump')
  restore('before.dump','reverted')
  assert.equal(sql(originals,'reverted'),before)
  restore('after.dump','recovered')
  assert.equal(sql(originals,'recovered'),edited)

  const account = {username:'catalog_test',password:randomUUID(),email:'test@example.invalid'}
  async function checkApi(database,fresh,privateSchema=false) {
    await serve(database,async base=>{
      const auth = async path=>{
        const response = await fetch(base+'/api/auth/'+path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(account)})
        assert.equal(response.status,200)
        return (await response.json()).data
      }
      if (fresh) await auth('register')
      const {token} = await auth('login')
      const get = async path=>{
        const response=await fetch(base+'/api/templates'+path,{headers:{authorization:'Bearer '+token}})
        assert.equal(response.status,200)
        return (await response.json()).data
      }
      const version=await get('/catalog/version')
      assert.match(version,/^[a-f0-9]{32}$/)
      assert.equal(await get('/catalog/version'),version)
      const catalog=await get('?category=ROAD_SECTION')
      assert.equal(catalog.length,49)
      if (!privateSchema) assert.ok(catalog.some(row=>row.name==='自定义桥面名'))
      const available=await get('')
      assert.equal(available.length,12)
      assert.deepEqual(available.filter(t=>t.category==='CUSTOM' && t.snapshotData.system)
        .map(t=>t.snapshotData.key).sort(),['builtin:bus','builtin:empty','builtin:tidal'])
      const ganzhou=(await get('/'+century.id)).snapshotData.variants[2]
      assert.equal(ganzhou.topologyData.segments.filter(s=>s.elevation.mode==='GROUND').length,7)
      assert.equal(ganzhou.ruleData.odConfig.pairs.length,38)
      const bridge=available.find(row=>row.snapshotData.key==='builtin:bayi')
      const bayi = (await get('/'+bridge.id)).snapshotData
      assert.equal(bayi.variants[2].topologyData.segments.length,69)
      assert.equal(bayi.sceneSettings.river.sections,'SYSTEM_CONFIG')
      assert.equal((await get('/'+century.id)).snapshotData.sceneSettings.river,undefined)
      assert.equal((await get('?category=SYSTEM_CONFIG')).length,1)
    },{privateSchema})
  }
  for (const fresh of [true,false]) await checkApi('recovered',fresh)

  // Rehearse the private schema layout alongside an unrelated pre-existing table.
  sql('CREATE DATABASE cloud_copy TEMPLATE template0')
  const cloud = statement=>sql(statement,'cloud_copy',true)
  cloud('CREATE TABLE public.keep_me (id int); INSERT INTO public.keep_me VALUES (7); CREATE SCHEMA extensions; CREATE EXTENSION postgis SCHEMA extensions;')
  cloud(privateInit)
  // psql may close stdin before Node finishes writing the seed. Check the server diagnostic.
  assert.throws(()=>cloud(privateInit),{stderr:/schema "urbanmicro" already exists/})
  assert.equal(cloud('SET LOCAL search_path=urbanmicro,extensions; '+inventory),counts)
  assert.equal(cloud('SELECT id FROM public.keep_me'),'7')
  await checkApi('cloud_copy',true,true)
  backup('cloud_copy','private.dump',{privateSchema:true})
  sql('CREATE DATABASE destination TEMPLATE template0')
  sql('CREATE SCHEMA extensions; CREATE EXTENSION postgis SCHEMA extensions; CREATE TABLE public.keep_me(id int); INSERT INTO public.keep_me VALUES (42);','destination',true)
  restore('private.dump','destination',{privateSchema:true})
  assert.equal(sql('SELECT id FROM public.keep_me','destination'),'42')
  assert.equal(sql('SET LOCAL search_path=urbanmicro,extensions; '+inventory,'destination',true),counts)
  await checkApi('destination',false,true)
  console.log('P04 OK: 49 sections, 12 assets, 22 variants, upgrade twice, user data, backup, restore, private schema')
})
