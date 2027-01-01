import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { cpSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { ddl, init, privateInit, sections, scenes, upgrade, upgradeCatalog, upgradeSections } from './schema.mjs'

test('V2.7 shares tables and catalog across both installations, with explicit extension ownership', () => {
  assert.match(ddl, /CREATE EXTENSION IF NOT EXISTS postgis;/)
  assert.match(ddl, /CREATE EXTENSION IF NOT EXISTS "uuid-ossp";/)
  assert.equal((ddl.match(/CREATE TABLE /g) ?? []).length, 5)
  assert.doesNotMatch(ddl, /INSERT INTO/i)
  assert.equal(init, ddl + sections + scenes)
  assert.match(privateInit, /^CREATE SCHEMA urbanmicro;\s+REVOKE ALL ON SCHEMA urbanmicro FROM PUBLIC;\s+SET LOCAL search_path=urbanmicro,extensions,public;/)
  assert.doesNotMatch(privateInit, /CREATE EXTENSION/i)
  assert.ok(privateInit.endsWith(init.slice(init.indexOf('CREATE TYPE'))))
  assert.equal(upgrade, 'ALTER TABLE prj_template ADD COLUMN user_id BIGINT REFERENCES sys_user(id) ON DELETE RESTRICT;')
  assert.equal(upgradeSections, upgradeCatalog)
})

test('CLI works from scripts alone and ignores conflicting design text', t => {
  const root = mkdtempSync(join(tmpdir(), 'urban-schema-'))
  t.after(() => rmSync(root, {recursive:true, force:true}))
  const scripts = join(root, 'scripts')
  mkdirSync(scripts)
  for (const input of ['schema.mjs','sql','catalog.mjs','catalog','legacy-scenes.sql','legacy-century.json']) {
    cpSync(new URL(input, import.meta.url), join(scripts,input), {recursive:true})
  }
  const generate = (mode, file) => execFileSync(process.execPath, [join(scripts,'schema.mjs'), mode, file],
    {cwd:root, stdio:'pipe', windowsHide:true})
  const modes = {init, 'init-private':privateInit, 'upgrade-shared':upgrade,
    'upgrade-catalog':upgradeCatalog, 'upgrade-sections':upgradeSections}
  const sqlInputs = ['legacy-scenes.sql', ...readdirSync(join(scripts,'sql')).map(name => join('sql',name))]
  for (const [layout, eol] of [['missing', '\n'], ['changed', '\r\n']]) {
    // Git archives on Windows may have CRLF even when the working copy uses LF.
    for (const input of sqlInputs) {
      const path = join(scripts,input)
      writeFileSync(path, readFileSync(path,'utf8').replace(/\r?\n/g, eol))
    }
    if (layout === 'changed') {
      const docs = join(root, 'docs', '开发设计文档')
      mkdirSync(docs, {recursive:true})
      writeFileSync(join(docs, '数据库设计文档.md'), '## 建库示意\nALTER TABLE prj_template ADD COLUMN user_id TEXT;')
    }
    for (const [mode, expected] of Object.entries(modes)) {
      const file = layout + '-' + mode + '.sql'
      generate(mode, file)
      assert.ok(readFileSync(join(root,file),'utf8') === expected + '\n', file)
    }
  }
  assert.throws(() => generate('init','missing-upgrade-shared.sql'), /EEXIST/)
  assert.equal(readFileSync(join(root,'missing-upgrade-shared.sql'),'utf8'), upgrade + '\n')
  assert.throws(() => generate('unknown','unknown.sql'), /Usage:/)
})
