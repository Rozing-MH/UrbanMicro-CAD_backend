import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { existsSync, mkdtempSync, realpathSync, unlinkSync, writeFileSync } from 'node:fs'
import { rm } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'
import { once } from 'node:events'
import { ddl, upgrade, sections } from './schema.mjs'

export async function port() {
  const server = createServer().listen(0, '127.0.0.1')
  await once(server, 'listening')
  const { port } = server.address()
  server.close()
  await once(server, 'close')
  return port
}

export async function withP01Backend(run, { prod = false, shortSession = false } = {}) {
  return withCluster(async ({sql, serve}) => {
    sql(ddl)
    console.log('PostgreSQL | PostGIS', sql('SELECT current_setting(\'server_version\'), postgis_lib_version();'))
    // Rehearse the documented upgrade on a legacy-shaped copy, leaving the fresh DDL intact.
    if (sql(`
      BEGIN;
      CREATE SCHEMA legacy;
      SET LOCAL search_path = legacy, public;
      CREATE TABLE legacy.prj_template (LIKE public.prj_template INCLUDING DEFAULTS);
      ALTER TABLE legacy.prj_template DROP COLUMN user_id;
      INSERT INTO legacy.prj_template (name,category,snapshot_data) VALUES ('legacy','DIAMOND','{"topology":{}}');
      ${upgrade}
      SELECT count(*) FROM legacy.prj_template WHERE name='legacy' AND user_id IS NULL;
      ROLLBACK;
    `) !== '1') throw Error('Legacy template upgrade failed')
    // Project-only suites still draw roads. Supply the same idempotent system catalog without seeding scenes.
    sql(sections,'postgres',true)
    return serve('postgres', url => run(url, sql), {prod, shortSession})
  })
}

// Every command connects to this disposable loopback cluster, including restores.
export async function withCluster(exercise, bin = process.env.PG_BIN) {
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
    !/^(PG|SPRING_|SERVER_|JWT_|CORS_|REDIS_|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS)/i.test(key)))
  const dir = mkdtempSync(join(realpathSync(tmpdir()), 'urban-p01-'))
  const data = join(dir, 'pg')
  const secret = randomBytes(32).toString('hex')
  const pg = (cmd, args, input) => execFileSync(bin ? join(bin, cmd) : cmd, args, {
    // On Windows the postmaster can inherit pg_ctl's pipes and keep execFileSync waiting.
    stdio: cmd === 'pg_ctl' ? 'ignore' : 'pipe',
    cwd: dir, windowsHide: true, encoding: 'utf8', maxBuffer: 16*1024*1024, input, env: { ...env, PGCLIENTENCODING:'UTF8', PGPASSWORD:secret },
  })
  try {
    writeFileSync(join(dir, 'pw'), secret + '\n', { mode: 0o600 })
    pg('initdb', ['-D', data, '-U', 'p01', '-A', 'scram-sha-256', '--pwfile=pw', '-E', 'UTF8', '--locale=C'])
    unlinkSync(join(dir, 'pw'))
    const dbPort = await port()
    pg('pg_ctl', ['-D', data, '-o', '-h 127.0.0.1 -p ' + dbPort, '-l', join(dir,'pg.log'), '-w', 'start'])
    const connection = ['-w', '-h', '127.0.0.1', '-p', String(dbPort), '-U', 'p01']
    const sql = (input, database = 'postgres', atomic = false) =>
      pg('psql', [...connection, '-XqAt', '-v', 'ON_ERROR_STOP=1', ...(atomic ? ['-1', '-f', '-'] : []), '-d', database], input).trim()
    function backup(database, file, {privateSchema=false}={}) {
      pg('pg_dump', [...connection, ...(privateSchema ? ['--schema=urbanmicro','--no-owner','--no-acl'] : []), '-Fc', '-f', file, database])
      pg('pg_restore', ['--list', file])
    }
    function restore(file, database, {privateSchema=false, role}={}) {
      if (!privateSchema) pg('createdb', [...connection, '-T', 'template0', database])
      pg('pg_restore', [...connection, ...(privateSchema ? ['--no-owner','--no-acl'] : []),
        ...(role ? ['--role',role] : []), '--exit-on-error', '--single-transaction', '-d', database, file])
    }
    const publicDump = database => pg('pg_dump', [...connection, '--schema=public', database])
      .replace(/^\\(un)?restrict [A-Za-z0-9]+\r?$/gm, '')
    const serve = (database, run, options) =>
      withApp({database, dbPort, dir, env, secret}, run, options)
    return await exercise({sql, backup, restore, serve, publicDump, dir})
  } finally {
    if (existsSync(join(data,'postmaster.pid'))) pg('pg_ctl', ['-D',data,'-m','fast','-w','stop'])
    if (resolve(dir) === realpathSync(dir) && dir.startsWith(join(realpathSync(tmpdir()), 'urban-p01-'))) {
      // Windows can hold the working directory briefly after pg_ctl reports shutdown.
      await rm(dir, {recursive:true, maxRetries:12, retryDelay:150})
      console.log('P01 temporary cluster removed')
    }
  }
}

async function withApp({database, dbPort, dir, env, secret}, run, {prod = true, jarPath, privateSchema = false, shortSession = false, shared, appRole} = {}) {
  const jar = realpathSync(jarPath || process.env.P01_JAR || new URL('../target/urbanmicro-cad-backend-0.1.0.jar', import.meta.url))
  let java
  try {
    const apiPort = await port()
    const url = 'http://127.0.0.1:' + apiPort
    java = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=' + apiPort,
      '--spring.profiles.active=' + (shared ? 'prod,redis' : prod ? 'prod' : 'p01'), '--spring.config.location=classpath:/application.yml',
      ...(shortSession ? ['--app.jwt.expires-minutes=1'] : []),
      '--spring.datasource.url=jdbc:postgresql://127.0.0.1:' + dbPort + '/' + database +
        (privateSchema ? '?currentSchema=urbanmicro,extensions' : ''), '--spring.datasource.username=' + (appRole?.name ?? 'p01'),
    ], { cwd:dir, windowsHide:true, env: {
      ...env, SPRING_DATASOURCE_PASSWORD:appRole?.password ?? secret, JWT_SECRET:shared?.jwt ?? randomBytes(48).toString('hex'),
      ...(shared && {
        SPRING_DATA_REDIS_HOST:'127.0.0.1', SPRING_DATA_REDIS_PORT:String(shared.port),
        SPRING_DATA_REDIS_PASSWORD:shared.password, CORS_ALLOWED_ORIGINS:shared.origin,
      }),
    } })
    let startupError
    java.on('error', err => { startupError = err })
    let logs = ''
    for (const stream of [java.stdout,java.stderr]) stream.on('data', chunk => { logs = (logs + chunk).slice(-32000) })
    try {
      for (let i=0; i<120 && !startupError && java.exitCode === null; i++) {
        if (logs.includes('Started ') && (await fetch(url + '/actuator/health', {signal:AbortSignal.timeout(2000)}).catch(() => null))?.ok) {
          return await run(url)
        }
        await sleep(500)
      }
      throw startupError ?? Error('Spring Boot startup failed')
    } catch (err) {
      if (!appRole) console.error(logs.split('\n').filter(l => /Caused by:| ERROR |Exception:/.test(l)).slice(-5).join('\n'))
      throw err
    }
  } finally {
    if (java?.pid && java.exitCode === null) {
      const exit = once(java, 'exit')
      java.kill()
      await exit
    }
  }
}
