import Foundation

struct AppReleaseInfo: Equatable, Identifiable {
    var id: String { tagName }
    let version: String
    let tagName: String
    let notes: String
    let ipaUrl: URL?
    let sizeBytes: Int64
    let htmlUrl: URL
}

enum UpdateCheckResult: Equatable {
    case available(AppReleaseInfo)
    case upToDate(String)
    case failure(String)
}

enum UpdateChecker {
    static let latestReleaseAPI = URL(string: "https://api.github.com/repos/yabo083/phone-pulse/releases/latest")!
    static let releasesFallbackURL = URL(string: "https://github.com/yabo083/phone-pulse/releases")!
    static let autoCheckInterval: TimeInterval = 24 * 60 * 60
    private static let maxJSONBytes: Int64 = 256 * 1024

    private static let allowedHosts: Set<String> = [
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com"
    ]

    static var currentVersion: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "0.0.0"
    }

    static func isAllowedHttpsURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https",
              let host = url.host?.lowercased() else { return false }
        return allowedHosts.contains(host)
    }

    /// 比较 SemVer 版本号（忽略前缀 v；正式版 > 同版本号预发布版；预发布段按字典序比较）。
    static func isNewerVersion(remote: String, current: String) -> Bool {
        guard let r = parseSemVer(remote), let c = parseSemVer(current) else { return false }
        for i in 0..<3 {
            if r.nums[i] != c.nums[i] { return r.nums[i] > c.nums[i] }
        }
        if r.pre == c.pre { return false }
        if r.pre.isEmpty && !c.pre.isEmpty { return true }
        if !r.pre.isEmpty && c.pre.isEmpty { return false }
        return r.pre > c.pre
    }

    private struct SemVer {
        let nums: [Int]
        let pre: String
    }

    private static func parseSemVer(_ raw: String) -> SemVer? {
        var cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleaned.hasPrefix("v") || cleaned.hasPrefix("V") { cleaned.removeFirst() }
        guard !cleaned.isEmpty else { return nil }
        let parts = cleaned.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        let coreStr = String(parts[0])
        let pre = parts.count > 1 ? String(parts[1]) : ""
        let segs = coreStr.split(separator: ".")
        guard !segs.isEmpty && segs.count <= 3 else { return nil }
        var nums = [0, 0, 0]
        for (i, seg) in segs.enumerated() {
            guard let n = Int(seg), n >= 0 else { return nil }
            nums[i] = n
        }
        return SemVer(nums: nums, pre: pre)
    }

    static func parseReleaseData(_ data: Data, installedVersion: String) -> UpdateCheckResult {
        guard Int64(data.count) <= maxJSONBytes else {
            return .failure("更新响应体积超限")
        }
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return .failure("无法解析更新信息")
        }
        if (obj["draft"] as? Bool) == true {
            return .upToDate(installedVersion)
        }
        let tag = (obj["tag_name"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        var version = tag
        if version.hasPrefix("v") || version.hasPrefix("V") { version.removeFirst() }
        guard !version.isEmpty else { return .failure("版本信息格式异常") }
        guard isNewerVersion(remote: version, current: installedVersion) else {
            return .upToDate(version)
        }

        let htmlStr = (obj["html_url"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let candidateHtml = URL(string: htmlStr)
        let htmlUrl = (candidateHtml.map(isAllowedHttpsURL) == true ? candidateHtml : nil) ?? releasesFallbackURL
        let rawNotes = (obj["body"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let notes = rawNotes.isEmpty ? "常规优化与问题修复" : String(rawNotes.prefix(2000))

        var ipaUrl: URL? = nil
        var sizeBytes: Int64 = 0
        if let assets = obj["assets"] as? [[String: Any]] {
            for asset in assets {
                let name = (asset["name"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let urlStr = (asset["browser_download_url"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                guard name.lowercased().hasSuffix(".ipa"),
                      let url = URL(string: urlStr),
                      isAllowedHttpsURL(url),
                      url.pathExtension.lowercased() == "ipa" else { continue }
                ipaUrl = url
                if let sz = asset["size"] as? NSNumber {
                    sizeBytes = max(0, sz.int64Value)
                }
                break
            }
        }

        return .available(
            AppReleaseInfo(
                version: version,
                tagName: tag,
                notes: notes,
                ipaUrl: ipaUrl,
                sizeBytes: sizeBytes,
                htmlUrl: htmlUrl
            )
        )
    }

    static func checkLatest(installedVersion: String = UpdateChecker.currentVersion) async -> UpdateCheckResult {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 8
        cfg.timeoutIntervalForResource = 12
        let session = URLSession(configuration: cfg)
        defer { session.finishTasksAndInvalidate() }

        var req = URLRequest(url: latestReleaseAPI)
        req.httpMethod = "GET"
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("PhonePulse-iOS/\(installedVersion)", forHTTPHeaderField: "User-Agent")

        do {
            let (data, resp) = try await session.data(for: req)
            guard let http = resp as? HTTPURLResponse else {
                return .failure("未收到服务器响应")
            }
            if let finalUrl = http.url, !isAllowedHttpsURL(finalUrl) {
                return .failure("检测到非受信任更新来源")
            }
            if http.expectedContentLength > maxJSONBytes {
                return .failure("更新响应体积超限")
            }
            if http.statusCode == 404 {
                return .upToDate(installedVersion)
            }
            if http.statusCode == 403 || http.statusCode == 429 {
                return .failure("检查频率受限，请稍后再试")
            }
            guard (200...299).contains(http.statusCode) else {
                return .failure("检查更新失败（HTTP \(http.statusCode)）")
            }
            return parseReleaseData(data, installedVersion: installedVersion)
        } catch {
            let ns = error as NSError
            if ns.domain == NSURLErrorDomain && ns.code == NSURLErrorTimedOut {
                return .failure("连接 GitHub 超时，请检查网络")
            }
            return .failure("无法访问 GitHub，请检查网络连接")
        }
    }

    static func formatBytes(_ bytes: Int64) -> String {
        guard bytes > 0 else { return "" }
        let mb = Double(bytes) / (1024.0 * 1024.0)
        if mb >= 1.0 { return String(format: "%.1f MB", mb) }
        return "\(max(1, bytes / 1024)) KB"
    }
}
