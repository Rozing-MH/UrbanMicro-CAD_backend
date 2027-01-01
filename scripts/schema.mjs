import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { sections, scenes, upgradeCatalog } from './catalog.mjs'
export { sections, scenes, upgradeCatalog }

const readSql = name => readFileSync(new URL(`./sql/${name}.sql`, import.meta.url), 'utf8')
  .replaceAll('\r\n', '\n').trimEnd()
const extensions = readSql('extensions')
const schema = readSql('schema') + '\n'
const seed = sections + scenes
export const ddl = extensions + '\n\n' + schema
export const init = ddl + seed
// Fresh private schema only. Leave existing Supabase schemas and extension ownership untouched.
// Retain the empty lines left by the two omitted extensions for byte-compatible exports.
export const privateInit = `CREATE SCHEMA urbanmicro;
REVOKE ALL ON SCHEMA urbanmicro FROM PUBLIC;
SET LOCAL search_path=urbanmicro,extensions,public;
` + '\n\n\n' + schema + seed
// Historical CLI alias. Always upgrade the catalog and its references together.
export const upgradeSections = upgradeCatalog
export const upgrade = readSql('upgrade-shared')
if (!extensions.includes('CREATE EXTENSION IF NOT EXISTS postgis;') || /CREATE\s+EXTENSION/i.test(privateInit)
    || !schema.includes('CREATE TRIGGER trg_project_version_increment')
    || /INSERT\s+INTO/i.test(ddl) || /INSERT\s+INTO\s+sys_user/i.test(init)
    || !init.includes('INSERT INTO prj_template') || !upgrade.includes('REFERENCES sys_user(id) ON DELETE RESTRICT')) {
  throw Error('Expected V2.7 DDL, templates without users and V2.6 upgrade')
}

// Only generate reviewable files. No database connection or implicit migration.
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [, , mode, path] = process.argv
  const scripts = new Map([['init', init], ['init-private', privateInit], ['upgrade-shared', upgrade], ['upgrade-sections', upgradeSections], ['upgrade-catalog', upgradeCatalog]])
  if (!scripts.has(mode) || !path) {
    throw Error('Usage: node scripts/schema.mjs <init|init-private|upgrade-shared|upgrade-catalog|upgrade-sections> <new-file.sql>')
  }
  writeFileSync(path, scripts.get(mode) + '\n', { flag: 'wx' })
}
