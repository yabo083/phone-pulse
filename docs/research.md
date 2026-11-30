# 手机状态上报：方案调研与取舍

调研时间 2026-11-30。目标：让家里 ChatLuna 的 bot 在写早晚安时引用真实的手机状态（睡眠、步数、屏幕时间、电量、勿扰等），而不是靠猜。

## 结论先行

| 层 | 选择 | 理由 |
|---|---|---|
| 服务端 | 自研 ChatLuna v2 插件 `phone-status` | 没有任何现成插件提供“工具 + 提示词块”形态；摄入契约必须由我们定义 |
| 手机端（现在） | 自研 Android App `Phone Pulse` | 现有开源 App 只覆盖健康数据，不报电量/充电/亮屏/勿扰；早晚安最需要的恰恰是后者 |
| 手机端（可选补充） | 适配 HC Webhook / Life Dashboard 的 webhook | 想拿全量健康数据（心率、HRV、运动、血氧）时，不必自己重写 |

## 候选清单（GitHub 实测）

| 项目 | 平台 | 覆盖数据 | 传输 | 许可 | 缺口 |
|---|---|---|---|---|---|
| [mcnaveen/health-connect-webhook](https://github.com/mcnaveen/health-connect-webhook) | Android + iOS | 31 类 Health Connect：睡眠含分期、步数、心率、HRV、运动、体重等；JSON 与 Protobuf/gRPC；本地 HTTP 只读 | `POST` 到你配置的 webhook；支持自定义 header；失败重试 + 下次补发；间隔/定时/手动 | AGPL-3.0（商用分发需另授权） | 无屏幕时间、无电量/充电/勿扰/解锁；只能配一个增量窗口 |
| [owen282000/life-dashboard-companion-app](https://github.com/owen282000/life-dashboard-companion-app) | Android（iOS 有同门 App） | 41 类 + 每应用屏幕时间（含日界与过滤）；每应用来源与记录 ID；回填 30 天~5 年 | webhook / MQTT / Home Assistant；HMAC 签名；QR 配对 | MIT（源码可读，商店版收费） | 设备电源/勿扰/解锁仍不覆盖；目标是 HA 生态，接入自建契约要写适配 |
| [Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge) | Android | 手环/表的睡眠、心率、运动（不经厂商云） | 本地数据库 + 导出；webhook 需 fork | GPL-3.0 | 只覆盖手环；接服务端要二次开发 |
| [tszheichoi/Sensor Logger](https://github.com/tszheichoi/SensorLogger) | Android + iOS | 原始传感器流（加速度、陀螺仪、GPS、气压……） | HTTP/WebSocket 推送 | 免费增值、源码可见 | 传感器原始流，不是“生活状态”；数据量大，不适合直接进对话上下文 |
| [HTTP Shortcuts](https://http-shortcuts.rmy.ch/) | Android | 任意可读系统状态（宏组合），可定时/触发 | `POST` 任意 JSON | 开源（Apache-2.0） | 需要自己写宏；无 Health Connect 结构化读取 |
| Home Assistant Companion / OwnTracks | Android/iOS | 位置、电量、通知、部分传感器 | 只推到 HA / MQTT | 开源 | 引入 HA 整套依赖，过重 |
| MacroDroid / Tasker | Android | 几乎任意状态 | HTTP 动作 | 闭源 | 可作为过渡，不适合长期维护 |

## 为什么自研 App

早晚安的个性化主要靠四件事：昨夜睡了多久、几点醒、今天动了多少、现在手机是什么状态（在充电/勿扰/没网）。前两项 Health Connect 能给，后两项只有设备侧能读；现有开源 App 没有一个同时覆盖，而把 MacroDroid 宏当作长期方案不可维护。

自研 App 的代价是 Health Connect 只读睡眠与步数两类（够生成问候），换来的是：单一契约、无第三方许可约束、可以按需加事件（例如“深夜仍在亮屏”）。

## 兼容策略

插件摄入端点是白名单规范化，不绑定自家 App。后续要接 HC Webhook / Life Dashboard 时，只需在插件里加一个 `POST /phone/v1/ingest/<source>` 适配器，把它们的 payload 映射成同一组事件；不需要改工具、提示词块或数据库。

## 关键事实（影响设计）

- Health Connect 在 vivo 上由系统“健康连接”提供，数据来自手表/手环/手机自身；睡眠与步数是聚合值，按天边界读取即可，不需要常驻前台服务。
- WorkManager 周期任务下限 15 分钟，系统会做 Doze 合并；想准点必须前台服务 + 常驻通知，对“每天看 10 秒”的工具不值得。
- 读取“屏幕时间/解锁”需要用户手动授予“使用情况访问”，这是特殊权限，必须在设置里引导，不能静默申请。
- Android 9+ 读取勿扰需要“勿扰访问”授权；未授权时不上报该字段，而不是报 `false`。
