# Phone Pulse

把手机状态推给家里的 ChatLuna，让早晚安基于真实作息，而不是模型的猜测。

- 服务端插件：`/srv/chatluna/kit/external/phone-status/index.mjs`（契约见 [`docs/architecture.md`](docs/architecture.md)）
- 方案取舍与候选 App 调研：[`docs/research.md`](docs/research.md)
- 包名 `miyakko.phonepulse`，minSdk 26 / targetSdk 35 / compileSdk 36（AGP 8.10.1，Health Connect 1.1.0 要求），Kotlin 2.0 + Compose。

## 发送什么

| 事件 | 字段 | 来源 |
|---|---|---|
| `battery` | 电量 0-100、是否充电 | BatteryManager |
| `state` | 亮屏、勿扰、网络类型 | PowerManager / NotificationManager / ConnectivityManager |
| `daily` | 今日步数、屏幕分钟数、解锁次数 | 计步器 / UsageStatsManager |
| `screen` | 亮屏/熄屏时间点（最近 24h，≤80 条） | UsageStatsManager（使用情况访问） |
| `usage` | 每个应用的前台分钟数（≤12 个，仅应用名与时长） | UsageStatsManager（使用情况访问） |
| `sleep` | 昨夜睡眠区间、时长 | Health Connect（有则发；没有时服务端用屏幕缺口推断） |

不发通知内容、聊天内容、应用内内容、精确位置；应用只发名称与前台分钟数。没有对应权限的字段整条不发，不填假值。

## 构建

```sh
cd /srv/services/phone-pulse
/opt/gradle-8.11.1/bin/gradle :app:assembleDebug
# 产物 app/build/outputs/apk/debug/app-debug.apk（约 12MB，2026-11-30 构建通过）
```

`local.properties` 指向 `sdk.dir=/opt/android-sdk`；依赖走 `~/.gradle/gradle.properties` 里的 `127.0.0.1:7890` 代理。

安装（vivo 每次 adb install 都会弹“安全守护 → 继续安装”，脚本会自动点掉，无需人工）：

```sh
scripts/install.sh            # 默认取 app/build/outputs/apk/debug/app-debug.apk
```

脚本把 APK 传到工作站（`ADB_HOST=win-clip`），用工作站的 adb 装到 `10CF8403GA0049P`；
检测到 `com.android.packageinstaller` 的确认框时自动点「继续安装」（坐标 540,2120）。

## 配对

1. 手机上填服务器地址（如 `https://chatluna.bren9np.local` 或内网 `http://192.168.0.107:5028`）与令牌。
2. 令牌在服务器：`/root/chatluna/data/phone-status/token`（0600）。换令牌 = 删文件并重启 `chatluna.service`，再回 App 重新配对。
3. 「测试连接」会区分 `tls` / `timeout` / `auth` / `dns`，失败原因不糊成“网络错误”。
4. 保存后会立即上报一次，之后按节拍（15/30/60/120 分钟）由系统闹钟唤醒上报。

## 权限

| 权限 | 用途 | 不给会怎样 |
|---|---|---|
| Health Connect（睡眠、步数） | 昨夜睡眠、今日步数 | 对应事件不发 |
| 使用情况访问 | 屏幕时间、解锁次数、亮/熄屏时间点、每应用前台时长 | 对应事件不发 |
| 身体活动 | 计步器 | `daily.steps` 缺失 |
| 勿扰访问 | 勿扰状态 | `state.dnd` 不发 |
| 网络状态 | 网络类型 | `state.network` 为空 |

## 服务端配置（WebUI → 插件设置 → 手机状态）

| 键 | 默认 | 作用 |
|---|---|---|
| `token` / `tokenFile` | 自动生成 | 上报令牌（0600） |
| `ownerIds` | `[]` | 手动主人；留空则用 WebUI「设置主人」的 level 5 用户 |
| `injectPrompt` | `true` | 私聊注入 `[手机状态]` 块 |
| `injectGroup` | `false` | 群聊注入（默认关） |
| `overrideGreetings` | `true` | 自动改写 greet:morning/night 的唤醒提示，要求先调 `phone_status` |
| `staleMinutes` / `retentionDays` / `dailyRetentionDays` | 180 / 30 / 400 | 过期与保留 |

## 卸载 / 禁用时的收尾

- WebUI 里卸载或禁用插件时，插件的 dispose 会：把所有 `greet:*` 里追加的 “先调 phone_status” 去掉；删除自己建的 `phone-greet:*` 任务。reload 不清理（新实例会立即按配置重建）。
- 离线场景（停服务、直接删 `chatluna.yml` 节点）dispose 不会执行，用脚本补：

```sh
systemctl stop chatluna
python3 scripts/phone-status-offline-cleanup.py --db /root/chatluna/data/chatluna.db
systemctl start chatluna
```

- 故意保留的数据：`chatluna_phone_events` 历史、`/root/chatluna/data/phone-status/token`。需要彻底清掉时手工删表与令牌文件。

## 后台保活与界面

- 前台服务 `PulseService`（`specialUse`）只负责让进程常驻、挂一条低优先级通知，**自己不轮询**；`dataSync` 在 Android 15 上 24 小时只允许 6 小时，会被系统掐掉，所以运行时用 `specialUse`，`dataSync` 只留给 Android 10-13。
- 上报节拍由 `AlarmManager.setAndAllowWhileIdle` 的一次性唤醒驱动（`PulseAlarmReceiver`）：醒来跑一轮、发完再排下一次；要醒的时刻落在静默时段就直接排到静默结束，夜里零唤醒。非精确闹钟，不需要 `SCHEDULE_EXACT_ALARM`，Doze 下也能醒。
- 每次唤醒只有 `goAsync` 的约 10 秒窗口，所以整轮网络操作压到 6 秒预算（`Sync.run(budgetMs=6000)`）：发不完留在离线队列里，下一轮接着发。
- 重启或覆盖安装后由 `BootReceiver` 把服务、WorkManager 与闹钟接回来。**vivo 的「自启动」不在白名单时，系统会以 `skip for auto start` 直接跳过这条广播**（2026-12-04 实测），所以系统设置里必须允许自启动 + 后台高耗电。
- 设置页有「后台保活」项，直接请求电池优化豁免；Android 13+ 首次启动会请求通知权限，否则前台服务的通知会被系统静默丢弃。
- WorkManager 周期任务保留为兜底，节拍与设置页一致。
- 静默时段用系统时间选择器（`Theme_DeviceDefault_Dialog_Alert`，走 OEM 皮肤），24 小时静默条可视化。
- 「今天」页标题下有一行弱提示：`上次上报 MM-DD HH:mm · N 分钟前`，用绿/琥珀/红点表示新鲜度；失败时追加一条短错误。

## 行为边界

- 静默时段（默认 23:00-07:00）定时任务跳过；手动「立即上报」不受限。
- 服务器不可达时整条 payload 进本地队列（最多 20 条 / 单条 32KB），恢复后按顺序补发。
- 不做前台常驻服务：WorkManager 在 Doze 下会被合并，节拍不保证准点；这是为每天只看 10 秒的工具刻意做的取舍。
- 不做云端账号、分析 SDK、崩溃上报。

## 已知缺口

- Health Connect 目前只读睡眠与步数；心率/HRV/运动留给后续版本的适配器（HC Webhook / Life Dashboard）。
- 锁屏解锁次数用 `USER_PRESENT` 事件近似；不同 ROM 的事件密度不同。
- vivo / OriginOS 可能要求把 App 加入电池优化白名单，否则后台任务会被推迟。
