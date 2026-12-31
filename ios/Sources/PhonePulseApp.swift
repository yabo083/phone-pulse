import SwiftUI

@main
struct PhonePulseApp: App {
    @Environment(\.scenePhase) private var scenePhase

    @State private var paired: Bool = PrefsStore.shared.isPaired
    @State private var incomingCreds: PairingCredentials? = nil
    @State private var snapshot: PhoneSnapshot? = nil
    @State private var healthAuthorized: Bool = false
    @State private var syncing: Bool = false
    @State private var toast: String = ""
    @State private var toastTask: Task<Void, Never>? = nil
    @State private var now: Date = Date()
    @State private var showSettings: Bool = false
    @State private var availableUpdate: AppReleaseInfo? = nil
    @State private var homeUpdateRelease: AppReleaseInfo? = nil

    init() {
        _ = NetworkProbe.shared
        SyncEngine.shared.registerBackgroundTasks()
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if !paired {
                    OnboardingView(incomingCreds: $incomingCreds) {
                        paired = true
                        SyncEngine.shared.scheduleBackgroundRefresh()
                        HealthCollector.shared.enableBackgroundObservers()
                        triggerSync(firstTime: true)
                    }
                } else {
                    HomeView(
                        snapshot: snapshot,
                        healthAuthorized: healthAuthorized,
                        availableUpdate: availableUpdate,
                        syncing: syncing,
                        toast: toast,
                        now: now,
                        onOpenUpdate: { homeUpdateRelease = availableUpdate },
                        onSyncNow: { triggerSync(firstTime: false) },
                        onRequestHealth: { requestHealth() },
                        onOpenSettings: { showSettings = true }
                    )
                    .sheet(isPresented: $showSettings) {
                        SettingsView(
                            snapshot: snapshot,
                            healthAuthorized: healthAuthorized,
                            availableUpdate: $availableUpdate,
                            onRequestHealth: { requestHealth() },
                            onScheduleChanged: {
                                SyncEngine.shared.scheduleBackgroundRefresh()
                                now = Date()
                            },
                            onUnpaired: {
                                OutboxStore.shared.clear()
                                PrefsStore.shared.clearPairing()
                                SyncEngine.shared.scheduleBackgroundRefresh()
                                snapshot = nil
                                paired = false
                            }
                        )
                    }
                    .sheet(item: $homeUpdateRelease) { release in
                        UpdateReleaseSheet(release: release)
                    }
                }
            }
            .onOpenURL { url in
                if let parsed = PairingParser.parse(url.absoluteString) {
                    incomingCreds = parsed
                }
            }
            .onChange(of: scenePhase) { phase in
                switch phase {
                case .active:
                    now = Date()
                    if paired {
                        refreshState(forceCollect: false)
                    }
                case .background:
                    if paired {
                        SyncEngine.shared.scheduleBackgroundRefresh()
                    }
                default:
                    break
                }
            }
            .task {
                if paired {
                    HealthCollector.shared.enableBackgroundObservers()
                    SyncEngine.shared.scheduleBackgroundRefresh()
                    refreshState(forceCollect: true)
                }
            }
            .task(id: scenePhase) {
                // 仅在前台运行 60 秒时钟刷新；退后台时任务自动取消，零额外耗电。
                guard scenePhase == .active else { return }
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 60_000_000_000)
                    if Task.isCancelled { break }
                    now = Date()
                }
            }
        }
    }

    @MainActor
    private func refreshState(forceCollect: Bool) {
        Task {
            let auth = await HealthCollector.shared.authorizationRequested()
            healthAuthorized = auth
            if forceCollect || snapshot == nil || Date().timeIntervalSince(snapshot!.collectedAt) > 15 {
                let snap = await HealthCollector.shared.collectSnapshot()
                snapshot = snap
                now = Date()
            }
            // 前台联网时最多每 24 小时静默检查一次更新（仅成功结果写入 24h 时间戳）
            let currentTs = Date().timeIntervalSince1970
            if availableUpdate == nil,
               NetworkProbe.shared.isOnline,
               currentTs - PrefsStore.shared.lastUpdateCheckAt >= UpdateChecker.autoCheckInterval {
                switch await UpdateChecker.checkLatest() {
                case .available(let release):
                    PrefsStore.shared.lastUpdateCheckAt = Date().timeIntervalSince1970
                    availableUpdate = release
                case .upToDate:
                    PrefsStore.shared.lastUpdateCheckAt = Date().timeIntervalSince1970
                case .failure:
                    break
                }
            }
        }
    }

    @MainActor
    private func showToast(_ message: String) {
        toastTask?.cancel()
        toast = message
        toastTask = Task {
            try? await Task.sleep(nanoseconds: 3_200_000_000)
            if !Task.isCancelled { toast = "" }
        }
    }

    @MainActor
    private func requestHealth() {
        Task {
            let ok = await HealthCollector.shared.requestAuthorization()
            let auth = await HealthCollector.shared.authorizationRequested()
            let snap = await HealthCollector.shared.collectSnapshot()
            healthAuthorized = ok || auth
            snapshot = snap
            now = Date()
        }
    }

    @MainActor
    private func triggerSync(firstTime: Bool) {
        guard !syncing else { return }
        syncing = true
        Task {
            let snap = await HealthCollector.shared.collectSnapshot()
            let outcome = await SyncEngine.shared.run(manual: true, preCollected: snap)
            snapshot = snap
            now = Date()
            syncing = false
            showToast(outcome.ok ? (firstTime ? "已连上并完成首次同步" : "已同步给机器人") : outcome.message)
        }
    }
}
