// ChatLuna v2 WebUI 仪表盘小组件：手机连接与今日状态。
// 纯 ESM，由 WebUI 的 import map 解析 react / @chatluna/ui-client/client。
import { createElement as h } from 'react'
import { useLive } from '@chatluna/ui-client/client'

const ONLINE_MS = 35 * 60 * 1000
const DELAYED_MS = 3 * 60 * 60 * 1000

function fmtClock(ms) {
  const d = new Date(ms)
  const p = (n) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function ago(ms) {
  const minutes = Math.max(0, Math.round((Date.now() - ms) / 60000))
  if (minutes < 1) return '刚刚'
  if (minutes < 60) return `${minutes} 分钟前`
  if (minutes < 60 * 24) return `${Math.round(minutes / 60)} 小时前`
  return fmtClock(ms)
}

function viewOf(data) {
  if (!data || data.available !== true) {
    return {
      tone: 'none',
      toneColor: 'var(--muted-foreground)',
      label: '从未上报',
      ageText: '',
      detail: '手机还没有推送过数据',
      battery: null,
      last: null,
      metrics: [],
      apps: [],
      flags: [],
      sleep: null
    }
  }
  const age = (data.lastReportMinutes ?? 0) * 60000
  const at = data.lastReportAt ?? Date.now() - age
  const tone = age <= ONLINE_MS ? 'online' : age <= DELAYED_MS ? 'delayed' : 'offline'
  const label = tone === 'online' ? '在线' : tone === 'delayed' ? '延迟' : '离线'
  const sleepMinutes = data.sleepLastNight?.minutes ??
    (data.derivedSleep ? Math.round(data.derivedSleep.hours * 60) : null)
  const today = data.today ?? {}
  const missing = new Set(data.missing ?? [])
  const toneColor = { online: 'var(--status-success)', delayed: 'var(--status-warning)', offline: 'var(--destructive)', none: 'var(--muted-foreground)' }[tone]
  return {
    tone,
    toneColor,
    label,
    ageText: ago(at),
    detail: age > ONLINE_MS ? `最后 ${ago(at)}` : `${ago(at)}上报`,
    last: at,
    battery: data.battery ?? null,
    metrics: [
      { label: '亮屏', value: today.screenMinutes == null ? '—' : `${today.screenMinutes}m` },
      { label: '解锁', value: today.unlocks == null ? '—' : String(today.unlocks) },
      { label: '步数', value: today.steps == null ? '—' : String(today.steps), note: missing.has('步数') ? '未上报' : null },
      { label: '睡眠', value: sleepMinutes == null ? '—' : `${Math.floor(sleepMinutes / 60)}h${String(sleepMinutes % 60).padStart(2, '0')}m`, note: data.derivedSleep ? '估算' : null }
    ],
    apps: (data.appsToday?.top ?? []).slice(0, 3),
    appTotal: data.appsToday?.totalMinutes ?? null,
    flags: [
      data.state?.network ? `网络 ${data.state.network}` : null,
      data.state?.dnd == null ? null : data.state.dnd ? '勿扰开' : '勿扰关',
      data.state?.screenOn == null ? null : data.state.screenOn ? '屏幕亮' : '屏幕灭'
    ].filter(Boolean),
    stale: data.stale === true
  }
}

const dot = (color) => h('span', {
  style: {
    display: 'inline-block',
    width: 8,
    height: 8,
    borderRadius: 999,
    background: color,
    flex: '0 0 auto'
  }
})

const label = (text, extra) => h('span', {
  className: 'text-muted-foreground',
  style: { fontSize: 11, letterSpacing: '0.02em', ...(extra ?? {}) }
}, text)

function statusHeader(v, right) {
  return h('div', { className: 'flex items-center gap-2', style: { minWidth: 0 } },
    dot(v.toneColor),
    h('span', { style: { fontSize: 13, fontWeight: 600 } }, v.label),
    h('span', { className: 'text-muted-foreground truncate', style: { fontSize: 11 } }, v.ageText),
    right ? h('span', { style: { marginLeft: 'auto', flex: '0 0 auto' } }, right) : null
  )
}

function metricCell(m) {
  return h('div', { key: m.label, style: { minWidth: 0 } },
    h('div', { className: 'text-muted-foreground', style: { fontSize: 10 } }, m.label),
    h('div', { style: { fontSize: 15, fontWeight: 600, fontVariantNumeric: 'tabular-nums', lineHeight: 1.35 } },
      m.value,
      m.note ? h('span', { className: 'text-muted-foreground', style: { fontSize: 9, marginLeft: 3 } }, m.note) : null
    )
  )
}

function metricsGrid(v, columns) {
  return h('div', {
    style: {
      display: 'grid',
      gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))`,
      gap: '8px 10px',
      marginTop: 8
    }
  }, v.metrics.map(metricCell))
}

function appRows(v, compact) {
  if (!v.apps.length) return label('暂无应用数据')
  const max = Math.max(...v.apps.map((a) => a.minutes || 0), 1)
  return h('div', { style: { display: 'flex', flexDirection: 'column', gap: 5, minWidth: 0 } },
    v.apps.map((a) => h('div', { key: a.name, style: { minWidth: 0 } },
      h('div', { className: 'flex items-baseline gap-2', style: { minWidth: 0 } },
        h('span', { className: 'truncate', style: { fontSize: 11 } }, a.name),
        h('span', { className: 'text-muted-foreground', style: { marginLeft: 'auto', fontSize: 10, fontVariantNumeric: 'tabular-nums' } }, `${a.minutes}m`)
      ),
      compact ? null : h('div', { style: { marginTop: 3, height: 4, borderRadius: 999, background: 'var(--border)' } },
        h('div', { style: { width: `${Math.max(6, Math.round((a.minutes / max) * 100))}%`, height: '100%', borderRadius: 999, background: 'var(--status-success)', opacity: 0.85 } })
      )
    ))
  )
}

function batteryLine(v) {
  if (!v.battery) return label('电量未上报')
  return h('span', { style: { fontSize: 13, fontVariantNumeric: 'tabular-nums' } },
    `${v.battery.level}%`,
    v.battery.charging ? h('span', { className: 'text-muted-foreground', style: { fontSize: 10, marginLeft: 3 } }, '充电中') : null
  )
}

function PhoneWidget({ size }) {
  const { data } = useLive('phone.status')
  if (!data) {
    return h('div', { className: 'flex h-full items-center justify-center text-xs text-muted-foreground' }, '加载中…')
  }
  const v = viewOf(data)

  if (size === 'sm') {
    return h('div', { className: 'flex h-full flex-col', style: { justifyContent: 'center', gap: 4 } },
      h('div', { className: 'flex items-center gap-2' }, dot(v.toneColor),
        h('span', { style: { fontSize: 13, fontWeight: 600 } }, v.label)),
      h('div', { style: { fontSize: 22, fontWeight: 650, fontVariantNumeric: 'tabular-nums', lineHeight: 1.1 } },
        v.battery ? `${v.battery.level}%` : '—'),
      h('div', { className: 'text-muted-foreground truncate', style: { fontSize: 10 } },
        v.last ? fmtClock(v.last) : '从未上报')
    )
  }

  if (size === 'md') {
    return h('div', { className: 'flex h-full flex-col', style: { justifyContent: 'space-between' } },
      h('div', null, statusHeader(v, batteryLine(v))),
      metricsGrid({ metrics: v.metrics.slice(0, 3) }, 3),
      h('div', { className: 'text-muted-foreground truncate', style: { fontSize: 10 } },
        [v.metrics[3] && v.metrics[3].value !== '—' ? `睡眠 ${v.metrics[3].value}${v.metrics[3].note ? ' ' + v.metrics[3].note : ''}` : null,
          v.flags.join(' · ')].filter(Boolean).join(' · ') || '缺少部分字段')
    )
  }

  if (size === 'wide') {
    return h('div', { className: 'flex h-full', style: { gap: 14, alignItems: 'stretch' } },
      h('div', { style: { flex: '0 0 34%', display: 'flex', flexDirection: 'column', gap: 4, minWidth: 0 } },
        statusHeader(v),
        h('div', null, batteryLine(v)),
        h('div', { className: 'text-muted-foreground', style: { fontSize: 10 } }, v.last ? `最后 ${fmtClock(v.last)}` : '从未上报'),
        v.flags.length ? h('div', { className: 'text-muted-foreground truncate', style: { fontSize: 10 } }, v.flags.join(' · ')) : null
      ),
      h('div', { style: { flex: '1 1 36%', borderLeft: '1px solid var(--border)', paddingLeft: 14, minWidth: 0 } },
        h('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0,1fr))', gap: '8px 12px' } },
          v.metrics.map(metricCell))
      ),
      h('div', { style: { flex: '1 1 30%', borderLeft: '1px solid var(--border)', paddingLeft: 14, minWidth: 0 } },
        h('div', { className: 'text-muted-foreground', style: { fontSize: 10, marginBottom: 4 } },
          v.appTotal == null ? '今日应用' : `今日应用 ${v.appTotal}m`),
        appRows(v, true)
      )
    )
  }

  // tall / lg：竖向详情
  return h('div', { className: 'flex h-full flex-col', style: { gap: 6, overflow: 'hidden' } },
    statusHeader(v, batteryLine(v)),
    h('div', { className: 'text-muted-foreground', style: { fontSize: 10 } },
      v.last ? `最后上报 ${fmtClock(v.last)} · ${v.ageText}` : '从未上报'),
    metricsGrid(v, 2),
    h('div', { style: { marginTop: 2, minWidth: 0 } },
      h('div', { className: 'text-muted-foreground', style: { fontSize: 10, marginBottom: 3 } },
        v.appTotal == null ? '今日应用' : `今日应用 · ${v.appTotal}m`),
      appRows(v, size === 'lg')
    ),
    v.flags.length ? h('div', { className: 'text-muted-foreground truncate', style: { fontSize: 10, marginTop: 'auto' } }, v.flags.join(' · ')) : null
  )
}

export default function apply(ctx) {
  ctx.slots.widget({
    id: 'phone.status',
    title: '手机',
    description: '手机连接、电量与今日状态',
    icon: 'heart-pulse',
    sizes: ['sm', 'md', 'wide', 'tall', 'lg'],
    size: 'md',
    order: 86,
    optional: true,
    component: PhoneWidget
  })
}
