# Phone Pulse & `chatluna-plugin-phone-status`

把手机的电量、昨夜睡眠、今日步数、屏幕时长与网络/勿扰状态，通过超低功耗伴侣 App 静默同步给 [ChatLuna v2](https://github.com/ChatLunaLab/v2-mirror)，让早晚安问候与日常对话基于真实作息，而非模型猜测。

本仓库同时包含三部分：
- **ChatLuna v2 插件（npm：`chatluna-plugin-phone-status`）**：提供 `/phone/v1/*` 上报端点、`phone_status` / `phone_history` 只读工具与 WebUI 仪表盘小组件（[`index.mjs`](index.mjs)、[`web/client.js`](web/client.js)）。
- **Android 原生客户端（`app/`）**：Kotlin + Jetpack Compose，R8 压缩 Release 仅约 **1.3 MB**，一次性 `AlarmManager` 指数退避 + `WorkManager` 新鲜度兜底 + 单遍 `UsageStatsManager` 采集，待机极低耗电。
- **iOS 原生客户端（`ios/`）**：纯 SwiftUI 仅约 **420 KB**，HealthKit 后台变更推送（`HKObserverQuery`）+ `BGAppRefreshTask` + 原生快捷指令 `AppIntents`（零后台轮询）。

---

## 1. 安装服务端插件（ChatLuna v2）

```bash
npm install chatluna-plugin-phone-status
```

在 ChatLuna WebUI 的 **插件设置 → 手机状态** 中启用插件，配置或复制自动生成的上报令牌（默认自动生成于 `data/phone-status/token`，权限 `0600`）。

### 插件配置项

| 配置键 | 默认值 | 说明 |
|---|---|---|
| `token` | 空 | 手动指定上报令牌（优先级高于 `tokenFile`） |
| `tokenFile` | `data/phone-status/token` | 令牌文件路径（相对或绝对路径，不存在时自动生成 `0600` 令牌） |
| `timezone` | `Asia/Shanghai` | 统计归属日期与作息窗口所用时区 |
| `staleMinutes` | `180` | 超过该分钟数未上报则标记为过期 |
| `retentionDays` | `30` | 明细样本（电量/状态/心率/亮熄屏）保留天数 |
| `dailyRetentionDays` | `400` | 日汇总（睡眠/步数/屏幕时长/应用汇总）保留天数 |

---

## 2. 安装手机客户端（Android / iOS）

从 [GitHub Releases](https://github.com/yabo083/phone-pulse/releases) 下载对应构建：

- **Android**：下载 `PhonePulse-vX.Y.Z-android-release.apk` 直接安装。
- **iOS**：下载 `PhonePulse-vX.Y.Z-ios-unsigned.ipa`，通过 TrollStore / AltStore / SideStore / Sideloadly 或 Xcode 签名安装。

### 一键配对

支持任意以下方式填入服务器地址与令牌：
1. 直接点击或复制 `phonepulse://pair?url=https://your-host:5028&token=YOUR_TOKEN` 链接，在 App 首页点 **「一键粘贴配对码」**；
2. 粘贴包含 URL 和令牌的多行文本或 JSON；
3. 在已配对设备上打开 **设置 → 复制配对链接**，发给另一台手机（Android ↔ iOS 互通）。

---

## 3. 数据与隐私边界

| 事件 | 字段 | Android 来源 | iOS 来源 |
|---|---|---|---|
| `battery` | 电量 0–100、充电状态 | BatteryManager | UIDevice |
| `state` | 亮屏、省电模式、勿扰、网络类型 | Power/Notification/Connectivity | ProcessInfo / NWPathMonitor |
| `daily` | 步数、屏幕分钟数、解锁次数、距离/活动分钟 | Health Connect / 计步器 / UsageStats | HealthKit |
| `sleep` | 昨夜入睡/醒来时间、总时长与分期（深睡/核心/REM） | Health Connect（或服务端按熄屏缺口估算） | HealthKit（支持分期） |
| `heart` | 最近 3 小时心率（bpm） | — | HealthKit |
| `screen` / `usage` | 最近 24h 亮熄屏点、今日 Top 12 应用时长 | UsageStatsManager | — |

**绝不采集**：通知正文、聊天内容、应用内页面内容、精确 GPS 位置。无权限的字段整条跳过，不伪造零值。

---

## 4. 本地构建

### 服务端插件校验与测试
```bash
npm run check
npm test
npm pack --dry-run
```

### Android Release APK
```bash
gradle :app:testDebugUnitTest :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

### iOS Release IPA（macOS + Xcode + XcodeGen）
```bash
cd ios
xcodegen generate
xcodebuild -project PhonePulse.xcodeproj -scheme PhonePulse -configuration Release -sdk iphoneos CODE_SIGNING_ALLOWED=NO build
```

---

## 5. CI/CD 与 npm OIDC 发布

- [`.github/workflows/ci.yml`](.github/workflows/ci.yml)：每次 Push / PR 自动运行插件语法与单测、Android 单测 + Release APK、iOS Release IPA 构建。
- [`.github/workflows/publish.yml`](.github/workflows/publish.yml)：推送 `v*` 标签（如 `git tag v0.3.0 && git push origin v0.3.0`）后自动：
  1. 通过 **npm OIDC Trusted Publishing**（`id-token: write`，无需配置 `NPM_TOKEN`）发布 `chatluna-plugin-phone-status` 并附带 `--provenance`；
  2. 构建并上传 Android Release APK（支持配置仓库 Secrets `ANDROID_KEYSTORE_BASE64`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD` 进行稳定签名）与 iOS Unsigned IPA；
  3. 从 `CHANGELOG.md` 提取更新说明并创建附带双端构建产物的 GitHub Release。

## License

[MIT](LICENSE)
