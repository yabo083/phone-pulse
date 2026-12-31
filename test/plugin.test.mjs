import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

// Note: index.mjs imports @chatluna/schema and @chatluna/tool (peerDependencies provided by ChatLuna host).
// Here we validate pure contract invariants and syntax/structure without requiring host runtime installation.

const root = resolve(import.meta.dirname, '..')
const indexSource = readFileSync(resolve(root, 'index.mjs'), 'utf8')
const clientSource = readFileSync(resolve(root, 'web/client.js'), 'utf8')
const pkg = JSON.parse(readFileSync(resolve(root, 'package.json'), 'utf8'))

test('package.json exports and files are properly configured for npm', () => {
  assert.equal(pkg.name, 'chatluna-plugin-phone-status')
  assert.equal(pkg.type, 'module')
  assert.equal(pkg.main, 'index.mjs')
  assert.ok(pkg.files.includes('index.mjs'))
  assert.ok(pkg.files.includes('web/client.js'))
  assert.equal(pkg.publishConfig?.access, 'public')
  assert.ok(pkg.repository?.url?.includes('yabo083/phone-pulse'))
})

test('index.mjs declares expected plugin exports and HTTP routes', () => {
  assert.match(indexSource, /export const name = ['"]chatluna-phone-status['"]/)
  assert.match(indexSource, /export const Config = Schema\.object/)
  assert.match(indexSource, /export function apply\(ctx, config\)/)
  assert.match(indexSource, /\/phone\/v1\/ingest/)
  assert.match(indexSource, /\/phone\/v1\/ping/)
  assert.match(indexSource, /\/phone\/v1\/status/)
  assert.match(indexSource, /\/phone\/v1\/history/)
})

test('index.mjs contains no hardcoded personal paths', () => {
  assert.doesNotMatch(indexSource, /\/root\/chatluna/)
  assert.doesNotMatch(indexSource, /bren9np/)
  assert.doesNotMatch(indexSource, /192\.168\.0\.107/)
})

test('web/client.js exports default WebUI widget plugin', () => {
  assert.match(clientSource, /export default function apply\(ctx\)/)
  assert.match(clientSource, /id:\s*['"]phone\.status['"]/)
  assert.match(clientSource, /useLive\(['"]phone\.status['"]\)/)
})
