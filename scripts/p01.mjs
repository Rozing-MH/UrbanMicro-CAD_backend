import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { existsSync, mkdtempSync, readFileSync, realpathSync, rmSync, unlinkSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'
import { once } from 'node:events'

async function port() {
  const server = createServer().listen(0, '127.0.0.1')
  await once(server, 'listening')
  const { port } = server.address()
  server.close()
  await once(server, 'close')
  return port
}

// No external database or service URL is accepted. Only use the schema, never seed accounts.
export async function withP01Backend(run, { prod = false } = {}) {
  const jar = realpathSync(process.env.P01_JAR || new URL('../target/urbanmicro-cad-backend-0.1.0.jar', import.meta.url))
  const design = readFileSync(new URL('../docs/开发设计文档/数据库设计文档.md', import.meta.url), 'utf8')
  const start = design.indexOf('CREATE EXTENSION IF NOT EXISTS postgis;', design.indexOf('## 7. 完整建库脚本'))
  const end = design.indexOf('-- 6. 初始化数据', start)
  const schema = design.slice(start, end)
  if (start < 0 || end < start || !schema.includes('CREATE TRIGGER trg_project_version_increment') || /INSERT INTO/i.test(schema)) {
    throw Error('Expected PostgreSQL DDL without seed data')
  }
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
    !/^(PG|SPRING_|SERVER_|JWT_|CORS_|REDIS_|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS)/i.test(key)))
  const dir = mkdtempSync(join(realpathSync(tmpdir()), 'urban-p01-'))
  const data = join(dir, 'pg')
  const secret = randomBytes(32).toString('hex')
  const pg = (cmd, args, input) => execFileSync(process.env.PG_BIN ? join(process.env.PG_BIN, cmd) : cmd, args, {
    // On Windows the postmaster can inherit pg_ctl's pipes and keep execFileSync waiting.
    stdio: cmd === 'pg_ctl' ? 'ignore' : 'pipe',
    cwd: dir, windowsHide: true, encoding: 'utf8', input, env: { ...env, PGCLIENTENCODING:'UTF8', PGPASSWORD:secret },
  })
  let java
  try {
    writeFileSync(join(dir, 'pw'), secret + '\n', { mode: 0o600 })
    pg('initdb', ['-D', data, '-U', 'p01', '-A', 'scram-sha-256', '--pwfile=pw', '-E', 'UTF8', '--locale=C'])
    unlinkSync(join(dir, 'pw'))
    const dbPort = await port()
    pg('pg_ctl', ['-D', data, '-o', '-h 127.0.0.1 -p ' + dbPort, '-l', join(dir,'pg.log'), '-w', 'start'])
    const sql = input => pg('psql', ['-XqAtw', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', String(dbPort), '-U', 'p01', '-d', 'postgres'], input).trim()
    sql(schema)
    console.log('PostgreSQL | PostGIS', sql('SELECT current_setting(\'server_version\'), postgis_lib_version();'))
    // Rehearse the documented upgrade on a legacy-shaped copy, leaving the fresh DDL intact.
    const migration = design.match(/^ALTER TABLE prj_template ADD COLUMN user_id [^;]+;/m)?.[0]
    if (!migration || sql(`
      BEGIN;
      CREATE SCHEMA legacy;
      SET LOCAL search_path = legacy, public;
      CREATE TABLE legacy.prj_template (LIKE public.prj_template INCLUDING DEFAULTS);
      ALTER TABLE legacy.prj_template DROP COLUMN user_id;
      INSERT INTO legacy.prj_template (name,category,snapshot_data) VALUES ('legacy','DIAMOND','{"topology":{}}');
      ${migration}
      SELECT count(*) FROM legacy.prj_template WHERE name='legacy' AND user_id IS NULL;
      ROLLBACK;
    `) !== '1') throw Error('Legacy template upgrade failed')
    const apiPort = await port()
    const url = 'http://127.0.0.1:' + apiPort
    java = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=' + apiPort,
      prod ? '--spring.profiles.active=prod' : '--spring.profiles.active=p01', '--spring.config.location=classpath:/application.yml',
      '--spring.datasource.url=jdbc:postgresql://127.0.0.1:' + dbPort + '/postgres', '--spring.datasource.username=p01',
    ], { cwd:dir, windowsHide:true, env: { ...env, SPRING_DATASOURCE_PASSWORD:secret, JWT_SECRET:randomBytes(48).toString('hex') } })
    let startupError
    java.on('error', err => { startupError = err })
    let logs = ''
    for (const stream of [java.stdout,java.stderr]) stream.on('data', chunk => { logs = (logs + chunk).slice(-32000) })
    try {
      for (let i=0; i<120 && !startupError && java.exitCode === null; i++) {
        if (logs.includes('Started ') && (await fetch(url + '/actuator/health', {signal:AbortSignal.timeout(2000)}).catch(() => null))?.ok) {
          return await run(url, sql)
        }
        await sleep(500)
      }
      throw startupError ?? Error('Spring Boot startup failed')
    } catch (err) {
      console.error(logs.split('\n').filter(l => /Caused by:| ERROR |Exception:/.test(l)).slice(-5).join('\n'))
      throw err
    }
  } finally {
    if (java?.pid && java.exitCode === null) {
      const exit = once(java, 'exit')
      java.kill()
      await exit
    }
    if (existsSync(join(data,'postmaster.pid'))) pg('pg_ctl', ['-D',data,'-m','fast','-w','stop'])
    if (resolve(dir) === realpathSync(dir) && dir.startsWith(join(realpathSync(tmpdir()), 'urban-p01-'))) {
      rmSync(dir, {recursive:true, maxRetries:5})
      console.log('P01 temporary cluster removed')
    }
  }
}
