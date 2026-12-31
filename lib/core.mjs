// chatluna-phone-status 纯逻辑内核：不依赖 @chatluna/* 与宿主 ctx，可独立单测。
import { randomBytes } from 'node:crypto'
import { chmodSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, isAbsolute, resolve } from 'node:path'

const MAX_TEXT = 64
const MAX_STAGES = 8
const AT_PAST_MS = 35 * 86400000
const AT_FUTURE_MS = 10 * 60000
const SLEEP_MAX_MS = 24 * 60 * 60 * 1000
const DAY_RE = /^\d{4}-\d{2}-\d{2}$/

const num = (value, min, max) =>
  typeof value === 'number' && Number.isFinite(value) && value >= min && value <= max ? value : undefined
const int = (value, min, max) => {
  const n = num(value, min, max)
  return n === undefined ? undefined : Math.trunc(n)
}
const bool = (value) => (typeof value === 'boolean' ? value : undefined)
export const str = (value, max = MAX_TEXT) =>
  typeof value === 'string' && value.trim() !== '' ? value.trim().slice(0, max) : undefined
const instant = (value) => {
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value !== 'string') return undefined
  const ms = Date.parse(value)
  return Number.isFinite(ms) ? ms : undefined
}

const withinAtWindow = (ms, now) => ms >= now - AT_PAST_MS && ms <= now + AT_FUTURE_MS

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
    hourCycle: 'h23'
  }).format(new Date(ms))
}

export function dayOffset(day, offset) {
  const base = Date.parse(`${day}T12:00:00Z`)
  if (!Number.isFinite(base)) return undefined
  return new Date(base + offset * 86400000).toISOString().slice(0, 10)
}

/** 某时区里某天某小时对应的 epoch ms；用于「昨夜」窗口的边界。 */
export function localMs(day, hour, timeZone) {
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
    hourCycle: 'h23'
  })
  for (let index = 0; index < 2; index += 1) {
    const parts = Object.fromEntries(format.formatToParts(new Date(guess)).map((part) => [part.type, Number(part.value)]))
    const diff = Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour, parts.minute) - target
    if (diff === 0) break
    guess -= diff
  }
  return guess
}

/** 合法日历日且落在相对 now 所在本地日的 [-400, +1] 天窗口内。 */
function validDay(raw, timeZone, now) {
  if (typeof raw !== 'string' || !DAY_RE.test(raw)) return undefined
  const parsed = Date.parse(`${raw}T00:00:00Z`)
  if (!Number.isFinite(parsed) || new Date(parsed).toISOString().slice(0, 10) !== raw) return undefined
  const today = dayOf(now, timeZone)
  const earliest = dayOffset(today, -400)
  const latest = dayOffset(today, 1)
  if (earliest === undefined || latest === undefined) return undefined
  return raw >= earliest && raw <= latest ? raw : undefined
}

/** 只保留白名单字段；未知 kind 返回 undefined，整条丢弃而不是原样入库。 */
export function cleanEvent(raw, timeZone, now = Date.now()) {
  if (raw === null || typeof raw !== 'object') return undefined
  const kind = typeof raw.kind === 'string' ? raw.kind : ''
  const rawAt = instant(raw.at)
  if (rawAt !== undefined && !withinAtWindow(rawAt, now)) return undefined
  const at = rawAt ?? now
  const value = raw.data
  if (value === null || typeof value !== 'object') return undefined

  if (kind === 'battery') {
    const level = int(value.level, 0, 100)
    if (level === undefined) return undefined
    const cleaned = { level }
    const charging = bool(value.charging)
    if (charging !== undefined) cleaned.charging = charging
    return { kind, at, day: dayOf(at, timeZone), value: cleaned }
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
    return { kind, at, day: dayOf(at, timeZone), value: cleaned }
  }

  if (kind === 'heart') {
    const bpm = int(value.bpm, 20, 250)
    if (bpm === undefined) return undefined
    return { kind, at, day: dayOf(at, timeZone), value: { bpm } }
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
    return { kind, at, day: dayOf(at, timeZone), value: cleaned }
  }

  if (kind === 'sleep') {
    const end = instant(value.end)
    if (end === undefined || !withinAtWindow(end, now)) return undefined
    const explicitStart = instant(value.start)
    if (explicitStart !== undefined && !withinAtWindow(explicitStart, now)) return undefined
    const startMs = explicitStart ?? end
    if (startMs > end) return undefined
    if (end - startMs > SLEEP_MAX_MS) return undefined
    const provided = int(value.minutes, 0, 1440)
    const fallback = Math.min(1440, Math.max(0, Math.round((end - startMs) / 60000)))
    const minutes = provided ?? fallback
    const cleaned = { start: startMs, end, minutes }
    if (Array.isArray(value.stages)) {
      const stages = value.stages.slice(0, MAX_STAGES).flatMap((stage) => {
        if (stage === null || typeof stage !== 'object') return []
        const label = str(stage.stage, 16)
        const stageMinutes = int(stage.minutes, 0, 1440)
        return label === undefined || stageMinutes === undefined ? [] : [{ stage: label, minutes: stageMinutes }]
      })
      if (stages.length > 0) cleaned.stages = stages
    }
    return { kind, at: end, day: dayOf(end, timeZone), value: cleaned }
  }

  if (kind === 'daily') {
    const day = validDay(raw.day, timeZone, now)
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
    return { kind, at, day, value: cleaned }
  }

  if (kind === 'screen') {
    const on = bool(value.on)
    if (on === undefined || rawAt === undefined) return undefined
    return { kind, at: rawAt, day: dayOf(rawAt, timeZone), value: { on } }
  }

  if (kind === 'usage') {
    const day = validDay(raw.day, timeZone, now)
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
    return { kind, at, day, value: cleaned }
  }

  if (kind === 'workout') {
    const type = str(value.type, 24)
    const minutes = int(value.minutes, 0, 1440)
    if (type === undefined || minutes === undefined) return undefined
    const cleaned = { type, minutes }
    const calories = int(value.calories, 0, 20000)
    if (calories !== undefined) cleaned.calories = calories
    return { kind, at, day: dayOf(at, timeZone), value: cleaned }
  }

  return undefined
}

/** 幂等键：样本按 at，日汇总按 day；睡眠按入睡时刻（一天可能有多段）。 */
export function keyOf(device, event) {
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
export function mergeDaily(previous, next) {
  const merged = { ...previous }
  for (const [key, value] of Object.entries(next)) {
    const prior = merged[key]
    merged[key] = typeof prior === 'number' && typeof value === 'number' ? Math.max(prior, value) : value
  }
  return merged
}

/** 读取请求头：兼容 Web Headers（.get）与普通对象（大小写不敏感）。 */
export function headerOf(req, name) {
  const headers = req?.headers
  if (headers === null || headers === undefined) return ''
  if (typeof headers.get === 'function') {
    const value = headers.get(name)
    return typeof value === 'string' ? value : ''
  }
  if (typeof headers === 'object') {
    const target = name.toLowerCase()
    for (const key of Object.keys(headers)) {
      if (key.toLowerCase() !== target) continue
      const value = headers[key]
      if (typeof value === 'string') return value
      if (Array.isArray(value)) return value.filter((item) => typeof item === 'string').join(', ')
      return ''
    }
  }
  return ''
}

/** 读取查询参数：兼容 URLSearchParams（.get）与普通对象。 */
export function queryOf(req, name) {
  const query = req?.query
  if (query === null || query === undefined) return undefined
  if (typeof query.get === 'function') {
    const value = query.get(name)
    return typeof value === 'string' ? value : undefined
  }
  if (typeof query === 'object') {
    const value = query[name]
    if (typeof value === 'string') return value
    if (Array.isArray(value)) return value.find((item) => typeof item === 'string')
  }
  return undefined
}

/** 有界读取：声明长度先挡，流式累计再挡，超限立刻取消而不是读完再判断。 */
export async function readBounded(req, limit) {
  const declared = Number(headerOf(req, 'content-length'))
  if (Number.isFinite(declared) && declared > limit) throw new Error('body-too-large')
  const stream = req?.body
  if (stream === null || stream === undefined) return ''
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

/** 令牌解析：config.token 优先；否则原子创建/读取 0600 的令牌文件。 */
export function resolveToken(config, baseDir) {
  if (typeof config?.token === 'string' && config.token.trim() !== '') return config.token.trim()
  const rawFile = config?.tokenFile
  if (!rawFile) throw new Error('phone-status: token or tokenFile is required')
  const file = isAbsolute(rawFile) ? rawFile : resolve(baseDir || process.cwd(), rawFile)
  const tighten = () => {
    try {
      chmodSync(file, 0o600)
    } catch {
      // Windows 等平台上 chmod 语义不完整，权限收紧失败不影响令牌可用性。
    }
  }
  const readExisting = () => {
    try {
      const existing = readFileSync(file, 'utf8').trim()
      return existing !== '' ? existing : undefined
    } catch (error) {
      if (error?.code === 'ENOENT') return undefined
      throw error
    }
  }
  const existing = readExisting()
  if (existing !== undefined) {
    tighten()
    return existing
  }
  mkdirSync(dirname(file), { recursive: true })
  const generated = randomBytes(24).toString('hex')
  try {
    writeFileSync(file, `${generated}\n`, { mode: 0o600, flag: 'wx' })
    tighten()
    return generated
  } catch (error) {
    if (error?.code !== 'EEXIST') throw error
    const raced = readExisting()
    if (raced === undefined) throw new Error(`phone-status: token file exists but is empty: ${file}`)
    tighten()
    return raced
  }
}
