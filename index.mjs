// chatluna-phone-status
// 手机状态上报：伴侣 App（或 MacroDroid / HTTP Shortcuts 之类自动化）把手机状态
// 推给本插件，落库后只以两个工具交给 bot（模型按需调用，不做自动注入），
// 用于生成有依据的早晚安问候，而不是让模型瞎猜主人的作息。
//
// 边界（刻意不做的事）：
// - 只走推送，不做轮询：数据流是手机 → 本端点；插件内部不主动连手机。
// - 摄入端点在 /phone 前缀下，不在 /api 的 WebUI 会话鉴权里；鉴权只认本插件令牌。
// - 只收白名单 kind，值逐字段裁剪后才入库；原始 payload 不落地、不回显。
// - 表有保留期，定时清理；工具输出有字节/条数上限，避免把整段历史塞进上下文。
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, isAbsolute, join, resolve } from 'node:path'
import { Schema } from '@chatluna/schema'
import { defineTool } from '@chatluna/tool'

export const name = 'chatluna-phone-status'
export const inject = ['tools', 'database', 'std:server', 'std:timer', 'std:logger']

export const Config = Schema.object({
  token: Schema.string()
    .role('secret')
    .description('上报令牌。留空则从 tokenFile 读取，文件不存在时自动生成。'),
  tokenFile: Schema.string()
    .default('data/phone-status/token')
    .label('令牌文件')
    .description('权限 600 的令牌文件（支持相对路径或绝对路径）；留空 token 时使用。'),
  timezone: Schema.string().default('Asia/Shanghai').label('时区'),
  staleMinutes: Schema.natural()
    .default(180)
    .label('过期分钟')
    .description('超过这个时间没有上报就标记为过期，工具会提示数据可能陈旧。'),
  retentionDays: Schema.natural()
    .default(30)
    .label('明细保留天数')
    .description('电量/状态/心率等逐条样本的保留天数。'),
  dailyRetentionDays: Schema.natural()
    .default(400)
    .label('日汇总保留天数')
    .description('睡眠、步数、屏幕时间这类按天汇总的保留天数。')
})

// 体积与频率上限：入口裁剪，绝不让大载荷进内存驻留。
const MAX_BODY_BYTES = 64 * 1024
const MAX_EVENTS = 200
const MAX_TEXT = 64
const MAX_STAGES = 8
const RATE_LIMIT = 240
const RATE_WINDOW_MS = 60 * 60 * 1000
const RATE_ENTRIES = 64
const MAX_HISTORY_DAYS = 31

const SAMPLES = new Set(['battery', 'state', 'heart', 'location', 'screen'])
const DAILIES = new Set(['sleep', 'daily', 'workout', 'usage'])

const TABLE = 'chatluna_phone_events'

const num = (value, min, max) =>
  typeof value === 'number' && Number.isFinite(value) && value >= min && value <= max ? value : undefined
const int = (value, min, max) => {
  const n = num(value, min, max)
  return n === undefined ? undefined : Math.trunc(n)
}
const bool = (value) => (typeof value === 'boolean' ? value : undefined)
const str = (value, max = MAX_TEXT) =>
  typeof value === 'string' && value.trim() !== '' ? value.trim().slice(0, max) : undefined
const instant = (value) => {
  const ms = typeof value === 'string' || typeof value === 'number' ? Date.parse(value) : NaN
  return Number.isFinite(ms) ? ms : undefined
}

/** 本地上报日（YYYY-MM-DD）。所有 day 字段都由它派生，不信任客户端时区算术。 */
export function dayOf(ms, timeZone) {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit'
  }).format(new Date(ms))
}

export function clockOf(ms, timeZone) {
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone,
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  }).format(new Date(ms))
}

export function dayOffset(day, offset) {
  const base = Date.parse(`${day}T12:00:00Z`)
  if (!Number.isFinite(base)) return undefined
  return new Date(base + offset * 86400000).toISOString().slice(0, 10)
}

/** 某时区里某天某小时对应的 epoch ms；用于「昨夜」窗口的边界。 */
function localMs(day, hour, timeZone) {
  const [year, month, date] = day.split('-').map(Number)
  const target = Date.UTC(year, month - 1, date, hour, 0, 0)
  let guess = target
  const format = new Intl.DateTimeFormat('en-CA', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  })
  for (let index = 0; index < 2; index += 1) {
    const parts = Object.fromEntries(format.formatToParts(new Date(guess)).map((part) => [part.type, Number(part.value)]))
    const diff = Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour % 24, parts.minute) - target
    if (diff === 0) break
    guess -= diff
  }
  return guess
}

/** 只保留白名单字段；未知 kind 返回 undefined，整条丢弃而不是原样入库。 */
export function cleanEvent(raw, timeZone) {
  if (raw === null || typeof raw !== 'object') return undefined
  const kind = typeof raw.kind === 'string' ? raw.kind : ''
  const at = instant(raw.at)
  const value = raw.data
  if (value === null || typeof value !== 'object') return undefined

  if (kind === 'battery') {
    const level = int(value.level, 0, 100)
    if (level === undefined) return undefined
    const cleaned = { level }
    const charging = bool(value.charging)
    if (charging !== undefined) cleaned.charging = charging
    return { kind, at: at ?? Date.now(), day: dayOf(at ?? Date.now(), timeZone), value: cleaned }
  }

  if (kind === 'state') {
    const cleaned = {}
    for (const key of ['dnd', 'screenOn', 'batterySaver', 'airplane']) {
      const flag = bool(value[key])
      if (flag !== undefined) cleaned[key] = flag
    }
    const ringer = str(value.ringer, 16)
    if (ringer !== undefined) cleaned.ringer = ringer
    const network = str(value.network, 16)
    if (network !== undefined) cleaned.network = network
    const unlockedAt = instant(value.unlockedAt)
    if (unlockedAt !== undefined) cleaned.unlockedAt = unlockedAt
    if (Object.keys(cleaned).length === 0) return undefined
    return { kind, at: at ?? Date.now(), day: dayOf(at ?? Date.now(), timeZone), value: cleaned }
  }

  if (kind === 'heart') {
    const bpm = int(value.bpm, 20, 250)
    if (bpm === undefined) return undefined
    return { kind, at: at ?? Date.now(), day: dayOf(at ?? Date.now(), timeZone), value: { bpm } }
  }

  if (kind === 'location') {
    const lat = num(value.lat, -90, 90)
    const lon = num(value.lon, -180, 180)
    if (lat === undefined || lon === undefined) return undefined
    const cleaned = { lat, lon }
    const accuracy = int(value.accuracy, 0, 100000)
    if (accuracy !== undefined) cleaned.accuracy = accuracy
    const place = str(value.place, MAX_TEXT)
    if (place !== undefined) cleaned.place = place
    return { kind, at: at ?? Date.now(), day: dayOf(at ?? Date.now(), timeZone), value: cleaned }
  }

  if (kind === 'sleep') {
    const end = instant(value.end)
    const start = instant(value.start)
    if (end === undefined) return undefined
    const startMs = start ?? end
    if (startMs > end) return undefined
    const minutes = int(value.minutes, 0, 24 * 60) ?? Math.round((end - startMs) / 60000)
    const cleaned = { start: startMs, end, minutes }
    if (Array.isArray(value.stages)) {
      const stages = value.stages.slice(0, MAX_STAGES).flatMap((stage) => {
        if (stage === null || typeof stage !== 'object') return []
        const label = str(stage.stage, 16)
        const stageMinutes = int(stage.minutes, 0, 24 * 60)
        return label === undefined || stageMinutes === undefined ? [] : [{ stage: label, minutes: stageMinutes }]
      })
      if (stages.length > 0) cleaned.stages = stages
    }
    return { kind, at: end, day: dayOf(end, timeZone), value: cleaned }
  }

  if (kind === 'daily') {
    const day = typeof raw.day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(raw.day) ? raw.day : undefined
    if (day === undefined) return undefined
    const cleaned = {}
    const steps = int(value.steps, 0, 200000)
    if (steps !== undefined) cleaned.steps = steps
    const screenMinutes = int(value.screenMinutes, 0, 1440)
    if (screenMinutes !== undefined) cleaned.screenMinutes = screenMinutes
    const unlocks = int(value.unlocks, 0, 5000)
    if (unlocks !== undefined) cleaned.unlocks = unlocks
    const distanceM = int(value.distanceM, 0, 1000000)
    if (distanceM !== undefined) cleaned.distanceM = distanceM
    const activeMinutes = int(value.activeMinutes, 0, 1440)
    if (activeMinutes !== undefined) cleaned.activeMinutes = activeMinutes
    if (Object.keys(cleaned).length === 0) return undefined
    return { kind, at: at ?? Date.now(), day, value: cleaned }
  }

  if (kind === 'screen') {
    const on = bool(value.on)
    if (on === undefined || at === undefined) return undefined
    return { kind, at, day: dayOf(at, timeZone), value: { on } }
  }

  if (kind === 'usage') {
    const day = typeof raw.day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(raw.day) ? raw.day : undefined
    if (day === undefined || !Array.isArray(value.apps)) return undefined
    const apps = value.apps.slice(0, 12).flatMap((app) => {
      if (app === null || typeof app !== 'object') return []
      const name = str(app.name, 40)
      const minutes = int(app.minutes, 0, 1440)
      return name === undefined || minutes === undefined ? [] : [{ name, minutes }]
    })
    if (apps.length === 0) return undefined
    const cleaned = { apps }
    const total = int(value.totalMinutes, 0, 1440)
    if (total !== undefined) cleaned.totalMinutes = total
    return { kind, at: at ?? Date.now(), day, value: cleaned }
  }

  if (kind === 'workout') {
    const type = str(value.type, 24)
    const minutes = int(value.minutes, 0, 1440)
    if (type === undefined || minutes === undefined) return undefined
    const cleaned = { type, minutes }
    const calories = int(value.calories, 0, 20000)
    if (calories !== undefined) cleaned.calories = calories
    return { kind, at: at ?? Date.now(), day: dayOf(at ?? Date.now(), timeZone), value: cleaned }
  }

  return undefined
}

/** 幂等键：样本按 at，日汇总按 day；睡眠按入睡时刻（一天可能有多段）。 */
function keyOf(device, event) {
  switch (event.kind) {
    case 'daily':
      return `${device}:daily:${event.day}`
    case 'usage':
      return `${device}:usage:${event.day}`
    case 'sleep':
      return `${device}:sleep:${event.value.start}`
    default:
      return `${device}:${event.kind}:${event.at}`
  }
}

/** 日汇总的计数是当天累计值：乱序到达时逐字段取大，避免旧包把数字改小。 */
function mergeDaily(previous, next) {
  const merged = { ...previous }
  for (const [key, value] of Object.entries(next)) {
    merged[key] = typeof merged[key] === 'number' ? Math.max(merged[key], value) : value
  }
  return merged
}

function digestMatches(expected, provided) {
  const a = createHash('sha256').update(expected).digest()
  const b = createHash('sha256').update(provided).digest()
  return timingSafeEqual(a, b)
}

/** 有界读取：声明长度先挡，流式累计再挡，超限立刻取消而不是读完再判断。 */
async function readBounded(req, limit) {
  const declared = Number(req.headers.get('content-length'))
  if (Number.isFinite(declared) && declared > limit) throw new Error('body-too-large')
  const stream = req.body
  if (stream === null) return ''
  const reader = stream.getReader()
  const chunks = []
  let total = 0
  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      total += value.byteLength
      if (total > limit) {
        await reader.cancel().catch(() => {})
        throw new Error('body-too-large')
      }
      chunks.push(value)
    }
  } finally {
    reader.releaseLock?.()
  }
  return Buffer.concat(chunks.map((chunk) => Buffer.from(chunk))).toString('utf8')
}

function resolveToken(config, baseDir) {
  if (typeof config.token === 'string' && config.token.trim() !== '') return config.token.trim()
  const rawFile = config.tokenFile
  if (!rawFile) throw new Error('phone-status: token or tokenFile is required')
  const file = isAbsolute(rawFile) ? rawFile : resolve(baseDir || process.cwd(), rawFile)
  if (existsSync(file)) {
    const existing = readFileSync(file, 'utf8').trim()
    if (existing !== '') return existing
  }
  mkdirSync(dirname(file), { recursive: true })
  const generated = randomBytes(24).toString('hex')
  writeFileSync(file, `${generated}\n`, { mode: 0o600 })
  return generated
}

function json(res, status, body) {
  res.status = status
  res.json(body)
}

export function apply(ctx, config) {
  const timeZone = config.timezone || 'Asia/Shanghai'
  const staleMs = Math.max(1, config.staleMinutes) * 60000
  const token = resolveToken(config, ctx.baseDir)
  const logger = ctx.std.logger('chatluna-phone-status')

  ctx.database.extend(
    TABLE,
    {
      id: 'string',
      device: 'string',
      kind: 'string',
      day: 'string',
      at: 'integer',
      value: 'text',
      updated_at: 'integer'
    },
    { primary: 'id', indexes: ['device', 'kind', 'day', 'at'] }
  )

  const buckets = new Map()
  const allow = (key) => {
    const now = Date.now()
    let bucket = buckets.get(key)
    if (bucket === undefined || now - bucket.start > RATE_WINDOW_MS) {
      if (buckets.size >= RATE_ENTRIES) {
        // 有界：最旧的一条先出，绝不无限增长。
        let oldestKey
        let oldestStart = Infinity
        for (const [k, v] of buckets) {
          if (v.start < oldestStart) {
            oldestStart = v.start
            oldestKey = k
          }
        }
        if (oldestKey !== undefined) buckets.delete(oldestKey)
      }
      bucket = { start: now, count: 0 }
      buckets.set(key, bucket)
    }
    bucket.count += 1
    return bucket.count <= RATE_LIMIT
  }

  async function upsertEvents(rows) {
    if (rows.length === 0) return { accepted: 0, deduped: 0 }
    const ids = rows.map((row) => row.id)
    const existing = await ctx.database.get(TABLE, { id: { $in: ids } })
    const byId = new Map(existing.map((row) => [row.id, row]))
    const writes = []
    let deduped = 0
    for (const row of rows) {
      const previous = byId.get(row.id)
      if (previous === undefined) {
        writes.push(row)
        continue
      }
      if (previous.at >= row.at) {
        deduped += 1
        continue
      }
      if (row.kind === 'daily') {
        const merged = mergeDaily(JSON.parse(previous.value), JSON.parse(row.value))
        writes.push({ ...row, value: JSON.stringify(merged), at: Math.max(previous.at, row.at) })
      } else {
        writes.push(row)
      }
    }
    if (writes.length > 0) await ctx.database.upsert(TABLE, writes)
    return { accepted: writes.length, deduped }
  }

  async function sweep() {
    const now = Date.now()
    const sampleCutoff = now - Math.max(1, config.retentionDays) * 86400000
    await ctx.database.remove(TABLE, { at: { $lt: sampleCutoff }, kind: { $in: [...SAMPLES] } })
    const dailyCutoff = dayOffset(dayOf(now, timeZone), -Math.max(1, config.dailyRetentionDays))
    await ctx.database.remove(TABLE, { day: { $lt: dailyCutoff }, kind: { $in: [...DAILIES] } })
  }

  ctx.effect(() => {
    const dispose = ctx.interval(() => {
      sweep().catch((error) => logger.warn(`phone-status sweep failed: ${error?.message ?? error}`))
    }, 6 * 3600 * 1000)
    sweep().catch((error) => logger.warn(`phone-status sweep failed: ${error?.message ?? error}`))
    return dispose
  })

  // ---- 摄入端点 -----------------------------------------------------------
  const authorized = (req) => {
    const header = req.headers.get('authorization') ?? ''
    const provided = header.startsWith('Bearer ') ? header.slice(7).trim() : (req.headers.get('x-phone-token') ?? '').trim()
    return provided !== '' && digestMatches(token, provided)
  }

  ctx.std.server.post('/phone/v1/ingest', async (req, res) => {
    if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
    let body
    try {
      body = await readBounded(req, MAX_BODY_BYTES)
    } catch {
      return json(res, 413, { ok: false, error: 'body-too-large', limit: MAX_BODY_BYTES })
    }
    let payload
    try {
      payload = JSON.parse(body)
    } catch {
      return json(res, 400, { ok: false, error: 'invalid-json' })
    }
    if (payload === null || typeof payload !== 'object' || Array.isArray(payload)) {
      return json(res, 400, { ok: false, error: 'invalid-payload' })
    }
    const device = str(payload.device, 40)
    if (device === undefined || !/^[A-Za-z0-9._:-]+$/.test(device)) {
      return json(res, 400, { ok: false, error: 'invalid-device' })
    }
    if (!allow(device)) return json(res, 429, { ok: false, error: 'rate-limited' })
    if (!Array.isArray(payload.events)) return json(res, 400, { ok: false, error: 'events-required' })
    if (payload.events.length > MAX_EVENTS) {
      return json(res, 400, { ok: false, error: 'too-many-events', limit: MAX_EVENTS })
    }

    const now = Date.now()
    const rows = []
    let rejected = 0
    for (const raw of payload.events) {
      const event = cleanEvent(raw, timeZone)
      if (event === undefined) {
        rejected += 1
        continue
      }
      const serialized = JSON.stringify(event.value)
      if (serialized.length > 2048) {
        rejected += 1
        continue
      }
      rows.push({
        id: keyOf(device, event),
        device,
        kind: event.kind,
        day: event.day,
        at: event.at,
        value: serialized,
        updated_at: now
      })
    }

    let result
    try {
      result = await upsertEvents(rows)
    } catch (error) {
      logger.warn(`phone-status ingest failed: ${error?.message ?? error}`)
      return json(res, 500, { ok: false, error: 'store-failed' })
    }

    if (result.accepted > 0) {
      ctx.emit('chatluna/phone-ingest', {
        device,
        accepted: result.accepted,
        deduped: result.deduped,
        rejected,
        at: now
      })
    }
    return json(res, 200, {
      ok: true,
      accepted: result.accepted,
      deduped: result.deduped,
      rejected,
      serverTime: new Date(now).toISOString()
    })
  })


  ctx.std.server.get('/phone/v1/status', async (req, res) => {
    if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
    try {
      json(res, 200, { ok: true, status: await status() })
    } catch (error) {
      logger.warn(`phone-status status failed: ${error?.message ?? error}`)
      json(res, 500, { ok: false, error: 'read-failed' })
    }
  })

  ctx.std.server.get('/phone/v1/history', async (req, res) => {
    if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
    const days = Math.min(MAX_HISTORY_DAYS, Math.max(1, Math.trunc(Number(req.query.get('days')) || 7)))
    try {
      json(res, 200, { ok: true, history: await history(days) })
    } catch (error) {
      logger.warn(`phone-status history failed: ${error?.message ?? error}`)
      json(res, 500, { ok: false, error: 'read-failed' })
    }
  })

  ctx.std.server.get('/phone/v1/ping', (req, res) => {
    if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
    json(res, 200, { ok: true, serverTime: new Date().toISOString(), schema: 1 })
  })

  // ---- 读取层 -------------------------------------------------------------
  async function latestOf(device, kind) {
    const rows = await ctx.database.get(TABLE, { device, kind }, { sort: { at: 'desc' }, limit: 1 })
    return rows[0]
  }

  async function dailyRange(device, fromDay, toDay) {
    return ctx.database.get(
      TABLE,
      { device, kind: 'daily', day: { $gte: fromDay, $lte: toDay } },
      { sort: { day: 'asc' }, limit: MAX_HISTORY_DAYS + 2 }
    )
  }

  async function sleepSince(device, fromDay, limit = 12) {
    return ctx.database.get(
      TABLE,
      { device, kind: 'sleep', day: { $gte: fromDay } },
      { sort: { at: 'desc' }, limit }
    )
  }

  function pickSleep(rows) {
    if (rows.length === 0) return undefined
    const best = rows.reduce((a, b) => ((JSON.parse(a.value).minutes ?? 0) >= (JSON.parse(b.value).minutes ?? 0) ? a : b))
    const value = JSON.parse(best.value)
    return {
      day: best.day,
      start: clockOf(value.start, timeZone),
      end: clockOf(value.end, timeZone),
      minutes: value.minutes,
      ...(value.stages ? { stages: value.stages.map((s) => `${s.stage}:${s.minutes}`) } : {})
    }
  }


  /** 按天历史；days 已由调用方裁剪到 1..31，行数上限就是 days。 */
  async function history(days) {
    const now = Date.now()
    const today = dayOf(now, timeZone)
    const fromDay = dayOffset(today, -(days - 1))
    const devices = await ctx.database.get(TABLE, {}, { sort: { at: 'desc' }, limit: 1 })
    const device = devices[0]?.device
    if (device === undefined) return { available: false, reason: 'no-report-yet', days }
    const [dailies, sleeps] = await Promise.all([
      dailyRange(device, fromDay, today),
      sleepSince(device, fromDay, days * 2)
    ])
    const sleepByDay = new Map()
    for (const row of sleeps) {
      const value = JSON.parse(row.value)
      const previous = sleepByDay.get(row.day)
      if (previous === undefined || value.minutes > previous.minutes) {
        sleepByDay.set(row.day, { minutes: value.minutes, wake: clockOf(value.end, timeZone) })
      }
    }
    const dailyByDay = new Map(dailies.map((row) => [row.day, JSON.parse(row.value)]))
    const rows = []
    const missingDays = []
    for (let offset = 0; offset < days; offset += 1) {
      const day = dayOffset(fromDay, offset)
      const daily = dailyByDay.get(day) ?? {}
      const sleep = sleepByDay.get(day)
      if (sleep === undefined && daily.steps === undefined && daily.screenMinutes === undefined) {
        missingDays.push(day)
        continue
      }
      const row = { day }
      if (sleep !== undefined) row.sleep = sleep
      if (daily.steps !== undefined) row.steps = daily.steps
      if (daily.screenMinutes !== undefined) row.screenMinutes = daily.screenMinutes
      if (daily.unlocks !== undefined) row.unlocks = daily.unlocks
      rows.push(row)
    }
    const average = (pick) => {
      const values = rows.map(pick).filter((value) => typeof value === 'number')
      return values.length === 0 ? undefined : Math.round(values.reduce((a, b) => a + b, 0) / values.length)
    }
    return {
      available: true,
      device,
      days,
      from: fromDay,
      to: today,
      rows,
      averages: {
        sleepMinutes: average((row) => row.sleep?.minutes),
        steps: average((row) => row.steps),
        screenMinutes: average((row) => row.screenMinutes)
      },
      missingDays
    }
  }

  /** 今日状态 + 昨夜睡眠，体积上限约 1KB。 */
  async function status() {
    const now = Date.now()
    const today = dayOf(now, timeZone)
    const yesterday = dayOffset(today, -1)
    const devices = await ctx.database.get(TABLE, {}, { sort: { at: 'desc' }, limit: 1 })
    const device = devices[0]?.device
    if (device === undefined) {
      return { available: false, reason: 'no-report-yet', now: clockOf(now, timeZone), day: today }
    }
    const hourNow = Number(
      new Intl.DateTimeFormat('en-GB', { timeZone, hour: '2-digit', hour12: false }).format(new Date(now))
    )
    const nightStart = localMs(dayOffset(today, -1), 23, timeZone)
    const nightEnd = hourNow < 7 ? now : localMs(today, 7, timeZone)
    const screenSince = localMs(dayOffset(today, -1), 20, timeZone)
    const [batteryRow, stateRow, dailies, sleeps, screenRows, usageRows] = await Promise.all([
      latestOf(device, 'battery'),
      latestOf(device, 'state'),
      dailyRange(device, today, today),
      sleepSince(device, yesterday),
      ctx.database.get(
        TABLE,
        { device, kind: 'screen', at: { $gte: screenSince } },
        { sort: { at: 'asc' }, limit: 160 }
      ),
      ctx.database.get(TABLE, { device, kind: 'usage', day: today }, { sort: { at: 'desc' }, limit: 1 })
    ])
    // night 块只报昨夜窗口；睡眠缺口用更宽的 screenRows（20:00 起）判断。
    const nightRows = screenRows.filter((row) => row.at >= nightStart && row.at <= nightEnd)
    const lastRow = devices[0]
    const ageMinutes = Math.max(0, Math.round((now - lastRow.at) / 60000))
    const stale = now - lastRow.at > staleMs
    const output = {
      available: true,
      device,
      now: `${today} ${clockOf(now, timeZone)}`,
      lastReportMinutes: ageMinutes,
      lastReportAt: lastRow.at,
      stale
    }
    if (batteryRow !== undefined) {
      const value = JSON.parse(batteryRow.value)
      output.battery = {
        level: value.level,
        charging: value.charging ?? null,
        minutesAgo: Math.max(0, Math.round((now - batteryRow.at) / 60000))
      }
    }
    if (stateRow !== undefined) output.state = JSON.parse(stateRow.value)
    const sleep = pickSleep(sleeps.filter((row) => row.day >= yesterday))
    if (sleep !== undefined) output.sleepLastNight = sleep
    if (dailies.length > 0) {
      const value = JSON.parse(dailies[dailies.length - 1].value)
      output.today = value
    }
    if (nightRows.length > 0) {
      const awakeOneToSix = { start: localMs(today, 1, timeZone), end: localMs(today, 6, timeZone) }
      let awakeMinutes = 0
      let lastOff
      let lastOn
      const transitions = []
      for (let index = 0; index < nightRows.length; index += 1) {
        const row = nightRows[index]
        const value = JSON.parse(row.value)
        if (value.on === true) {
          lastOn = row.at
          const next = nightRows.slice(index + 1).find((candidate) => JSON.parse(candidate.value).on === false)
          const until = next === undefined ? nightEnd : Math.min(next.at, nightEnd)
          const from = Math.max(row.at, awakeOneToSix.start)
          const to = Math.min(until, awakeOneToSix.end)
          if (to > from) awakeMinutes += Math.round((to - from) / 60000)
        } else {
          lastOff = row.at
        }
        if (transitions.length < 12) transitions.push({ at: clockOf(row.at, timeZone), on: value.on })
      }
      output.night = {
        window: `${clockOf(nightStart, timeZone)}-${clockOf(nightEnd, timeZone)}`,
        awakeMinutes1to6: awakeMinutes,
        transitions,
        ...(lastOn === undefined ? {} : { lastScreenOn: clockOf(lastOn, timeZone) }),
        ...(lastOff === undefined ? {} : { lastScreenOff: clockOf(lastOff, timeZone) })
      }
      // Health Connect 没有睡眠记录时，用「夜里最长的一段熄屏」给一个明确标注来源的近似。
      if (output.sleepLastNight === undefined) {
        const hourOf = (ms) =>
          Number(new Intl.DateTimeFormat('en-GB', { timeZone, hour: '2-digit', hour12: false }).format(new Date(ms)))
        let best
        for (let index = 0; index < screenRows.length - 1; index += 1) {
          if (JSON.parse(screenRows[index].value).on !== false) continue
          const start = screenRows[index].at
          const startHour = hourOf(start)
          // 只看夜里的熄屏：开始于 20:00 之后或凌晨 4 点前，醒来不晚于中午。
          if (!(startHour >= 20 || startHour <= 4)) continue
          const next = screenRows.slice(index + 1).find((row) => JSON.parse(row.value).on === true)
          if (next === undefined || hourOf(next.at) > 12) continue
          const span = next.at - start
          if (span < 60 * 60 * 1000) continue
          if (best === undefined || span > best.span) best = { span, from: start, to: next.at }
        }
        if (best !== undefined) {
          output.derivedSleep = {
            from: clockOf(best.from, timeZone),
            to: clockOf(best.to, timeZone),
            hours: Math.round((best.span / 3600000) * 10) / 10,
            source: 'screen-off-gap'
          }
        }
      }
    }
    if (usageRows.length > 0) {
      const usage = JSON.parse(usageRows[0].value)
      output.appsToday = {
        totalMinutes: usage.totalMinutes ?? null,
        top: usage.apps.slice(0, 5)
      }
    }

    const missing = []
    if (output.sleepLastNight === undefined) missing.push('睡眠')
    if (output.today?.steps === undefined) missing.push('步数')
    if (output.battery === undefined) missing.push('电量')
    if (missing.length > 0) output.missing = missing
    if (stale) output.note = `超过 ${config.staleMinutes} 分钟没有新上报，下面数字可能不是当前状态`
    return output
  }

  const statusTool = defineTool({
    name: 'phone_status',
    description:
      'Current state of the owner\'s phone, reported by the phone itself: last report age; battery and charging; today\'s steps, screen time and unlocks; last night\'s sleep window; a `night` block with the 23:00-07:00 screen on/off transitions and awake minutes between 01:00 and 06:00; `appsToday` with the top apps by foreground minutes; and device flags (DND, network). Call it before writing a morning/evening greeting so the greeting names real numbers instead of guessing. Fields inside `missing` were not reported; do not invent them.',
    locales: {
      zh: {
        description:
          '主人手机的实时状态（由手机自己上报）：距上次上报多久、电量与充电、今日步数/屏幕时间/解锁次数、昨夜睡眠区间、`night`（23:00-07:00 的亮/熄屏时间点与 01:00-06:00 清醒分钟数）、`appsToday`（今日前台时长前五的应用）以及勿扰/网络。写早晚安之前先调用它，让问候引用真实数字；`missing` 里的字段没有上报，不要编造。'
      }
    },
    args: Schema.object({}),
    traits: { effect: 'read', deferred: false },
    async run() {
      return status()
    }
  })

  const historyTool = defineTool({
    name: 'phone_history',
    description:
      'Daily history from the phone reports: sleep minutes and wake time, steps, screen minutes and unlocks per day, plus averages. `days` is 1-31 (default 7). Use it when the owner asks about recent habits or trends; every number comes from a real report, absent days are listed in `missingDays`.',
    locales: {
      zh: {
        description:
          '手机上报的按天历史：每天的睡眠分钟数与醒来时间、步数、屏幕分钟数、解锁次数，以及均值。`days` 取 1-31（默认 7）。主人问起近期作息或趋势时用它；数字全部来自真实上报，缺数据的日子列在 `missingDays`。'
      }
    },
    args: Schema.object({
      days: Schema.natural().min(1).max(MAX_HISTORY_DAYS).description('Number of days to include, 1-31. Default 7.')
    }),
    traits: { effect: 'read', deferred: false },
    async run(input) {
      const days = Math.min(MAX_HISTORY_DAYS, Math.max(1, Math.trunc(Number(input.days) || 7)))
      return history(days)
    }
  })

  ctx.effect(() => ctx.tools.define(statusTool))
  ctx.effect(() => ctx.tools.define(historyTool))

  // ---- WebUI 仪表盘 -------------------------------------------------------
  // 只读状态：仪表盘订阅 phone.status，摄入后由 chatluna/phone-ingest 触发刷新。
  // 客户端 bundle 与 index.mjs 同目录，WebUI 按 entry 动态加载。
  ctx.inject(['chatluna:webui'], (inner) => {
    // 新版 ui-server 的 shell 路由会吞掉非 /api 前缀的 GET；/phone 归本插件，交给路由表。
    inner.chatluna.webui.exclude('/phone')
    inner.chatluna.webui.state('phone.status', {
      get: () => status(),
      refreshOn: ['chatluna/phone-ingest']
    })
    inner.chatluna.webui.addEntry({
      baseUrl: import.meta.url,
      source: './web/client.js',
      bundle: './web/client.js'
    })
  })

  logger.info('phone-status ready: tools phone_status/phone_history, ingest POST /phone/v1/ingest')
}
