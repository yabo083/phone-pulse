import BackgroundTasks
import Foundation

struct SyncOutcome {
    let ok: Bool
    let kind: String
    let message: String
    let sent: Int
}

actor SyncEngine {
    static let shared = SyncEngine()
    static let bgTaskId = "miyakko.phonepulse.refresh"

    private let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        f.timeZone = TimeZone.current
        return f
    }()

    private let dayFormatter: DateFormatter = {
        let f = DateFormatter()
        f.calendar = Calendar(identifier: .gregorian)
        f.dateFormat = "yyyy-MM-dd"
        f.timeZone = TimeZone.current
        return f
    }()

    private lazy var session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 8
        cfg.timeoutIntervalForResource = 12
        cfg.waitsForConnectivity = false
        cfg.httpAdditionalHeaders = ["Accept-Encoding": "gzip"]
        return URLSession(configuration: cfg)
    }()

    /// 防止 `await session.data` 挂起期间其他路径（手动 / 后台观察者 / BGTask）重入 run。
    private var isSyncing = false

    func buildPayloadJSON(from snapshot: PhoneSnapshot, pretty: Bool = false) -> String? {
        let nowStr = isoFormatter.string(from: Date())
        let dayStr = dayFormatter.string(from: Date())
        var events: [[String: Any]] = []

        if let level = snapshot.batteryLevel {
            var data: [String: Any] = ["level": level]
            if let charging = snapshot.charging { data["charging"] = charging }
            events.append(["kind": "battery", "at": nowStr, "data": data])
        }

        var stateData: [String: Any] = [
            "batterySaver": snapshot.lowPowerMode,
            "network": snapshot.network
        ]
        if snapshot.network.isEmpty { stateData.removeValue(forKey: "network") }
        if !stateData.isEmpty {
            events.append(["kind": "state", "at": nowStr, "data": stateData])
        }

        var dailyData: [String: Any] = [:]
        if let steps = snapshot.steps { dailyData["steps"] = steps }
        if let dist = snapshot.distanceM { dailyData["distanceM"] = dist }
        if let active = snapshot.activeMinutes { dailyData["activeMinutes"] = active }
        if !dailyData.isEmpty {
            events.append(["kind": "daily", "day": dayStr, "at": nowStr, "data": dailyData])
        }

        if let bpm = snapshot.heartBpm {
            let hrAt = isoFormatter.string(from: snapshot.heartAt ?? Date())
            events.append(["kind": "heart", "at": hrAt, "data": ["bpm": bpm]])
        }

        if let sleep = snapshot.sleep {
            var data: [String: Any] = [
                "start": isoFormatter.string(from: sleep.start),
                "end": isoFormatter.string(from: sleep.end),
                "minutes": sleep.minutes
            ]
            if !sleep.stages.isEmpty {
                data["stages"] = sleep.stages.map { ["stage": $0.stage, "minutes": $0.minutes] }
            }
            events.append(["kind": "sleep", "data": data])
        }

        let payload: [String: Any] = [
            "v": 1,
            "device": HealthCollector.deviceId(),
            "sentAt": nowStr,
            "events": events
        ]

        let opts: JSONSerialization.WritingOptions = pretty ? [.prettyPrinted, .sortedKeys] : []
        guard let data = try? JSONSerialization.data(withJSONObject: payload, options: opts) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func pingDirect(serverUrl: String, token: String) async -> SyncOutcome {
        let base = PairingParser.normalizeUrl(serverUrl)
        let cleanToken = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !base.isEmpty, !cleanToken.isEmpty, let url = URL(string: "\(base)/phone/v1/ping") else {
            return SyncOutcome(ok: false, kind: "invalid", message: "请检查服务器地址格式", sent: 0)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("Bearer \(cleanToken)", forHTTPHeaderField: "Authorization")

        do {
            let (_, resp) = try await session.data(for: req)
            guard let http = resp as? HTTPURLResponse else {
                return SyncOutcome(ok: false, kind: "network", message: "未收到服务器响应", sent: 0)
            }
            if (200...299).contains(http.statusCode) {
                return SyncOutcome(ok: true, kind: "ok", message: "连接成功", sent: 0)
            }
            let kind = errorKind(http.statusCode)
            return SyncOutcome(ok: false, kind: kind, message: humanHint(kind), sent: 0)
        } catch {
            let kind = classify(error)
            return SyncOutcome(ok: false, kind: kind, message: humanHint(kind), sent: 0)
        }
    }

    /// 供 HealthKit 后台观察者调用：如果距离上次上报还很新鲜且没有积压队列，直接零耗电跳过。
    func syncIfDue(trigger: String) async {
        let prefs = PrefsStore.shared
        guard prefs.isPaired else { return }
        let hour = Calendar.current.component(.hour, from: Date())
        if prefs.isQuiet(hour: hour) { return }
        let minGap = TimeInterval(max(15, prefs.intervalMinutes) * 60) * 0.6
        if prefs.lastReportAt > 0,
           Date().timeIntervalSince1970 - prefs.lastReportAt < minGap,
           OutboxStore.shared.count == 0 {
            return
        }
        _ = await run(manual: false)
    }

    func run(manual: Bool = false, preCollected: PhoneSnapshot? = nil) async -> SyncOutcome {
        guard !isSyncing else {
            return SyncOutcome(ok: false, kind: "busy", message: "已有同步正在进行", sent: 0)
        }
        isSyncing = true
        defer { isSyncing = false }
        let prefs = PrefsStore.shared
        guard prefs.isPaired else {
            return SyncOutcome(ok: false, kind: "unpaired", message: "还没有连接服务器", sent: 0)
        }
        let hour = Calendar.current.component(.hour, from: Date())
        if !manual && prefs.isQuiet(hour: hour) {
            scheduleBackgroundRefresh()
            return SyncOutcome(ok: true, kind: "quiet", message: "夜间静默中，跳过上报", sent: 0)
        }

        let snapshot: PhoneSnapshot
        if let pre = preCollected {
            snapshot = pre
        } else {
            snapshot = await HealthCollector.shared.collectSnapshot()
        }

        guard let payload = buildPayloadJSON(from: snapshot) else {
            return SyncOutcome(ok: false, kind: "empty", message: "没有可上报的状态数据", sent: 0)
        }

        if !NetworkProbe.shared.isOnline {
            OutboxStore.shared.add(payload)
            let msg = humanHint("offline")
            prefs.recordFailure(message: msg)
            scheduleBackgroundRefresh()
            return SyncOutcome(ok: false, kind: "offline", message: msg, sent: 0)
        }

        guard let url = URL(string: "\(prefs.serverUrl)/phone/v1/ingest") else {
            return SyncOutcome(ok: false, kind: "invalid", message: "服务器地址无效", sent: 0)
        }

        var queue = OutboxStore.shared.read()
        if !queue.contains(payload) { queue.append(payload) }

        var sent = 0
        while !queue.isEmpty {
            if Task.isCancelled {
                OutboxStore.shared.write(queue)
                return SyncOutcome(ok: false, kind: "cancelled", message: "已取消", sent: sent)
            }
            let item = queue[0]
            var req = URLRequest(url: url)
            req.httpMethod = "POST"
            req.setValue("Bearer \(prefs.token)", forHTTPHeaderField: "Authorization")
            req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            req.httpBody = item.data(using: .utf8)

            do {
                let (_, resp) = try await session.data(for: req)
                guard let http = resp as? HTTPURLResponse else {
                    OutboxStore.shared.write(queue)
                    let msg = humanHint("network")
                    prefs.recordFailure(message: msg)
                    scheduleBackgroundRefresh()
                    return SyncOutcome(ok: false, kind: "network", message: msg, sent: sent)
                }
                if (200...299).contains(http.statusCode) {
                    queue.removeFirst()
                    sent += 1
                    OutboxStore.shared.write(queue)
                } else {
                    OutboxStore.shared.write(queue)
                    let kind = errorKind(http.statusCode)
                    let msg = humanHint(kind)
                    prefs.recordFailure(message: msg)
                    scheduleBackgroundRefresh()
                    return SyncOutcome(ok: false, kind: kind, message: msg, sent: sent)
                }
            } catch {
                OutboxStore.shared.write(queue)
                if Task.isCancelled {
                    return SyncOutcome(ok: false, kind: "cancelled", message: "已取消", sent: sent)
                }
                let kind = classify(error)
                let msg = humanHint(kind)
                prefs.recordFailure(message: msg)
                scheduleBackgroundRefresh()
                return SyncOutcome(ok: false, kind: kind, message: msg, sent: sent)
            }
        }

        prefs.recordSuccess()
        scheduleBackgroundRefresh()
        return SyncOutcome(ok: true, kind: "ok", message: "已同步", sent: sent)
    }

    nonisolated func registerBackgroundTasks() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.bgTaskId, using: nil) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            // 正常完成与过期取消两条路径并发竞争，用一次性标志保证 setTaskCompleted 只调用一次。
            let completed = OnceFlag()
            let work = Task {
                let outcome = await SyncEngine.shared.run(manual: false)
                if completed.tryClaim() {
                    refreshTask.setTaskCompleted(success: outcome.ok || outcome.kind == "quiet")
                }
            }
            refreshTask.expirationHandler = {
                work.cancel()
                if completed.tryClaim() {
                    refreshTask.setTaskCompleted(success: false)
                }
            }
        }
    }

    nonisolated func scheduleBackgroundRefresh() {
        let prefs = PrefsStore.shared
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.bgTaskId)
        guard prefs.isPaired else { return }
        let request = BGAppRefreshTaskRequest(identifier: Self.bgTaskId)
        request.earliestBeginDate = prefs.nextSyncDate()
        try? BGTaskScheduler.shared.submit(request)
    }

    private func errorKind(_ status: Int) -> String {
        switch status {
        case 401, 403: return "auth"
        case 413: return "size"
        case 429: return "rate"
        case 500...599: return "server"
        default: return "http"
        }
    }

    private func classify(_ error: Error) -> String {
        let ns = error as NSError
        if ns.domain == NSURLErrorDomain {
            switch ns.code {
            case NSURLErrorTimedOut: return "timeout"
            case NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed: return "dns"
            case NSURLErrorAppTransportSecurityRequiresSecureConnection: return "cleartext"
            case NSURLErrorServerCertificateUntrusted, NSURLErrorSecureConnectionFailed: return "tls"
            case NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost: return "offline"
            default: break
            }
        }
        return "network"
    }

    private func humanHint(_ kind: String) -> String {
        switch kind {
        case "offline": return "手机当前无网络连接，已暂存，联网后自动补发"
        case "auth": return "令牌校验失败，请检查是否复制完整"
        case "dns": return "找不到服务器，请检查地址或确认已连上家庭网络 / 组网"
        case "tls": return "HTTPS 证书不受信任，内网可改用 http:// 地址"
        case "cleartext": return "iOS 仅允许局域网使用 http，公网地址请改用 https://"
        case "timeout": return "连接超时，请确认服务器正在运行且网络可达"
        case "server": return "服务端暂时异常，稍后会自动重试"
        default: return "网络暂时不可用，稍后将自动重试"
        }
    }
}

/// 一次性认领标志：保证 BGTask 的 setTaskCompleted 在正常完成与过期取消两条路径中只调用一次。
private final class OnceFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var claimed = false

    func tryClaim() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if claimed { return false }
        claimed = true
        return true
    }
}
