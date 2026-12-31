import Foundation
import Security

struct PairingCredentials: Equatable {
    let serverUrl: String
    let token: String
}

enum PairingParser {
    static func normalizeUrl(_ raw: String) -> String {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        if trimmed.isEmpty { return "" }
        let lower = trimmed.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
            return trimmed
        }
        return "http://\(trimmed)"
    }

    static func parse(_ raw: String) -> PairingCredentials? {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty { return nil }

        if text.lowercased().hasPrefix("phonepulse://") {
            return parseDeepLink(text)
        }

        if text.hasPrefix("{"), text.hasSuffix("}"),
           let data = text.data(using: .utf8),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            let url = ((obj["url"] as? String) ?? (obj["server"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let token = ((obj["token"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !url.isEmpty, !token.isEmpty {
                return PairingCredentials(serverUrl: normalizeUrl(url), token: token)
            }
        }

        guard let urlRange = text.range(of: #"https?://[^\s"'<>]+"#, options: [.regularExpression, .caseInsensitive]) else {
            return nil
        }
        var url = String(text[urlRange])
        while let last = url.last, "/,;:)".contains(last) { url.removeLast() }

        var rest = text
        rest.removeSubrange(urlRange)

        var token: String?
        if let regex = try? NSRegularExpression(pattern: #"(?:token|令牌)\s*[:=：]\s*([A-Za-z0-9._-]{8,})"#, options: .caseInsensitive),
           let match = regex.firstMatch(in: rest, range: NSRange(rest.startIndex..., in: rest)),
           let range = Range(match.range(at: 1), in: rest) {
            token = String(rest[range])
        } else if let tokenRange = rest.range(of: #"[A-Za-z0-9._-]{16,}"#, options: .regularExpression) {
            token = String(rest[tokenRange])
        }

        guard let cleanToken = token?.trimmingCharacters(in: .whitespacesAndNewlines), !cleanToken.isEmpty else {
            return nil
        }
        return PairingCredentials(serverUrl: normalizeUrl(url), token: cleanToken)
    }

    static func parseDeepLink(_ uriString: String) -> PairingCredentials? {
        guard let components = URLComponents(string: uriString.trimmingCharacters(in: .whitespacesAndNewlines)),
              let items = components.queryItems else {
            return nil
        }
        // 重复参数名时首个生效、后续忽略，避免因重复 key 崩溃。
        var map: [String: String] = [:]
        for item in items {
            guard let v = item.value, map[item.name] == nil else { continue }
            map[item.name] = v
        }
        let url = (map["url"] ?? map["server"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let token = (map["token"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !url.isEmpty, !token.isEmpty else { return nil }
        return PairingCredentials(serverUrl: normalizeUrl(url), token: token)
    }

    static func buildShareLink(serverUrl: String, token: String) -> String {
        var components = URLComponents()
        components.scheme = "phonepulse"
        components.host = "pair"
        components.queryItems = [
            URLQueryItem(name: "url", value: normalizeUrl(serverUrl)),
            URLQueryItem(name: "token", value: token.trimmingCharacters(in: .whitespacesAndNewlines))
        ]
        return components.string ?? ""
    }
}

final class PrefsStore {
    static let shared = PrefsStore()

    private let defaults = UserDefaults.standard
    private let keychainService = "miyakko.phonepulse"
    private let keychainAccount = "ingest_token"

    var serverUrl: String {
        get { defaults.string(forKey: "serverUrl") ?? "" }
        set { defaults.set(PairingParser.normalizeUrl(newValue), forKey: "serverUrl") }
    }

    var token: String {
        get {
            if let k = readKeychain(), !k.isEmpty { return k }
            return defaults.string(forKey: "tokenFallback") ?? ""
        }
        set {
            let clean = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
            if clean.isEmpty {
                deleteKeychain()
                defaults.removeObject(forKey: "tokenFallback")
            } else {
                let saved = writeKeychain(clean)
                if !saved {
                    defaults.set(clean, forKey: "tokenFallback")
                } else {
                    defaults.removeObject(forKey: "tokenFallback")
                }
            }
        }
    }

    var intervalMinutes: Int {
        get {
            let v = defaults.integer(forKey: "intervalMinutes")
            return v >= 15 ? v : 60
        }
        set { defaults.set(max(15, min(360, newValue)), forKey: "intervalMinutes") }
    }

    var quietStart: Int {
        get { defaults.object(forKey: "quietStart") as? Int ?? 23 }
        set { defaults.set(max(0, min(23, newValue)), forKey: "quietStart") }
    }

    var quietEnd: Int {
        get { defaults.object(forKey: "quietEnd") as? Int ?? 7 }
        set { defaults.set(max(0, min(23, newValue)), forKey: "quietEnd") }
    }

    var lastReportAt: TimeInterval {
        get { defaults.double(forKey: "lastReportAt") }
        set { defaults.set(newValue, forKey: "lastReportAt") }
    }

    var lastAttemptAt: TimeInterval {
        get { defaults.double(forKey: "lastAttemptAt") }
        set { defaults.set(newValue, forKey: "lastAttemptAt") }
    }

    var consecutiveFailures: Int {
        get { defaults.integer(forKey: "consecutiveFailures") }
        set { defaults.set(max(0, min(10, newValue)), forKey: "consecutiveFailures") }
    }

    var lastError: String {
        get { defaults.string(forKey: "lastError") ?? "" }
        set { defaults.set(newValue, forKey: "lastError") }
    }

    var lastUpdateCheckAt: TimeInterval {
        get { defaults.double(forKey: "lastUpdateCheckAt") }
        set { defaults.set(newValue, forKey: "lastUpdateCheckAt") }
    }

    var isPaired: Bool {
        !serverUrl.isEmpty && !token.isEmpty
    }

    func isQuiet(hour: Int) -> Bool {
        if quietStart == quietEnd { return false }
        if quietStart < quietEnd {
            return hour >= quietStart && hour < quietEnd
        }
        return hour >= quietStart || hour < quietEnd
    }

    func nextSyncDate(from now: Date = Date()) -> Date {
        let interval = TimeInterval(max(15, intervalMinutes) * 60)
        var target: Date
        if consecutiveFailures > 0 {
            let shift = min(6, max(0, consecutiveFailures - 1))
            let backoff = min(interval, TimeInterval(120 * (1 << shift)))
            let anchor = max(now.timeIntervalSince1970, lastAttemptAt)
            target = Date(timeIntervalSince1970: anchor + backoff)
        } else if lastReportAt <= 0 {
            target = now.addingTimeInterval(interval)
        } else {
            let candidate = Date(timeIntervalSince1970: lastReportAt + interval)
            target = candidate > now.addingTimeInterval(5) ? candidate : now.addingTimeInterval(interval)
        }

        let cal = Calendar.current
        let hour = cal.component(.hour, from: target)
        if isQuiet(hour: hour) {
            var comps = cal.dateComponents([.year, .month, .day], from: target)
            comps.hour = quietEnd
            comps.minute = 0
            comps.second = 5
            if let sameDay = cal.date(from: comps), sameDay > target {
                target = sameDay
            } else if let sameDay = cal.date(from: comps),
                      let nextDay = cal.date(byAdding: .day, value: 1, to: sameDay) {
                target = nextDay
            }
        }
        return target
    }

    func recordSuccess(at now: Date = Date()) {
        lastReportAt = now.timeIntervalSince1970
        lastAttemptAt = now.timeIntervalSince1970
        consecutiveFailures = 0
        lastError = ""
    }

    func recordFailure(message: String, at now: Date = Date()) {
        lastAttemptAt = now.timeIntervalSince1970
        consecutiveFailures = min(10, consecutiveFailures + 1)
        lastError = message
    }

    func clearPairing() {
        serverUrl = ""
        token = ""
        lastReportAt = 0
        lastAttemptAt = 0
        consecutiveFailures = 0
        lastError = ""
    }

    // MARK: - Keychain

    private func readKeychain() -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func writeKeychain(_ value: String) -> Bool {
        guard let data = value.data(using: .utf8) else { return false }
        deleteKeychain()
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    private func deleteKeychain() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount
        ]
        SecItemDelete(query as CFDictionary)
    }
}

final class OutboxStore {
    static let shared = OutboxStore()
    private let maxEntries = 20
    private let maxBytes = 32 * 1024
    private let lock = NSLock()
    private var cachedCount: Int?

    private var fileURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("outbox.json")
    }

    func read() -> [String] {
        lock.lock()
        defer { lock.unlock() }
        guard let data = try? Data(contentsOf: fileURL),
              let arr = try? JSONDecoder().decode([String].self, from: data) else {
            cachedCount = 0
            return []
        }
        cachedCount = arr.count
        return arr
    }

    func write(_ entries: [String]) {
        lock.lock()
        defer { lock.unlock() }
        let bounded = Array(entries.suffix(maxEntries))
        if bounded.isEmpty {
            try? FileManager.default.removeItem(at: fileURL)
            cachedCount = 0
            return
        }
        if let data = try? JSONEncoder().encode(bounded) {
            try? data.write(to: fileURL, options: .atomic)
            // .atomic 写入会替换文件，必须在写之后再排除 iCloud/iTunes 备份；失败不打断主流程。
            var url = fileURL
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? url.setResourceValues(values)
            cachedCount = bounded.count
        }
    }

    func add(_ payload: String) {
        guard payload.utf8.count <= maxBytes else { return }
        var entries = read()
        entries.append(payload)
        write(entries)
    }

    func clear() {
        write([])
    }

    var count: Int {
        lock.lock()
        if let c = cachedCount {
            lock.unlock()
            return c
        }
        lock.unlock()
        return read().count
    }
}
