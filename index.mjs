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
import { createHash, timingSafeEqual } from 'node:crypto'
import { Schema } from '@chatluna/schema'
import { defineTool } from '@chatluna/tool'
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
  resolveToken,
  str
} from './lib/core.mjs'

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
const RATE_LIMIT = 240
const RATE_WINDOW_MS = 60 * 60 * 1000
const RATE_ENTRIES = 64
const MAX_HISTORY_DAYS = 31

const SAMPLES = new Set(['battery', 'state', 'heart', 'location', 'screen'])
const DAILIES = new Set(['sleep', 'daily', 'workout', 'usage'])

const TABLE = 'chatluna_phone_events'

function digestMatches(expected, provided) {
  const a = createHash('sha256').update(expected).digest()
  const b = createHash('sha256').update(provided).digest()
  return timingSafeEqual(a, b)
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
    const header = headerOf(req, 'authorization').trim()
    const bearer = /^bearer\s+(.+)$/i.exec(header)
    const provided = (bearer === null ? headerOf(req, 'x-phone-token') : bearer[1]).trim()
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
    try {
      const days = Math.min(MAX_HISTORY_DAYS, Math.max(1, Math.trunc(Number(queryOf(req, 'days')) || 7)))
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
      new Intl.DateTimeFormat('en-GB', { timeZone, hour: '2-digit', hourCycle: 'h23' }).format(new Date(now))
    )
    const nightStart = localMs(dayOffset(today, -1), 23, timeZone)
    const nightEnd = hourNow < 7 ? now : localMs(today, 7, timeZone)
    const screenSince = localMs(dayOffset(today, -1), 20, timeZone)
    const [batteryRow, stateRow, heartRow, dailies, sleeps, screenRows, usageRows] = await Promise.all([
      latestOf(device, 'battery'),
      latestOf(device, 'state'),
      latestOf(device, 'heart'),
      dailyRange(device, today, today),
      sleepSince(device, yesterday),
      ctx.database.get(
        TABLE,
        { device, kind: 'screen', at: { $gte: screenSince } },
        { sort: { at: 'desc' }, limit: 200 }
      ),
      ctx.database.get(TABLE, { device, kind: 'usage', day: today }, { sort: { at: 'desc' }, limit: 1 })
    ])
    // 每行只解析一次；查询按时间倒序取最近 200 条，反转成升序供状态机使用。
    const screens = screenRows
      .map((row) => {
        const value = JSON.parse(row.value)
        return { at: row.at, on: value.on === true, clock: clockOf(row.at, timeZone) }
      })
      .reverse()
    // night 块只报昨夜窗口；睡眠缺口用更宽的 screens（20:00 起）判断。
    const nightRows = screens.filter((row) => row.at >= nightStart && row.at <= nightEnd)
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
    if (heartRow !== undefined && now - heartRow.at <= 3 * 3600000) {
      const value = JSON.parse(heartRow.value)
      output.heart = {
        bpm: value.bpm,
        minutesAgo: Math.max(0, Math.round((now - heartRow.at) / 60000))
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
        if (row.on) {
          lastOn = row.at
          let nextIndex = index + 1
          while (nextIndex < nightRows.length && nightRows[nextIndex].on !== false) nextIndex += 1
          const until = nextIndex >= nightRows.length ? nightEnd : Math.min(nightRows[nextIndex].at, nightEnd)
          const from = Math.max(row.at, awakeOneToSix.start)
          const to = Math.min(until, awakeOneToSix.end)
          if (to > from) awakeMinutes += Math.round((to - from) / 60000)
        } else {
          lastOff = row.at
        }
        if (transitions.length < 12) transitions.push({ at: row.clock, on: row.on })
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
          Number(new Intl.DateTimeFormat('en-GB', { timeZone, hour: '2-digit', hourCycle: 'h23' }).format(new Date(ms)))
        let best
        for (let index = 0; index < screens.length - 1; index += 1) {
          if (screens[index].on !== false) continue
          const start = screens[index].at
          const startHour = hourOf(start)
          // 只看夜里的熄屏：开始于 20:00 之后或凌晨 4 点前，醒来不晚于中午。
          if (!(startHour >= 20 || startHour <= 4)) continue
          let nextIndex = index + 1
          while (nextIndex < screens.length && screens[nextIndex].on !== true) nextIndex += 1
          const next = nextIndex < screens.length ? screens[nextIndex] : undefined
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
