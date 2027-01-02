// Only for the reviewed offline U78 archives. No remote connection or destination argument.
import { createHash, randomBytes } from 'node:crypto'
import { readFileSync, realpathSync } from 'node:fs'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { withCluster } from './p01.mjs'

const script = name => readFileSync(new URL('./sql/' + name + '.sql', import.meta.url), 'utf8')
const inventory = script('u78-inventory')
const probe = script('u78-probe')
const privateRestore = {privateSchema:true}
const lines = text => text.trim().replaceAll('\r\n','\n')
  .replaceAll('|{"search_path=urbanmicro, extensions"}|','|{"search_path=urbanmicro,extensions"}|').split('\n')
function check(ok, label) {
  if (!ok) throw Error(label)
}

function inputs(directory) {
  const file = name => realpathSync(join(directory, name))
  const manifest = lines(readFileSync(file('SHA256SUMS'), 'ascii'))
  for (const name of ['baseline.txt','full.dump','urbanmicro.dump']) {
    const hash = createHash('sha256').update(readFileSync(file(name))).digest('hex').toUpperCase()
    check(manifest.includes(hash + '  ' + name), 'checksum')
  }
  const baseline = lines(readFileSync(file('baseline.txt'), 'utf8'))
  check(baseline.includes('db|180004|UTF8|C|C') && baseline.includes('extension|postgis|3.6.2|extensions')
    && baseline.includes('public_usage|f'), 'unexpected source')
  return {baseline, full:file('full.dump'), schema:file('urbanmicro.dump')}
}

// PG18 records NOT NULL in pg_constraint. Compare the full column set on both servers
// before omitting just those records from the cross-major catalog comparison.
function compare17(sql, expected, gis) {
  const notNull = []
  const normalized = expected.filter(line => {
    const match = /^constraint\|(\w+)\|\w+\|t\|NOT NULL (\w+)$/.exec(line)
    if (match) notNull.push(match[1] + '.' + match[2])
    return !match
  }).map(line => line === 'db|180004|UTF8|C|C' ? 'db|170006|UTF8|C|C' :
    line === 'extension|postgis|3.6.2|extensions' ? 'extension|postgis|' + gis + '|extensions' : line)
  const columns = lines(sql(`SELECT c.relname||'.'||a.attname FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid
    WHERE c.relnamespace='urbanmicro'::regnamespace AND c.relkind='r'
      AND a.attnum>0 AND NOT a.attisdropped AND a.attnotnull`))
  check(notNull.length && columns.sort().join() === notNull.sort().join(), 'NOT NULL columns')
  const actual = lines(sql(inventory))
  check(actual.join('\n') === normalized.join('\n'), 'inventory')
  check(sql(`SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid
    WHERE c.relnamespace='urbanmicro'::regnamespace AND indisvalid AND indisready`) === '20', 'indexes')
}

function sentinel(sql) {
  // Use the older five-table shape with the same type and function names. No cloud data.
  sql(`CREATE SCHEMA extensions;
    CREATE EXTENSION postgis SCHEMA extensions;
    SET LOCAL search_path=public,extensions;
    ${script('schema')}
    INSERT INTO sys_user(username,password_hash) VALUES ('u80_guard','disabled');
    INSERT INTO prj_project(user_id,name) VALUES (1,'guard');
    INSERT INTO prj_snapshot(project_id,version,snapshot_data) SELECT id,1,'{"guard":1}' FROM prj_project;
    INSERT INTO prj_template(name,category,snapshot_data) VALUES ('guard','CUSTOM','{"guard":1}');
    INSERT INTO rpt_evaluation_report(user_id,project_id) SELECT 1,id FROM prj_project;
    ALTER TABLE sys_user ENABLE ROW LEVEL SECURITY;
    ALTER TABLE prj_project ENABLE ROW LEVEL SECURITY;
    ALTER TABLE prj_snapshot ENABLE ROW LEVEL SECURITY;
    ALTER TABLE prj_template ENABLE ROW LEVEL SECURITY;
    ALTER TABLE rpt_evaluation_report ENABLE ROW LEVEL SECURITY;
    GRANT SELECT,INSERT,UPDATE,DELETE,TRUNCATE ON ALL TABLES IN SCHEMA public TO anon,authenticated,service_role;`, 'postgres', true)
}

function grantApp(sql) {
  sql(`GRANT USAGE ON SCHEMA urbanmicro,extensions TO u80_app;
    GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA urbanmicro TO u80_app;
    GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA urbanmicro TO u80_app;
    GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA urbanmicro TO u80_app;`)
  check(sql(`SELECT NOT has_schema_privilege('u80_app','urbanmicro','CREATE')
    AND NOT EXISTS (SELECT FROM pg_class WHERE relnamespace='public'::regnamespace
      AND relkind='r' AND has_table_privilege('u80_app',oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE'))
    AND NOT EXISTS (SELECT FROM pg_roles WHERE rolname IN ('anon','authenticated','service_role')
      AND has_schema_privilege(oid,'urbanmicro','USAGE'))`) === 't', 'access')
}

export async function rehearse(directory, app) {
  let stage = 'inputs'
  const step = name => { stage = name }
  try {
    const {baseline, full, schema} = inputs(directory)
    const pg18 = realpathSync(process.env.PG18_BIN)
    const pg17 = realpathSync(process.env.PG_BIN)
    const appRole = {name:'u80_app', password:randomBytes(32).toString('hex')}
    const role = "CREATE ROLE u80_app LOGIN PASSWORD '" + appRole.password + "'"
    stage = 'start PG18'
    await withCluster(async source => {
      stage = 'restore original'
      source.restore(full,'postgres',privateRestore)
      const verifySource = () => check(lines(source.sql(inventory)).join('\n') === baseline.join('\n'), 'PG18')
      verifySource()
      console.log('U80 PG18.4 original verified')
      stage = 'start PG17'
      await withCluster(async target => {
        const {sql,restore,backup,publicDump} = target
        check(sql('SHOW server_version_num') === '170006', 'version')
        sql(role + '; CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role BYPASSRLS; CREATE ROLE u80_import NOLOGIN NOSUPERUSER')
        stage = 'prepare public'
        sentinel(sql)
        const gis = sql('SELECT extensions.postgis_lib_version()')
        check(/^3\.\d+\.\d+$/.test(gis), 'extension')
        console.log('U80 PG17.6 PostGIS',gis)
        const before = publicDump('postgres')
        const protect = db => check(publicDump(db) === before, 'public changed')
        backup('postgres','before.dump')
        sql('CREATE DATABASE trial TEMPLATE postgres')
        sql('GRANT CREATE ON DATABASE postgres,trial TO u80_import')
        const trial = input => sql(input,'trial')
        const importOnce = (file,db) => {
          if (sql("SELECT to_regnamespace('urbanmicro') IS NULL",db) !== 't') return false
          sql('GRANT USAGE ON SCHEMA extensions TO u80_import',db)
          restore(file,db,{...privateRestore,role:'u80_import'})
          check(sql("SELECT nspowner::regrole FROM pg_namespace WHERE nspname='urbanmicro'",db) === 'u80_import','owner')
          return true
        }
        stage = 'original schema'
        check(importOnce(schema,'trial'), 'import')
        compare17(trial,baseline,gis)
        protect('trial')
        stage = 'duplicate and triggers'
        check(!importOnce(schema,'trial'), 'duplicate')
        trial(probe)
        compare17(trial,baseline,gis)
        protect('trial')
        console.log('U80 original inventory, public, duplicate guard and rolled-back trigger probes OK')

        if (app) {
          stage = 'prepare fixtures'
          source.sql('CREATE DATABASE fixtures TEMPLATE postgres')
          const fixture = input => source.sql(input,'fixtures')
          fixture(role)
          grantApp(fixture)
          const serve = (cluster,db,run) => cluster.serve(db,run,{privateSchema:true,appRole})
          const sample = await serve(source,'fixtures',url => app.seed(url,step))
          stage = 'nonempty restore'
          check(/^[0-9a-f-]{36}$/.test(sample.id),'fixture id')
          fixture(`SET search_path=urbanmicro,extensions;
            UPDATE prj_project SET bbox=ST_MakeEnvelope(115,28,116,29,4326) WHERE id='${sample.id}'`)
          const expected = lines(fixture(inventory))
          source.backup('fixtures','fixtures.dump',privateRestore)
          check(importOnce(join(source.dir,'fixtures.dump'),'postgres'), 'fixture import')
          compare17(sql,expected,gis)
          protect('postgres')
          stage = 'spatial'
          const spatial = 'SET search_path=urbanmicro,extensions; SET enable_seqscan=off; '
          const query = 'SELECT count(*) FROM prj_project WHERE bbox && ST_MakeEnvelope(115.5,28.5,116.5,29.5,4326)'
          check(sql(spatial + query) === '1' && sql(spatial+'EXPLAIN '+query).includes('idx_project_bbox'), 'GiST')
          check(sql(spatial + query.replace('115.5,28.5,116.5,29.5','0,0,1,1')) === '0','disjoint')
          console.log('U80 enriched inventory, EWKB and GiST OK')
          grantApp(sql)
          stage = 'start target app'
          await serve(target,'postgres',url => app.verify(url,sql,sample,step))
          protect('postgres')
          compare17(trial,baseline,gis)
        }

        stage = 'independent PG17 fallback'
        restore('before.dump','fallback')
        protect('fallback')
        check(sql("SELECT to_regnamespace('urbanmicro') IS NULL",'fallback') === 't','fallback schema')
        console.log('U80 PG17 pre-import public restored independently')
      },pg17)
      stage = 'independent PG18 fallback'
      source.sql('CREATE DATABASE fallback TEMPLATE template0')
      source.restore(full,'fallback',privateRestore)
      check(lines(source.sql(inventory,'fallback')).join('\n') === baseline.join('\n'),'fallback')
      verifySource()
      inputs(directory)
      console.log('U80 PG18 fallback, original and input checksums OK')
    },pg18)
  } catch (error) {
    // Never log command arguments, SQL, records, credentials or browser diagnostics.
    const line = error.stack?.match(/u80\.mjs:(\d+)/)?.[1]
    console.error('U80 failed at',stage,'line',line ?? '-',error.name,error.status ?? '')
    process.exitCode = 1
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) await rehearse(process.argv[2])
