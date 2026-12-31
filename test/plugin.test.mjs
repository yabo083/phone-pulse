import test from 'node:test'
import assert from 'node:assert/strict'
import {
  chmodSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync
} from 'node:fs'
import { extname, join, relative, resolve, sep } from 'node:path'
import { tmpdir } from 'node:os'
import {
  cleanEvent,
  clockOf,
  dayOf,
  dayOffset,
  headerOf,
  keyOf,
  localMs,
  mergeDaily,
  queryOf,
  readBounded,
  resolveToken
} from '../lib/core.mjs'

// Note: index.mjs imports @chatluna/schema and @chatluna/tool (peerDependencies provided by ChatLuna host).
// Pure logic lives in lib/core.mjs so behavior can be tested without host runtime installation.

const root = resolve(import.meta.dirname, '..')
const indexSource = readFileSync(resolve(root, 'index.mjs'), 'utf8')
const coreSource = readFileSync(resolve(root, 'lib/core.mjs'), 'utf8')
const clientSource = readFileSync(resolve(root, 'web/client.js'), 'utf8')
const pkg = JSON.parse(readFileSync(resolve(root, 'package.json'), 'utf8'))

const TZ = 'Asia/Shanghai'
// 2027-01-01 12:00:00 +08:00
const NOW = Date.UTC(2027, 0, 1, 4, 0, 0)
const MINUTE = 60 * 1000
const HOUR = 60 * MINUTE
const DAY = 24 * HOUR

test('package.json exports, files, repository and check script are configured', () => {
  assert.equal(pkg.name, 'chatluna-plugin-phone-status')
  assert.equal(pkg.type, 'module')
  assert.equal(pkg.main, 'index.mjs')
  assert.equal(pkg.exports?.['.'], './index.mjs')
  assert.ok(pkg.files.includes('index.mjs'))
  assert.ok(pkg.files.includes('lib/core.mjs'))
  assert.ok(pkg.files.includes('web/client.js'))
  assert.match(pkg.scripts.check, /node --check index\.mjs/)
  assert.match(pkg.scripts.check, /node --check lib\/core\.mjs/)
  assert.match(pkg.scripts.check, /node --check web\/client\.js/)
  assert.equal(pkg.publishConfig?.access, 'public')
  assert.ok(pkg.repository?.url?.includes('yabo083/phone-pulse'))
})

test('index.mjs keeps plugin exports, routes and delegates pure logic to core', () => {
  assert.match(indexSource, /export const name = ['"]chatluna-phone-status['"]/)
  assert.match(indexSource, /export const inject = \[/)
  assert.match(indexSource, /export const Config = Schema\.object/)
  assert.match(indexSource, /export function apply\(ctx, config\)/)
  for (const route of ['/phone/v1/ingest', '/phone/v1/ping', '/phone/v1/status', '/phone/v1/history']) {
    assert.ok(indexSource.includes(route), `missing route ${route}`)
  }
  assert.match(indexSource, /from '\.\/lib\/core\.mjs'/)
  for (const fn of [
    'cleanEvent',
    'dayOf',
    'clockOf',
    'dayOffset',
    'localMs',
    'mergeDaily',
    'keyOf',
    'readBounded',
    'resolveToken',
    'headerOf',
    'queryOf'
  ]) {
    assert.doesNotMatch(indexSource, new RegExp(`function ${fn}\\(`), `${fn} should not be redefined in index.mjs`)
  }
  assert.doesNotMatch(indexSource, /hour12:\s*false/)
})

test('lib/core.mjs has no host peer dependency imports and uses h23 hours', () => {
  assert.doesNotMatch(coreSource, /from ['"]@chatluna\//)
  assert.doesNotMatch(coreSource, /import\(['"]@chatluna\//)
  assert.doesNotMatch(coreSource, /hour12:\s*false/)
  assert.match(coreSource, /hourCycle: 'h23'/)
})

test('web/client.js keeps the default WebUI widget entry', () => {
  assert.match(clientSource, /export default function apply\(ctx\)/)
  assert.match(clientSource, /id:\s*['"]phone\.status['"]/)
  assert.match(clientSource, /useLive\(['"]phone\.status['"]\)/)
})

// ---- readBounded：脏载荷与流式超限 -----------------------------------------

test('readBounded rejects oversized declared content-length without touching the body', async () => {
  let readerCalls = 0
  const body = new ReadableStream({
    pull(controller) {
      controller.enqueue(new Uint8Array(4096))
    }
  })
  const originalGetReader = body.getReader.bind(body)
  body.getReader = (...args) => {
    readerCalls += 1
    return originalGetReader(...args)
  }
  const req = { headers: new Headers({ 'content-length': String(100 * 1024) }), body }
  await assert.rejects(readBounded(req, 64 * 1024), (error) => error.message === 'body-too-large')
  assert.equal(readerCalls, 0)

  const plainReq = { headers: { 'Content-Length': String(64 * 1024 + 1) }, body }
  await assert.rejects(readBounded(plainReq, 64 * 1024), (error) => error.message === 'body-too-large')
  assert.equal(readerCalls, 0)
})

test('readBounded streaming 64KB+ payload rejects and cancels early instead of draining', async () => {
  const CHUNK = 4096
  const MAX_PULLS = 100 // 400KB safety cap so a broken implementation fails instead of hanging
  let pulls = 0
  let cancelled = false
  let enqueuedBytes = 0
  const stream = new ReadableStream({
    pull(controller) {
      if (pulls >= MAX_PULLS) {
        controller.close()
        return
      }
      pulls += 1
      enqueuedBytes += CHUNK
      controller.enqueue(new Uint8Array(CHUNK))
    },
    cancel() {
      cancelled = true
    }
  })
  await assert.rejects(
    readBounded({ headers: new Headers(), body: stream }, 64 * 1024),
    (error) => error.message === 'body-too-large'
  )
  assert.equal(cancelled, true)
  // 64KB / 4KB = 16 块恰好等于上限，第 17 块超限即取消；允许极少量预取误差。
  assert.ok(pulls >= 17, `expected at least 17 pulls, got ${pulls}`)
  assert.ok(pulls <= 20, `expected early cancel, got ${pulls} pulls`)
  assert.ok(enqueuedBytes <= 20 * CHUNK)
})

test('readBounded returns decoded body within limit and empty string when body is absent', async () => {
  const stream = new ReadableStream({
    start(controller) {
      controller.enqueue(new TextEncoder().encode('{"ok":'))
      controller.enqueue(new TextEncoder().encode('true}'))
      controller.close()
    }
  })
  assert.equal(await readBounded({ headers: {}, body: stream }, 1024), '{"ok":true}')
  assert.equal(await readBounded({ headers: {}, body: null }, 1024), '')
})

// ---- cleanEvent ------------------------------------------------------------

const event = (kind, data, extra = {}) => ({ kind, at: NOW, data, ...extra })

test('cleanEvent battery validates level range and optional charging', () => {
  const ok = cleanEvent(event('battery', { level: 0, charging: false }), TZ, NOW)
  assert.deepEqual(ok, {
    kind: 'battery',
    at: NOW,
    day: '2027-01-01',
    value: { level: 0, charging: false }
  })
  assert.deepEqual(cleanEvent(event('battery', { level: 100 }), TZ, NOW).value, { level: 100 })
  assert.deepEqual(cleanEvent(event('battery', { level: 42, charging: 'yes' }), TZ, NOW).value, { level: 42 })
  for (const level of [-1, 101, 99.5 + 0.6, '50', null, NaN, Infinity]) {
    assert.equal(cleanEvent(event('battery', { level }), TZ, NOW), undefined, `level ${String(level)} must reject`)
  }
  // 非整数会被截断
  assert.equal(cleanEvent(event('battery', { level: 55.9 }), TZ, NOW).value.level, 55)
})

test('cleanEvent state keeps whitelisted booleans and drops unknown fields', () => {
  const cleaned = cleanEvent(
    event('state', {
      batterySaver: true,
      dnd: false,
      screenOn: true,
      airplane: false,
      ringer: '  silent  ',
      network: 'wifi',
      unlockedAt: NOW - MINUTE,
      trackingId: 'should-drop',
      evil: { nested: true }
    }),
    TZ,
    NOW
  )
  assert.deepEqual(cleaned.value, {
    dnd: false,
    screenOn: true,
    batterySaver: true,
    airplane: false,
    ringer: 'silent',
    network: 'wifi',
    unlockedAt: NOW - MINUTE
  })
  assert.equal('trackingId' in cleaned.value, false)
  assert.equal('evil' in cleaned.value, false)
  // 类型不符的布尔被丢弃
  assert.deepEqual(cleanEvent(event('state', { batterySaver: true, dnd: 'yes' }), TZ, NOW).value, { batterySaver: true })
  // 全空拒绝
  assert.equal(cleanEvent(event('state', {}), TZ, NOW), undefined)
  assert.equal(cleanEvent(event('state', { bogus: 1, dnd: 'true' }), TZ, NOW), undefined)
})

test('cleanEvent heart accepts 20..250 bpm and rejects out of range', () => {
  assert.deepEqual(cleanEvent(event('heart', { bpm: 20 }), TZ, NOW).value, { bpm: 20 })
  assert.deepEqual(cleanEvent(event('heart', { bpm: 250 }), TZ, NOW).value, { bpm: 250 })
  assert.deepEqual(cleanEvent(event('heart', { bpm: 68 }), TZ, NOW).value, { bpm: 68 })
  for (const bpm of [19, 251, 0, -1, '70', null]) {
    assert.equal(cleanEvent(event('heart', { bpm }), TZ, NOW), undefined, `bpm ${String(bpm)} must reject`)
  }
})

test('cleanEvent sleep validates window, ordering, duration, minutes and stages', () => {
  const end = NOW - HOUR
  const start = end - 8 * HOUR
  const normal = cleanEvent(event('sleep', { start, end }), TZ, NOW)
  assert.equal(normal.kind, 'sleep')
  assert.equal(normal.at, end)
  assert.equal(normal.day, dayOf(end, TZ))
  assert.deepEqual(normal.value, { start, end, minutes: 480 })

  // 缺省 start 回退到 end
  assert.deepEqual(cleanEvent(event('sleep', { end }), TZ, NOW).value, { start: end, end, minutes: 0 })

  // minutes 提供时使用提供值；越界则走回退计算
  assert.equal(cleanEvent(event('sleep', { start, end, minutes: 3 }), TZ, NOW).value.minutes, 3)
  assert.equal(cleanEvent(event('sleep', { start, end, minutes: 2000 }), TZ, NOW).value.minutes, 480)
  assert.equal(cleanEvent(event('sleep', { start, end, minutes: -10 }), TZ, NOW).value.minutes, 480)
  // 回退值 clamp 到 0..1440
  assert.equal(cleanEvent(event('sleep', { start: end, end, minutes: 99999 }), TZ, NOW).value.minutes, 0)

  // start > end 拒绝
  assert.equal(cleanEvent(event('sleep', { start: end + MINUTE, end }), TZ, NOW), undefined)
  // end - start > 24h 拒绝
  assert.equal(cleanEvent(event('sleep', { start: end - 24 * HOUR - 1, end }), TZ, NOW), undefined)
  // 恰好 24h 接受且 minutes = 1440
  assert.equal(cleanEvent(event('sleep', { start: end - 24 * HOUR, end }), TZ, NOW).value.minutes, 1440)

  // end 越界（过去 36 天 / 未来 20 分钟）拒绝
  assert.equal(cleanEvent(event('sleep', { end: NOW - 36 * DAY }), TZ, NOW), undefined)
  assert.equal(cleanEvent(event('sleep', { end: NOW + 20 * MINUTE }), TZ, NOW), undefined)
  // 显式 start 越界拒绝
  assert.equal(cleanEvent(event('sleep', { start: NOW - 36 * DAY, end }), TZ, NOW), undefined)

  // stages 上限 8 且字段裁剪
  const stages = Array.from({ length: 10 }, (_, index) => ({
    stage: `s${index}`,
    minutes: 10 + index,
    junk: true
  }))
  const trimmed = cleanEvent(event('sleep', { start, end, stages }), TZ, NOW).value.stages
  assert.equal(trimmed.length, 8)
  assert.deepEqual(trimmed[0], { stage: 's0', minutes: 10 })
  assert.deepEqual(Object.keys(trimmed[0]).sort(), ['minutes', 'stage'])

  // 非法 stage 被丢弃
  const dirty = cleanEvent(
    event('sleep', {
      start,
      end,
      stages: [null, 'x', { stage: '', minutes: 10 }, { stage: 'deep', minutes: -1 }, { stage: 'rem', minutes: 30 }]
    }),
    TZ,
    NOW
  ).value.stages
  assert.deepEqual(dirty, [{ stage: 'rem', minutes: 30 }])

  // 全部 stage 非法则不产生 stages 字段
  assert.equal(
    'stages' in cleanEvent(event('sleep', { start, end, stages: [null, { stage: '', minutes: 5 }] }), TZ, NOW).value,
    false
  )
})

test('cleanEvent at window rejects past 35 days and future 10 minutes', () => {
  const data = { level: 50 }
  // 过去 36 天拒绝且不回退成 now
  assert.equal(cleanEvent({ kind: 'battery', at: NOW - 36 * DAY, data }, TZ, NOW), undefined)
  // 未来 20 分钟拒绝
  assert.equal(cleanEvent({ kind: 'battery', at: NOW + 20 * MINUTE, data }, TZ, NOW), undefined)
  // 窗口边界内接受并保留原始时间
  const pastEdge = cleanEvent({ kind: 'battery', at: NOW - 34 * DAY, data }, TZ, NOW)
  assert.equal(pastEdge.at, NOW - 34 * DAY)
  const futureEdge = cleanEvent({ kind: 'battery', at: NOW + 9 * MINUTE, data }, TZ, NOW)
  assert.equal(futureEdge.at, NOW + 9 * MINUTE)
  // 缺省 at 用 now
  const missing = cleanEvent({ kind: 'battery', data }, TZ, NOW)
  assert.equal(missing.at, NOW)
  assert.equal(missing.day, '2027-01-01')
})

test('cleanEvent daily and usage validate real calendar day and sane range', () => {
  const dailyData = { steps: 1200, screenMinutes: 80 }
  const usageData = { apps: [{ name: 'WeChat', minutes: 30 }], totalMinutes: 40 }
  for (const [kind, data] of [['daily', dailyData], ['usage', usageData]]) {
    for (const badDay of ['2026-02-30', '2020-01-01', '2099-01-01', '2027-1-1', '20270101']) {
      assert.equal(
        cleanEvent({ kind, day: badDay, at: NOW, data }, TZ, NOW),
        undefined,
        `${kind} must reject day ${badDay}`
      )
    }
    const ok = cleanEvent({ kind, day: '2026-12-31', at: NOW, data }, TZ, NOW)
    assert.equal(ok.day, '2026-12-31')
    assert.equal(ok.kind, kind)

    // 边界：now 所在本地日前 400 天与后 1 天接受，越界拒绝
    const earliest = dayOffset('2027-01-01', -400)
    const latest = dayOffset('2027-01-01', 1)
    assert.equal(cleanEvent({ kind, day: earliest, at: NOW, data }, TZ, NOW)?.day, earliest)
    assert.equal(cleanEvent({ kind, day: latest, at: NOW, data }, TZ, NOW)?.day, latest)
    assert.equal(cleanEvent({ kind, day: dayOffset('2027-01-01', -401), at: NOW, data }, TZ, NOW), undefined)
    assert.equal(cleanEvent({ kind, day: dayOffset('2027-01-01', 2), at: NOW, data }, TZ, NOW), undefined)
  }
})

// ---- 时区与日算术 ------------------------------------------------------------

test('dayOf/clockOf output local midnight as 00:00 (h23) not 24:00', () => {
  const midnight = Date.UTC(2026, 11, 31, 16, 0, 0) // 2027-01-01 00:00 +08:00
  assert.equal(dayOf(midnight, TZ), '2027-01-01')
  assert.equal(clockOf(midnight, TZ), '00:00')
  // 00:05 也不能变成 24:05
  assert.equal(clockOf(midnight + 5 * MINUTE, TZ), '00:05')
  assert.equal(clockOf(midnight - MINUTE, TZ), '23:59')

  const noon = Date.UTC(2026, 11, 31, 4, 30, 0) // 12:30 +08:00
  assert.equal(dayOf(noon, TZ), '2026-12-31')
  assert.equal(clockOf(noon, TZ), '12:30')

  // localMs 把本地午夜映射回正确的 UTC 时刻
  assert.equal(localMs('2027-01-01', 0, TZ), midnight)
  assert.equal(localMs('2027-01-01', 12, TZ), Date.UTC(2027, 0, 1, 4, 0, 0))
})

test('dayOffset handles month, year and leap boundaries', () => {
  assert.equal(dayOffset('2027-01-01', -1), '2026-12-31')
  assert.equal(dayOffset('2026-12-31', 1), '2027-01-01')
  assert.equal(dayOffset('2026-02-28', 1), '2026-03-01')
  assert.equal(dayOffset('2024-02-28', 1), '2024-02-29')
  assert.equal(dayOffset('2024-03-01', -1), '2024-02-29')
  assert.equal(dayOffset('2026-03-01', -1), '2026-02-28')
  assert.equal(dayOffset('not-a-day', 1), undefined)
})

test('keyOf builds stable idempotency keys per kind', () => {
  assert.equal(keyOf('phone', { kind: 'battery', at: 12345 }), 'phone:battery:12345')
  assert.equal(keyOf('phone', { kind: 'screen', at: 777 }), 'phone:screen:777')
  assert.equal(keyOf('phone', { kind: 'heart', at: 999 }), 'phone:heart:999')
  assert.equal(keyOf('phone', { kind: 'daily', day: '2027-01-01' }), 'phone:daily:2027-01-01')
  assert.equal(keyOf('phone', { kind: 'usage', day: '2027-01-01' }), 'phone:usage:2027-01-01')
  assert.equal(keyOf('phone', { kind: 'sleep', at: 5000, value: { start: 123 } }), 'phone:sleep:123')
})

test('mergeDaily takes max for numeric counters and overwrites non-numbers', () => {
  const previous = { steps: 1200, screenMinutes: 80, unlocks: 10 }
  const merged = mergeDaily(previous, { steps: 900, screenMinutes: 95, unlocks: 12, distanceM: 3000 })
  assert.deepEqual(merged, { steps: 1200, screenMinutes: 95, unlocks: 12, distanceM: 3000 })
  // 原始对象不被修改
  assert.deepEqual(previous, { steps: 1200, screenMinutes: 80, unlocks: 10 })
  // 乱序旧包不回退
  assert.deepEqual(mergeDaily(merged, { steps: 100, screenMinutes: 1, unlocks: 2 }), merged)
  // 非数字字段覆盖，数字字段仍取大
  assert.deepEqual(mergeDaily({ note: 'old', count: 5 }, { note: 'new', count: 3 }), { note: 'new', count: 5 })
  // 数字被非数字覆盖（而不是产生 NaN）
  assert.deepEqual(mergeDaily({ value: 5 }, { value: 'str' }), { value: 'str' })
  assert.deepEqual(mergeDaily({ value: 'str' }, { value: 5 }), { value: 5 })
})

// ---- resolveToken ----------------------------------------------------------

test('resolveToken generates a 48-hex token, reuses it and tightens permissions', () => {
  const dir = mkdtempSync(join(tmpdir(), 'phone-pulse-token-'))
  try {
    const first = resolveToken({ tokenFile: 'token' }, dir)
    assert.match(first, /^[0-9a-f]{48}$/)
    const file = join(dir, 'token')
    assert.equal(readFileSync(file, 'utf8').trim(), first)
    if (process.platform !== 'win32') {
      assert.equal(statSync(file).mode & 0o077, 0)
    }

    // 复用同一值，不重新生成
    const second = resolveToken({ tokenFile: 'token' }, dir)
    assert.equal(second, first)
    assert.equal(readFileSync(file, 'utf8').trim(), first)

    // 已有文件直接读取并收紧到 0600
    const existingFile = join(dir, 'existing')
    writeFileSync(existingFile, 'existing-token-value\n', { mode: 0o644 })
    if (process.platform !== 'win32') chmodSync(existingFile, 0o644)
    const existing = resolveToken({ tokenFile: 'existing' }, dir)
    assert.equal(existing, 'existing-token-value')
    if (process.platform !== 'win32') {
      assert.equal(statSync(existingFile).mode & 0o077, 0)
    }

    // config.token 优先于 tokenFile，且不会创建令牌文件
    const prioritized = resolveToken({ token: '  config-token  ', tokenFile: 'unused' }, dir)
    assert.equal(prioritized, 'config-token')
    assert.throws(() => statSync(join(dir, 'unused')), /ENOENT/)

    // 已有空文件（EEXIST 路径）抛错而不是返回空令牌
    writeFileSync(join(dir, 'empty'), '   \n')
    assert.throws(() => resolveToken({ tokenFile: 'empty' }, dir), /empty/)

    // token / tokenFile 都空抛错
    assert.throws(() => resolveToken({ token: '', tokenFile: '' }, dir), /token or tokenFile/)
    assert.throws(() => resolveToken({ token: '   ' }, dir), /token or tokenFile/)
    assert.throws(() => resolveToken({}, dir), /token or tokenFile/)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

// ---- headerOf / queryOf ----------------------------------------------------

test('headerOf reads Web Headers and plain objects case-insensitively', () => {
  const webReq = { headers: new Headers({ Authorization: 'Bearer abc', 'X-Phone-Token': 'xyz' }) }
  assert.equal(headerOf(webReq, 'authorization'), 'Bearer abc')
  assert.equal(headerOf(webReq, 'Authorization'), 'Bearer abc')
  assert.equal(headerOf(webReq, 'x-phone-token'), 'xyz')
  assert.equal(headerOf(webReq, 'content-length'), '')

  const plainReq = { headers: { Authorization: 'Bearer def', 'content-length': '1024', 'X-Weird': 42, 'X-List': ['a', 'b'] } }
  assert.equal(headerOf(plainReq, 'authorization'), 'Bearer def')
  assert.equal(headerOf(plainReq, 'Content-Length'), '1024')
  assert.equal(headerOf(plainReq, 'x-weird'), '')
  assert.equal(headerOf(plainReq, 'x-list'), 'a, b')
  assert.equal(headerOf(plainReq, 'x-missing'), '')

  assert.equal(headerOf({}, 'authorization'), '')
  assert.equal(headerOf({ headers: null }, 'authorization'), '')
  assert.equal(headerOf(null, 'authorization'), '')
})

test('queryOf reads URLSearchParams and plain objects', () => {
  assert.equal(queryOf({ query: new URLSearchParams('days=14&x=1') }, 'days'), '14')
  assert.equal(queryOf({ query: new URLSearchParams('x=1') }, 'days'), undefined)
  assert.equal(queryOf({ query: { days: '7' } }, 'days'), '7')
  assert.equal(queryOf({ query: { days: ['3', '7'] } }, 'days'), '3')
  assert.equal(queryOf({ query: { days: 9 } }, 'days'), undefined)
  assert.equal(queryOf({ query: {} }, 'days'), undefined)
  assert.equal(queryOf({}, 'days'), undefined)
  assert.equal(queryOf(null, 'days'), undefined)
})

// ---- 全仓库隐私脱敏扫描 ------------------------------------------------------

test('repository contains no hardcoded private networks, host paths or identifiers', () => {
  const OCTET = '(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)'
  const rules = [
    {
      name: 'private IPv4',
      pattern: new RegExp(
        `\\b(?:10\\.${OCTET}\\.${OCTET}\\.${OCTET}|192\\.168\\.${OCTET}\\.${OCTET}|172\\.(?:1[6-9]|2\\d|3[01])\\.${OCTET}\\.${OCTET})\\b`,
        'g'
      ),
      // 界面/文档示例里的通用 RFC1918 占位地址不算泄露
      allow: new Set(['192.168.1.100'])
    },
    {
      name: 'private host filesystem path',
      pattern: /(?<![\w])\/(?:root|srv|home\/[a-z0-9._-]+)\/[^\s`"'<>)\]]+/gi
    },
    {
      name: 'personal host alias',
      pattern: /\b(?:root@[a-z0-9.-]+|[a-z0-9-]+\.local|win-[a-z0-9-]+)\b/gi
    },
    {
      name: 'device hex identifier',
      pattern: /(?<![#\w])(?=[0-9A-F]*[A-F])[0-9A-F]{8}(?![0-9A-Za-z])/g
    }
  ]
  const excludedDirs = new Set([
    '.git',
    'node_modules',
    'dist',
    'build',
    '.gradle',
    '.idea',
    '.kotlin',
    'DerivedData',
    'Pods',
    'coverage'
  ])
  const binaryExts = new Set([
    'png', 'jpg', 'jpeg', 'ico', 'gif', 'webp', 'bmp',
    'zip', 'gz', 'apk', 'ipa', 'jar', 'jks', 'keystore',
    'woff', 'woff2', 'ttf', 'otf', 'eot',
    'pdf', 'mp3', 'mp4', 'wav', 'ogg',
    'so', 'dll', 'dylib', 'exe', 'class', 'dex', 'aar'
  ])
  const selfPath = resolve(import.meta.dirname, 'plugin.test.mjs')
  const violations = []
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const full = join(dir, entry.name)
      if (entry.isDirectory()) {
        if (!excludedDirs.has(entry.name)) walk(full)
        continue
      }
      if (!entry.isFile()) continue
      if (full === selfPath) continue
      if (binaryExts.has(extname(entry.name).slice(1).toLowerCase())) continue
      const text = readFileSync(full, 'utf8')
      const rel = relative(root, full).split(sep).join('/')
      for (const rule of rules) {
        for (const match of text.matchAll(rule.pattern)) {
          const hit = match[0]
          if (rule.allow?.has(hit)) continue
          violations.push(`${rel} -> ${rule.name}: ${hit}`)
        }
      }
    }
  }
  walk(root)
  assert.deepEqual(violations, [])
})
