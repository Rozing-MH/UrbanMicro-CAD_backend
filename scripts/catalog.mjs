import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'

const read = name => readFileSync(new URL(name, import.meta.url), 'utf8')
const json = name => JSON.parse(read('./catalog/' + name + '.json'))
export const profiles = json('sections')
export const defaults = json('defaults')
const ids = new Set()
for (const {profile:p} of profiles) {
  const width = p.lanes.reduce((total,l)=>total+l.width,p.median.width+p.sidewalk.leftWidth+p.sidewalk.rightWidth)
  if (ids.has(p.id) || !p.id || !p.lanes.length || !Number.isFinite(width) || Math.abs(width-p.totalWidth)>1e-6)
    throw Error('Invalid or duplicate system section: '+p.id)
  ids.add(p.id)
}

if (!ids.has(defaults.defaultProfileId)) throw Error('Unknown default road section')
export const assets = json('assets').map(({id,name,category,key,counts,...meta}) => {
  if (!Array.isArray(counts) || !counts.length || new Set(counts).size!==counts.length ||
    !counts.every(n=>Number.isInteger(n) && n>0 && n<=2147483647)) throw Error('Invalid counts: '+key)
  const variants = {}
  for (const count of counts) {
    const data = json(key.slice('builtin:'.length)+'-'+count)
    for (const road of data.topologyData.segments) {
      if ('profile' in road || !ids.has(road.profileId)) throw Error(key+' has an inline or unknown profile: '+road.id)
    }
    variants[count] = data
  }
  return {id,name,category,snapshotData:{key,counts,...meta,variants}}
})

// Keep all values data-only, including names and the complete JSON snapshots.
const literal = value => "'" + String(value).replaceAll("'","''") + "'"
const rows = entries => entries.map(({id,name,category,snapshotData}) =>
  `(${literal(id)}::uuid, ${literal(name)}, ${literal(category)}::enum_template_category, ${literal(JSON.stringify(snapshotData))}::jsonb)`
).join(',\n')

export const sections = `
CREATE UNIQUE INDEX IF NOT EXISTS uq_template_system_section
  ON prj_template ((snapshot_data->'profile'->>'id'))
  WHERE category='ROAD_SECTION' AND user_id IS NULL AND NOT is_deleted;
INSERT INTO prj_template (id,name,category,snapshot_data) VALUES
${rows(profiles.map(({id,profile})=>({id,name:profile.name,category:'ROAD_SECTION',snapshotData:{profile}})))}
ON CONFLICT (id) DO NOTHING;
INSERT INTO prj_template (id,name,category,snapshot_data) VALUES
${rows([{id:'66000000-0000-4000-8000-000000000001',name:'编辑器预设',category:'SYSTEM_CONFIG',snapshotData:defaults}])}
ON CONFLICT (id) DO NOTHING;
`

// Keep the reference check in PostgreSQL for later catalog writes, including SQL imports.
const checks = `
CREATE OR REPLACE FUNCTION check_scene_sections(scene jsonb) RETURNS void
LANGUAGE plpgsql SET search_path FROM CURRENT AS $catalog$
BEGIN
  IF jsonb_typeof(scene->'variants') IS DISTINCT FROM 'object' OR scene->'variants' = '{}'::jsonb
    OR EXISTS (
      SELECT 1 FROM jsonb_each(scene->'variants') v
      WHERE jsonb_typeof(v.value->'topologyData'->'segments') IS DISTINCT FROM 'array'
    ) THEN RAISE EXCEPTION 'Missing system scene variants'; END IF;
  IF EXISTS (
    SELECT 1 FROM jsonb_each(scene->'variants') v
    CROSS JOIN LATERAL jsonb_array_elements(v.value->'topologyData'->'segments') s
    WHERE s ? 'profile' OR NOT EXISTS (
      SELECT 1 FROM prj_template p WHERE p.user_id IS NULL AND NOT p.is_deleted AND p.category='ROAD_SECTION'
        AND p.snapshot_data->'profile'->>'id'=s->>'profileId'
    )
  ) THEN RAISE EXCEPTION 'Unresolved or inline system road section'; END IF;
END $catalog$;

CREATE OR REPLACE FUNCTION validate_system_scene() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $catalog$
BEGIN
  PERFORM check_scene_sections(NEW.snapshot_data);
  RETURN NEW;
END $catalog$;

CREATE OR REPLACE TRIGGER trg_system_scene_sections
BEFORE INSERT OR UPDATE OF category, user_id, snapshot_data, is_deleted ON prj_template
FOR EACH ROW WHEN (NEW.user_id IS NULL AND NOT NEW.is_deleted AND NEW.category NOT IN ('ROAD_SECTION','SYSTEM_CONFIG'))
EXECUTE FUNCTION validate_system_scene();

-- Preserve any edited historical snapshots that predate the reference format.
DO $catalog$
BEGIN
  PERFORM check_scene_sections(snapshot_data) FROM prj_template
    WHERE user_id IS NULL AND NOT is_deleted AND snapshot_data ? 'variants';
END $catalog$;
`

export const scenes = `
CREATE UNIQUE INDEX IF NOT EXISTS uq_template_system_asset
  ON prj_template ((snapshot_data->>'key'))
  WHERE user_id IS NULL AND NOT is_deleted AND snapshot_data ? 'variants';
INSERT INTO prj_template (id,name,category,snapshot_data)
SELECT src.* FROM (VALUES
${rows(assets)}
) AS src(id,name,category,snapshot_data)
WHERE NOT EXISTS (SELECT 1 FROM prj_template t WHERE t.user_id IS NULL
  AND t.snapshot_data->>'key'=src.snapshot_data->>'key')
ON CONFLICT (id) DO NOTHING;
${checks}`

// Only replace an exact copy of an old factory scene. Preserve its UUID and every private or edited row.
export const legacyScenes = read('./legacy-scenes.sql').replaceAll('\r\n', '\n')
// U71 只更新未修改的 P04 原版。旧版内容固定，不能从今后的元数据反推。
export const legacyCentury = {
  key:'builtin:century', counts:[2], detail:'新世纪立交 · 六车道',
  roads:'赣南高架 / 东江源高架', viewBox:'-640 -640 1280 1280',
  variants:{2:JSON.parse(read('./legacy-century.json'))},
}
const century = assets.find(a=>a.snapshotData.key===legacyCentury.key)
export const upgradeCentury = `
UPDATE prj_template SET snapshot_data=${literal(JSON.stringify(century.snapshotData))}::jsonb
WHERE id=${literal(century.id)} AND name=${literal(century.name)} AND category='BRIDGE_INTERCHANGE'
  AND user_id IS NULL AND NOT is_deleted
  AND snapshot_data=${literal(JSON.stringify(legacyCentury))}::jsonb;`
// U77-C 固定升级前两份完整出厂行的指纹，避免复制大体积几何。
// 后续变更出厂数据时须另存旧版输入，不能据新几何反推可覆盖的历史值。
const bridgeBaselines = {
  'builtin:bayi':'c91a4ca7436c5f7ff132eb231d1c91cdf861089e69bed334c13f4945803201d2',
  'builtin:century':'434d8ab6107dedd1d729b5c2bd12ad69fcc9dbf34236743bc33b210fa8d3190c',
}
export const upgradeBridges = Object.entries(bridgeBaselines).map(([key,digest])=>{
  const asset = assets.find(a=>a.snapshotData.key===key)
  const {sceneSettings,...original} = asset.snapshotData
  const old = {...asset,snapshotData:original}
  if (!sceneSettings || createHash('sha256').update(JSON.stringify(old)).digest('hex')!==digest)
    throw Error('Missing U77-C factory baseline: '+key)
  return `
UPDATE prj_template SET snapshot_data=snapshot_data || ${literal(JSON.stringify({sceneSettings}))}::jsonb
WHERE id=${literal(old.id)} AND name=${literal(old.name)} AND category=${literal(old.category)}
  AND user_id IS NULL AND NOT is_deleted
  AND snapshot_data=${literal(JSON.stringify(original))}::jsonb;`
}).join('\n')

// U77-C D112 只补三条原版系统断面。指纹包含 UUID、断面名和全部几何，SQL 再核对行名和完整 JSON。
const sectionBaselines = {
  'ramp-1lane':['ramp','62cd315c36186997d5a59c630c545a815637905e6fb11f0cb3bb658a69650dc8'],
  'ramp-2lane':['ramp','51f45f4c43f9e18563a92b2e6cf759d02159c6376dd058670e12d8842b747ecb'],
  'viaduct-approach':['junctionGuides','1fcbadb981bfd9628a257c66f6b5bf8e89369cb099111ab716c2dd0c9a49ef40'],
}
const upgradeSections = Object.entries(sectionBaselines).map(([key,[field,digest]])=>{
  const {id,profile} = profiles.find(row=>row.profile.id===key)
  const {[field]:value,...original} = profile
  if (value===undefined || createHash('sha256').update(JSON.stringify({id,profile:original})).digest('hex')!==digest)
    throw Error('Missing D112 factory baseline: '+key)
  return `
UPDATE prj_template SET snapshot_data=${literal(JSON.stringify({profile}))}::jsonb
WHERE id=${literal(id)} AND name=${literal(original.name)} AND category='ROAD_SECTION'
  AND user_id IS NULL AND NOT is_deleted
  AND snapshot_data=${literal(JSON.stringify({profile:original}))}::jsonb;`
}).join('\n')

// 仅补出厂预设。保留自定义岸线、仿真参数及显式选定的默认断面。
const {roadEditing,...d113Defaults} = defaults
const {defaultProfileId,...legacyDefaults} = d113Defaults
if (!roadEditing || createHash('sha256').update(JSON.stringify(d113Defaults)).digest('hex')!=='371668029f0783e0a9b3e98e5bbf4c5391fa9b2f616129ecb43cf88fc41512a8')
  throw Error('Missing D113 factory settings baseline')
if (createHash('sha256').update(JSON.stringify(legacyDefaults)).digest('hex')!=='76e206f98e171930688ac11eb3fe10a48d26ca671afc87371a1e06ceb70979cf')
  throw Error('Missing U77-C factory settings baseline')
export const upgradeCatalog = ['ROAD_SECTION','VIADUCT','BRIDGE_INTERCHANGE','SYSTEM_CONFIG']
  .map(c=>`ALTER TYPE enum_template_category ADD VALUE IF NOT EXISTS '${c}';`).join('\n') + `
BEGIN;
${sections}
UPDATE prj_template SET snapshot_data=snapshot_data || ${literal(JSON.stringify({defaultProfileId,roadEditing}))}::jsonb
WHERE id='66000000-0000-4000-8000-000000000001' AND name='编辑器预设' AND category='SYSTEM_CONFIG'
  AND user_id IS NULL AND NOT is_deleted AND snapshot_data IN
    (${literal(JSON.stringify(legacyDefaults))}::jsonb, ${literal(JSON.stringify(d113Defaults))}::jsonb);
${upgradeSections}
CREATE TEMP TABLE p04_legacy (LIKE prj_template INCLUDING DEFAULTS) ON COMMIT DROP;
${legacyScenes.replaceAll('INSERT INTO prj_template','INSERT INTO p04_legacy')}
UPDATE prj_template t SET snapshot_data=src.snapshot_data
FROM p04_legacy old JOIN (VALUES
${rows(assets.slice(0,9))}
) AS src(id,name,category,snapshot_data) ON src.name=old.name AND src.category=old.category
WHERE t.name=old.name AND t.category=old.category AND t.user_id IS NULL AND NOT t.is_deleted
  AND t.snapshot_data=old.snapshot_data
  AND NOT EXISTS (SELECT 1 FROM prj_template x WHERE x.user_id IS NULL AND x.snapshot_data->>'key'=src.snapshot_data->>'key');
${scenes}
${upgradeCentury}
${upgradeBridges}
COMMIT;`
