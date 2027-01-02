// Local PostgreSQL 18 rehearsal for reviewed, trusted archives from the offline copy.
// No connection options: withCluster creates and stops its own loopback-only instance.
import { createHash } from 'node:crypto'
import { createReadStream, readFileSync, realpathSync } from 'node:fs'
import { join } from 'node:path'
import { withCluster } from './p01.mjs'

const readSql = name => readFileSync(new URL(`./sql/u78-${name}.sql`, import.meta.url), 'utf8')
// pg_restore renders SET search_path TO 'urbanmicro', 'extensions' with a space
// in proconfig. Only accept this exact spelling variation, still compare pg_get_functiondef.
const normalize = text => text.replaceAll('\r\n', '\n').trim()
  .replaceAll('|{"search_path=urbanmicro, extensions"}|', '|{"search_path=urbanmicro,extensions"}|')
const inventory = readSql('inventory')
const probe = readSql('probe')
let stage = 'read trusted local inputs'

async function rehearse(directory) {
  const file = name => realpathSync(join(directory, name))
  stage = 'verify backup checksums'
  const manifest = readFileSync(file('SHA256SUMS'), 'ascii').trim().split(/\r?\n/)
  for (const name of ['baseline.txt', 'full.dump', 'urbanmicro.dump']) {
    const hash = createHash('sha256')
    for await (const chunk of createReadStream(file(name))) hash.update(chunk)
    if (!manifest.includes(hash.digest('hex').toUpperCase() + '  ' + name)) throw Error('checksum mismatch')
  }
  stage = 'verify inventory baseline'
  const expected = normalize(readFileSync(file('baseline.txt'), 'utf8'))
  const full = file('full.dump')
  const schema = file('urbanmicro.dump')
  if (!expected.includes('public_usage|f') || expected.split('\n').filter(s => /^trigger\|[^|]+\|O\|/.test(s)).length !== 7)
    throw Error('unexpected baseline')

  stage = 'create temporary cluster'
  await withCluster(async ({sql, restore}) => {
    function compare(db) {
      const actual = normalize(sql(inventory, db))
      if (actual !== expected) {
        const lines = actual.split('\n')
        const index = expected.split('\n').findIndex((line, i) => line !== lines[i])
        stage += ` (inventory line ${index < 0 ? expected.split('\n').length + 1 : index + 1})`
        throw Error('inventory mismatch')
      }
    }
    function importArchive(db, archive) {
      if (sql("SELECT to_regnamespace('urbanmicro') IS NULL", db) !== 't') return false
      // Existing database, one transaction, no original owners or ACLs.
      restore(archive, db, {privateSchema:true})
      return true
    }
    function checkTrial() {
      compare('trial')
      if (sql('SELECT id FROM public.keep_me', 'trial') !== '78') throw Error('unrelated table changed')
    }

    stage = 'restore database'
    sql('CREATE DATABASE recovered TEMPLATE template0')
    if (!importArchive('recovered', full)) throw Error('schema exists')
    compare('recovered')
    console.log('U78 database restore OK')

    stage = 'restore private schema'
    sql('CREATE DATABASE trial TEMPLATE template0')
    sql(`CREATE SCHEMA extensions;
         CREATE EXTENSION postgis SCHEMA extensions;
         CREATE TABLE public.keep_me(id integer);
         INSERT INTO public.keep_me VALUES (78);`, 'trial', true)
    if (!importArchive('trial', schema)) throw Error('schema exists')
    checkTrial()
    stage = 'block duplicate schema'
    if (importArchive('trial', schema)) throw Error('duplicate import')
    checkTrial()
    console.log('U78 schema restore, unrelated table and duplicate guard OK')

    stage = 'test limited role and triggers'
    sql('\\set VERBOSITY verbose\n' + probe, 'trial')
    checkTrial()
    console.log('U78 references, role, seven triggers and transaction rollback OK')

    stage = 'recover pre-migration state in another database'
    sql('CREATE DATABASE fallback TEMPLATE template0')
    if (!importArchive('fallback', full)) throw Error('schema exists')
    compare('fallback')
    checkTrial()
    console.log('U78 independent fallback OK')
    stage = 'stop temporary cluster'
  })
}

if (process.argv.length !== 3) {
  console.error('Usage: node scripts/u78.mjs <trusted-local-backup-directory>')
  process.exitCode = 1
} else {
  try {
    await rehearse(process.argv[2])
  } catch (error) {
    // Child process diagnostics may include row contents, paths or connection information.
    const diagnostic = String(error.stderr ?? '')
    const code = diagnostic.match(/(?:ERROR|FATAL):\s+([0-9A-Z]{5}):/)?.[1]
    const line = diagnostic.match(/inline_code_block line (\d+)/)?.[1]
    console.error(`U78 failed: ${stage}${code ? ' SQLSTATE ' + code : ''}${line ? ' probe line ' + line : ''}`)
    process.exitCode = 1
  }
}
