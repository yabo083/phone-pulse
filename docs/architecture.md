# 手机状态上报：架构与契约

版本 1，2026-11-30。实现：ChatLuna v2 插件 `index.mjs` + Android App `Phone Pulse`（本仓库）。

## 1. 数据契约

一次上报是一个 JSON 对象：

```json
{
  "v": 1,
  "device": "vivo-v2425a",
  "sentAt": "2026-11-30T20:10:00+08:00",
  "events": [
    { "kind": "battery", "at": "2026-11-30T20:10:00+08:00", "data": { "level": 82, "charging": true } },
    { "kind": "state",   "at": "2026-11-30T20:10:00+08:00", "data": { "dnd": false, "screenOn": true, "network": "wifi" } },
    { "kind": "daily",   "day": "2026-11-30", "at": "2026-11-30T20:10:00+08:00", "data": { "steps": 6420, "screenMinutes": 192, "unlocks": 48 } },
    { "kind": "sleep",   "data": { "start": "2026-11-30T00:14:00+08:00", "end": "2026-11-30T06:56:00+08:00", "minutes": 402, "stages": [{ "stage": "deep", "minutes": 88 }] } }
  ]
}
```

- **kind 白名单**：`battery` / `state` / `sleep` / `daily` / `usage` / `screen` / `workout` / `heart` / `location`。未知 kind 与未知字段直接丢弃，不入库。
- `screen`：`{ at, data: { on } }`，亮屏/熄屏时间点；App 每次上报最近 24 小时的转变，最多 80 条。
- `usage`：`{ day, data: { apps: [{ name, minutes }], totalMinutes } }`，每个应用的前台时长，最多 12 个；只发应用名与分钟数，不发内容。
- **单位**：电量 0-100；时长为分钟；步数为整数；时间一律 ISO-8601 带偏移。
- **day**：服务端按 `config.timezone`（默认 `Asia/Shanghai`）从时间戳派生，不信任客户端的时区运算；`daily` 事件必须自带 `day`。
- **幂等键**：样本 `${device}:${kind}:${at}`；`daily` `${device}:daily:${day}`；`usage` `${device}:usage:${day}`；`sleep` `${device}:sleep:${start}`。
- **乱序规则**：同键旧 `at` 丢弃；`daily` 是当天累计值，逐字段取大（步数/屏幕时间回退不会把数字改小）。
- **体积上限**：请求体 64KB、单条事件 200 个、单条 value 序列化后 2KB。

## 2. 摄入

| 项 | 值 |
|---|---|
| `POST /phone/v1/ingest` | 上报（Bearer 令牌） |
| `GET /phone/v1/ping` | 连通性/令牌校验 |
| `GET /phone/v1/status` | 与 `phone_status` 工具同源，供 App/面板调试 |
| `GET /phone/v1/history?days=1..31` | 与 `phone_history` 工具同源 |

- 鉴权：`Authorization: Bearer <token>` 或 `x-phone-token`，SHA-256 摘要后 `timingSafeEqual`。令牌优先级：`config.token` > `tokenFile`（默认 `data/phone-status/token`，相对插件 baseDir，自动生成 0600）。
- 限流：按 device 240 次/小时，内存计数表最多 64 个键，满了淘汰最旧的。
- 入口裁剪：先看 `content-length`，再流式累计；超 64KB 立刻 `reader.cancel()` 返回 413，绝不读完再判断。
- 事件发布：仅当有写入时 `ctx.emit('chatluna/phone-ingest', {...})`；没有订阅者不产生额外开销。

## 3. 存储与保留

单表 `chatluna_phone_events`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | string | 幂等键（主键） |
| `device` / `kind` / `day` | string | 维度 |
| `at` | integer | 样本时间（epoch ms） |
| `value` | text | 白名单裁剪后的 JSON（≤2KB） |
| `updated_at` | integer | 写入时间 |

索引 `device` / `kind` / `day` / `at`。保留：样本类（battery/state/heart/location）`retentionDays`（默认 30 天），按天类（sleep/daily/workout）`dailyRetentionDays`（默认 400 天）。清理在插件启动时与每 6 小时执行一次。按当前上报频率（每小时 1 次 + 每天 1 条汇总），30 天约 800 行，无需分区。

## 4. 工具面

### `phone_status`

无参数，返回约 1KB：

```json
{ "available": true, "device": "vivo-v2425a", "now": "2026-11-30 20:18",
  "lastReportMinutes": 8, "stale": false,
  "battery": { "level": 82, "charging": true, "minutesAgo": 8 },
  "state": { "dnd": false, "screenOn": true, "network": "wifi" },
  "sleepLastNight": { "day": "2026-11-30", "start": "00:14", "end": "06:56", "minutes": 402, "stages": ["deep:88"] },
  "today": { "steps": 6420, "screenMinutes": 192, "unlocks": 48 },
  "missing": ["睡眠", "电量"] }
```

超过 `staleMinutes`（默认 180）标记 `stale` 并给出 `note`；没有上报时 `available:false`。

### `phone_history`

参数 `days` 1-31（默认 7）。返回 `rows[]`（每天 `sleep{minutes,wake}` / `steps` / `screenMinutes` / `unlocks`）、`averages`、`missingDays[]`。行数上限 = `days`，约 2KB。

工具只读、`deferred: false`，由模型按需调用（不做自动注入，见第 5 节）。

## 5. 插件能力面（当前实现）

`index.mjs` 只提供两个只读工具与一组上报/查询路由，**不做**提示词自动注入、不做主人绑定（无 `ownerIds` / `ownerInitialized` / `injectPrompt` / `injectGroup` / `injectMaxAgeMinutes`），也**不**改写 ChatLuna 的早晚安定时任务（无 `overrideGreetings`，不调用 `ctx.schedule`）。问候是否引用真实数据完全由模型按需调用工具决定。

### 5.1 工具

- `phone_status` / `phone_history`：只读，`deferred: false`，由模型按需调用（见第 4 节）。
- 不注册 `context` 区块，不向系统提示词注入任何手机状态文本，也不处理主人身份规则。

### 5.2 HTTP 路由

- `POST /phone/v1/ingest`：Bearer 令牌鉴权，接收上报并入库。
- `GET /phone/v1/ping`：连通性/令牌校验。
- `GET /phone/v1/status`、`GET /phone/v1/history?days=1..31`：与两个工具同源，供 App 与面板调试。

### 5.3 WebUI 状态与小组件

- 通过可选注入 `chatluna:webui` 调用 `webui.exclude('/phone')`，避免 shell 路由吞掉插件自己的 `/phone` GET。
- 注册只读状态 `phone.status`：`get` 返回与 `phone_status` 同源的 `status()`，`refreshOn: ['chatluna/phone-ingest']`；WebUI 仪表盘订阅该状态，并在摄入事件后刷新。
- 通过 `webui.addEntry` 加载 `web/client.js` 小组件（按 `entry` 动态加载）。

### 5.4 可选清理脚本

`scripts/phone-status-offline-cleanup.py` 是可选的历史数据清理工具，安装与运行时都不需要它：用于从旧版 `chatluna.db` 中删除遗留的 `phone-greet:` 定时任务，并还原被追加过提示后缀的 `greet:` 任务 reason。`--db` 必填（无默认路径），`--force` 可跳过 `chatluna.service` 运行检查。

## 6. 手机端

### 6.0 可靠性（2026-12-01 实测）

- 故障：vivo 把 App 冻结后，WorkManager 周期任务不再执行（14:41 之后 74 分钟无上报），且未申请电池优化豁免。
- 方案（2026-12-04 迭代）：前台服务 `specialUse` 常驻但不再轮询；上报节拍交给 `AlarmManager.setAndAllowWhileIdle` 的一次性唤醒（`PulseAlarmReceiver`，6 秒网络预算，`goAsync`）；`BootReceiver` 在开机/覆盖安装后接回服务、WorkManager 与闹钟；WorkManager 兜底；设置页请求电池优化豁免；仍需要在 OEM 设置里允许自启动/后台高耗电（vivo 会以 `skip for auto start` 跳过未白名单的清单广播）。
- 为什么不用 `dataSync`：Android 15（API 35）起 `dataSync` 前台服务每 24 小时只允许累计 6 小时，超时由系统停掉；`specialUse` 没有该时长限制，且允许从 `BOOT_COMPLETED` 启动。
- 为什么还要常驻通知：OEM 冻结需要前台进程兜底；但通知文案只在状态变化时刷新，不再每分钟重写。
- 计步：`TYPE_STEP_COUNTER` 的累计值在该机长期不变且 Health Connect 无步数；客户端改为“只上报增量，0 视为未测到”，服务端按 missing 处理，不再伪造 0 步。


- 采集：BatteryManager（电量/充电）、PowerManager（亮屏）、NotificationManager（勿扰，需授权）、ConnectivityManager（网络）、UsageStatsManager（今日屏幕分钟数、解锁次数、亮/熄屏时间点、每应用前台时长，需“使用情况访问”）、SensorManager `TYPE_STEP_COUNTER`（今日步数，需“身体活动”权限，按天基线差）、Health Connect（昨夜睡眠，可选）。
- 步数基线：计步器是开机累计值；当天第一次读到时把当前值当基线，所以 App 当天首次运行之前的步数拿不到。跨天后的基线由周期任务在凌晨附近捕获。
- 隐私：不发通知内容、聊天内容、应用内内容或位置；只发应用名与前台分钟数。
- 上报：闹钟唤醒（`setAndAllowWhileIdle`，节拍 15/30/60/120 分钟）+ WorkManager 周期任务兜底；手动“立即上报”不受静默时段限制；静默时段（默认 23:00-07:00）不排闹钟，下一轮直接排到静默结束。
- 离线：整条 payload 存本地 `outbox.json`，上限 20 条 / 单条 32KB，成功前按顺序补发；失败不丢数据但也不无限增长。
- 隐私：不采集应用列表、通知内容、精确位置；配对只存服务器地址与令牌；不引入账号体系。

## 6.1 睡眠的两条来源

1. Health Connect 的 `SleepSessionRecord`（手环/健康 App 写入时才有）；vivo/OriginOS 的“健康连接”当前没有写入睡眠记录，读回为空。
2. 没有 HC 睡眠时，用夜里的屏幕缺口推断：最后一次熄屏（20:00 后或凌晨 4 点前）到下一次亮屏且不晚于 12:00，缺口 ≥60 分钟，取最长的一段，输出 `derivedSleep` 且 `source: "screen-off-gap"`——明确标注是推断，不是实测。

## 7. 不变量

1. 任一请求占用的内存 ≤ 64KB 载荷 + 200 个事件对象；超出即拒绝。
2. 同一幂等键在任意重复投递下只产生一行，`daily` 计数单调不减。
3. 工具输出有界：`phone_status` ≤ 约 1KB，`phone_history` ≤ 31 行、约 2KB。
4. 数据生命周期有界：样本 30 天、日汇总 400 天，超期物理删除。
5. 无推送数据时不影响对话：工具返回 `available:false`，不抛错。

## 8. 四问自审

- **10MB 脏载荷**：`content-length` 先挡；分块流累计到 64KB 即取消连接并 413；进入内存的峰值不超过 64KB；不落盘、不回显。
- **异步倒挂**：摄入只在单个事件循环内完成“解析 → 裁剪 → 批量 upsert”，没有串行外部 I/O；`daily` 合并按 `at` 单调，晚到的旧包被丢。工具读取是本地 SQLite，单次 4 条小查询。
- **静默状态变异**：每次写入有 `updated_at` 与事件 `chatluna/phone-ingest`；同键覆盖只在 `at` 更大时发生，旧包不覆盖新包。
- **24 小时常驻增长**：限流表 64 键硬上限；数据库有保留期清理；工具不缓存结果集。

## 9. 不在本期范围

- 拉取模式（服务器主动连手机）：手机没有稳定入站地址，收益低于成本。
- 全量健康适配（心率/HRV/运动）：先接 HC Webhook 适配器，不重写采集。
- WebUI 面板卡片：先由 App 自身“今日状态”承担，面板需求出现再加。
