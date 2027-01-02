// Offline only. Consume the reviewed, authenticated U81-1 payload on stdin.
// Use u81-restore.ps1. No database connection strings or existing targets are accepted.
import { randomUUID, randomBytes } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { isDeepStrictEqual } from 'node:util'
import { withCluster } from './p01.mjs'

const tables = ['sys_user','prj_project','prj_snapshot','prj_template','rpt_evaluation_report']
const roles = ['postgres','anon','authenticated','service_role']
const start = Date.now()
let step = 'archive'
function check(ok) { if (!ok) throw Error('check') }
function ident(s) {
  check(/^[a-z_][a-z0-9_]*$/.test(s))
  return '"' + s + '"'
}
const literal = s => "'" + s.replaceAll("'","''") + "'"
const fromBytes = s => "convert_from(decode('" + Buffer.from(s).toString('hex') + "','hex'),'UTF8')"
const file = name => readFileSync(new URL('./sql/' + name + '.sql', import.meta.url), 'utf8').replaceAll('\r\n','\n')
const [settings,tail] = file('u81-envelope').split('-- BEGIN U81 INVENTORY')
const inventory = settings + tail.split('-- END U81 INVENTORY')[0] + ' SELECT manifest FROM capture; ROLLBACK;'

function preflight({format, manifest:m, records, version}) {
  check(format === 'U81-1' && version.startsWith('17.'))
  check(m.columns.length === 46 && m.triggers.length === 6 && m.constraints.length === 19 && m.indexes.length === 19)
  check(m.external_fks === 0 && m.policies === 0 && m.column_grants === 0)
  check(Object.keys(m.tables).length === 5 && Object.keys(records).length === 5)
  for (const table of tables) {
    check(isDeepStrictEqual(m.tables[table],[true,false,'d','p']))
    check(typeof records[table] === 'string' && m.counts[table] >= 0)
  }
  check(Object.values(m.owners).every(o => o === 'postgres'))
  check(isDeepStrictEqual(Object.keys(m.enums).sort(),['enum_template_category','enum_user_role']))
  check(isDeepStrictEqual(Object.keys(m.functions).sort(),['tf_project_version_increment','tf_set_updated_at']))
  check(isDeepStrictEqual(m.sequence.slice(0,8),['bigint',1,1,'1','9223372036854775807',1,false,'public.sys_user_id_seq']))
  check(/^[0-9]+$/.test(m.sequence[8]) && typeof m.sequence[9] === 'boolean')
}

// DDL comes from the separately reviewed archive. Execute as a non-login,
// non-superuser owner. Never feed raw records or function bodies to psql's parser.
function build({manifest:m,records,defaults}) {
  const commands = []
  for (const [name,labels] of Object.entries(m.enums))
    commands.push('CREATE TYPE public.'+ident(name)+' AS ENUM ('+labels.map(literal).join(',')+')')
  for (const table of tables) {
    const cols = m.columns.filter(([t]) => t === table).map(([,col,type,required,identity,generated,expr]) => {
      check(!generated && (!identity || identity==='a'))
      return ident(col)+' '+type+(identity?' GENERATED ALWAYS AS IDENTITY':'')+
        (expr?' DEFAULT '+expr:'')+(required?' NOT NULL':'')
    })
    commands.push('CREATE TABLE public.'+ident(table)+' ('+cols.join(',')+')')
  }
  for (const table of tables) {
    const name = 'public.'+ident(table)
    commands.push('INSERT INTO '+name+' OVERRIDING SYSTEM VALUE SELECT * FROM jsonb_populate_recordset(NULL::'+
      name+','+fromBytes(records[table])+'::jsonb)')
  }
  commands.push("SELECT setval('public.sys_user_id_seq',"+m.sequence[8]+','+m.sequence[9]+')')
  for (const foreign of [false,true]) {
    for (const [table,name,kind,ddl,valid] of m.constraints) {
      check(valid)
      if ((kind==='f')===foreign) commands.push('ALTER TABLE public.'+ident(table)+' ADD CONSTRAINT '+ident(name)+' '+ddl)
    }
  }
  for (const [,ddl,internal,valid,ready] of m.indexes) {
    check(valid && ready)
    if (!internal) commands.push(ddl)
  }
  for (const ddl of Object.values(m.functions)) commands.push(ddl)
  for (const [,ddl,enabled] of m.triggers) {
    check(enabled==='O')
    commands.push(ddl)
  }
  for (const table of tables) commands.push('ALTER TABLE public.'+ident(table)+' ENABLE ROW LEVEL SECURITY')
  const grantee = r => {
    check(roles.includes(r) || r==='PUBLIC')
    return r==='PUBLIC' ? r : ident(r)
  }
  const reset = new Set()
  for (const [kind,name,owner,role,priv,opt] of m.acl) {
    check(owner==='postgres' && ['table','sequence','function','type'].includes(kind))
    const target = kind+' public.'+ident(name)+(kind==='function'?'()':'')
    if (!reset.has(target)) commands.push('REVOKE ALL ON '+target+' FROM PUBLIC')
    reset.add(target)
    commands.push('GRANT '+priv+' ON '+target+' TO '+grantee(role)+(opt?' WITH GRANT OPTION':''))
  }
  for (const [kind,role,priv,opt] of defaults) {
    const plural = {S:'SEQUENCES',f:'FUNCTIONS',r:'TABLES'}[kind]
    check(plural)
    commands.push('ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT '+priv+' ON '+plural+
      ' TO '+grantee(role)+(opt?' WITH GRANT OPTION':''))
  }
  return "BEGIN; SET LOCAL ROLE postgres; SET LOCAL search_path=pg_catalog; SET LOCAL timezone='UTC';\n"+
    commands.map(c => 'DO $u81$ BEGIN EXECUTE '+fromBytes(c)+'; END $u81$;').join('\n')+'\nCOMMIT;'
}

function verify(sql, archive) {
  const actual = JSON.parse(sql(inventory))
  for (const [key,value] of Object.entries(archive.manifest)) {
    step = 'compare '+key
    check(isDeepStrictEqual(actual[key],value))
  }
  step = 'role defaults'
  const result = JSON.parse(sql(`SELECT jsonb_agg(jsonb_build_array(d.defaclobjtype,pg_get_userbyid(a.grantee),a.privilege_type,a.is_grantable))
    FROM pg_default_acl d CROSS JOIN LATERAL aclexplode(d.defaclacl) a WHERE d.defaclrole='postgres'::regrole
    AND d.defaclnamespace='public'::regnamespace AND a.grantee IN ('anon'::regrole,'authenticated'::regrole,'service_role'::regrole)`))
  const sorted = x => x.map(row=>JSON.stringify(row)).sort()
  check(isDeepStrictEqual(sorted(result),sorted(archive.defaults)))
  step = 'identity collision'
  check(sql(`SELECT NOT EXISTS(SELECT FROM public.sys_user WHERE id >=
    (SELECT last_value + is_called::int FROM public.sys_user_id_seq))`)==='t')
  for (const role of ['anon','authenticated','service_role']) {
    step = 'role '+role
    const counts = sql('BEGIN; SET LOCAL ROLE '+role+'; SELECT '+
      tables.map(t=>'(SELECT count(*) FROM public.'+t+')').join(',')+'; ROLLBACK;')
    check(counts===tables.map(t=>role==='service_role'?archive.manifest.counts[t]:0).join('|'))
  }
}

async function run(archive) {
  preflight(archive)
  await withCluster(async ({sql,serve}) => {
    step = 'prepare'
    check(sql("SELECT current_setting('server_version_num')::int/10000=17 AND inet_server_addr()='127.0.0.1'::inet")==='t')
    sql(`CREATE ROLE postgres NOLOGIN;
      CREATE ROLE anon NOLOGIN;
      CREATE ROLE authenticated NOLOGIN;
      CREATE ROLE service_role NOLOGIN BYPASSRLS;
      CREATE DATABASE original OWNER postgres TEMPLATE template0;`)
    const original = input => sql(input,'original')
    original(`CREATE SCHEMA extensions;
      CREATE EXTENSION postgis SCHEMA extensions;
      GRANT USAGE ON SCHEMA extensions TO postgres,anon,authenticated,service_role;`)
    console.log('PG17 local PostGIS',original("SELECT extversion FROM pg_extension WHERE extname='postgis'"))
    step = 'restore'
    original(build(archive))
    verify(original,archive)
    console.log('All five full-row digests, counts, sequence, schema, object ACLs, defaults and RLS OK')
    step = 'disposable clone'
    sql('CREATE DATABASE trial TEMPLATE original')
    const trial = input => sql(input,'trial')
    await exercise(trial, serve, archive.manifest.enums.enum_template_category)
    verify(original,archive)
    console.log('Original restored database unchanged after clone checks')
  })
}

async function exercise(sql,serve,categories) {
  step = 'trial trigger probes'
  sql(file('u81-probe'))
  console.log('Clone: timestamps, version, spatial data, empty-report fixture and FK rejection OK')
  step = 'local app role'
  const password = randomBytes(32).toString('hex')
  sql(`CREATE ROLE u81_trial LOGIN PASSWORD '${password}';
    GRANT USAGE ON SCHEMA public,extensions TO u81_trial;
    GRANT SELECT,INSERT,UPDATE ON ALL TABLES IN SCHEMA public TO u81_trial;
    GRANT USAGE ON SEQUENCE public.sys_user_id_seq TO u81_trial;
    ALTER ROLE u81_trial IN DATABASE trial SET search_path=public,extensions;
    ${tables.map(t=>'CREATE POLICY trial_api ON public.'+t+' TO u81_trial USING (true) WITH CHECK (true);').join('\n')}`)
  step = 'start local application'
  await serve('trial',async url=>{
    const api = async (path,token,body,expected=200) => {
      const res = await fetch(url+'/api/'+path,{method:body?'POST':'GET',redirect:'error',
        signal:AbortSignal.timeout(30000),headers:{Connection:'close','Content-Type':'application/json',
          ...(token ? {Authorization:'Bearer '+token}:{})},body:body ? JSON.stringify(body) : undefined})
      if (res.status!==expected) {step+=' HTTP '+res.status; throw Error('HTTP')}
      if (expected===200) return (await res.json()).data
      await res.body?.cancel()
    }
    step = 'temporary accounts'
    const account = () => ({username:'u81_'+randomUUID().replaceAll('-',''),password:randomUUID()})
    const guest = account(), owner = account()
    await api('auth/register',null,guest)
    const other = (await api('auth/login',null,guest)).token
    owner.password = guest.password
    // Replace a login on the test clone only. No original password or username leaves PostgreSQL.
    step = 'temporary owner'
    const [id,v] = sql(`WITH sample AS (
      SELECT p.id,p.user_id,s.version FROM public.prj_project p JOIN public.prj_snapshot s ON p.id=s.project_id
      JOIN public.sys_user u ON p.user_id=u.id WHERE NOT p.is_deleted AND NOT s.is_deleted AND NOT u.is_deleted
      ORDER BY p.id,s.version LIMIT 1
    ), changed AS (
      UPDATE public.sys_user SET username='${owner.username}',password_hash=(
        SELECT password_hash FROM public.sys_user WHERE username='${guest.username}')
      WHERE id=(SELECT user_id FROM sample) RETURNING id
    ) SELECT s.id,s.version FROM sample s JOIN changed c ON c.id=s.user_id`).split('|')
    check(/^[a-f0-9-]{36}$/.test(id) && /^\d+$/.test(v))
    step = 'owner login'
    const token = (await api('auth/login',null,owner)).token
    step = 'project'
    const path = 'projects/'+id
    check((await api(path,token)).id===id)
    step = 'history'
    check((await api(path+'/snapshots/'+v,token)).version===Number(v))
    step = 'isolation'
    for (const endpoint of [path,path+'/snapshots/'+v,'reports?projectId='+id])
      await api(endpoint,other,null,404)
    step = 'reports'
    check((await api('reports?projectId='+id,token)).total===0)
    console.log('Clone: temporary logins, project, history, empty report list and three denials OK')
    step = 'legacy template detail'
    const visible = sql(`SELECT id FROM public.prj_template WHERE NOT is_deleted AND
      (user_id IS NULL OR user_id=(SELECT user_id FROM public.prj_project WHERE id='${id}')) ORDER BY id`)
      .split(/\r?\n/).filter(Boolean)
    step = 'legacy template visibility'
    check(visible.length>0 && visible.every(key=>/^[a-f0-9-]{36}$/.test(key)))
    step = 'legacy detail match'
    for (const key of visible) check((await api('templates/'+key,token)).id===key)
    console.log('Clone: legacy template detail reads OK',visible.length)
    step = 'D124 unmodified legacy enum'
    check(!categories.includes('ROAD_SECTION') && !categories.includes('SYSTEM_CONFIG'))
    const ids = async path => (await api('templates'+path,token)).map(t=>t.id).sort()
    for (const path of ['', '/assets', '?category=%20']) check(isDeepStrictEqual(await ids(path),visible))
    for (const category of categories) {
      check(/^[A-Z_]+$/.test(category))
      const expected = sql(`SELECT id FROM public.prj_template WHERE NOT is_deleted AND category::text='${category}'
        AND (user_id IS NULL OR user_id=(SELECT user_id FROM public.prj_project WHERE id='${id}')) ORDER BY id`)
        .split(/\r?\n/).filter(Boolean)
      check(isDeepStrictEqual(await ids('?category='+category),expected))
    }
    for (const category of ['ROAD_SECTION','SYSTEM_CONFIG','UNKNOWN_CATEGORY'])
      check(isDeepStrictEqual(await ids('?category='+category),[]))
    check(isDeepStrictEqual(await api('templates/cross-sections',token),[]))
    await api('templates/cross-sections/bridge-4',token,null,404)
    check(isDeepStrictEqual(JSON.parse(sql("SELECT to_json(enum_range(NULL::public.enum_template_category))")),categories))
    console.log('D124: lists, legacy filters, missing categories and cross-sections OK, enum unchanged')
  },{appRole:{name:'u81_trial',password}})
}

try {
  check(!process.stdin.isTTY && process.env.PG_BIN && process.env.P01_JAR)
  await run(JSON.parse(readFileSync(0,'utf8').replace(/^\uFEFF/,'')))
  console.log('Offline recovery verified in', Math.ceil((Date.now()-start)/1000),'seconds')
} catch (error) {
  // Suppress SQL, records, connection details, API bodies and command output.
  const state = String(error.stderr || '').match(/ERROR:\s+([0-9A-Z]{5}):/)?.[1]
  console.error('U81 stopped at',step,'line',error.stack?.match(/u81-restore.mjs:(\d+)/)?.[1] ?? '-',state ?? '',
    error.name, error.cause?.code ?? '')
  process.exitCode = 1
}
