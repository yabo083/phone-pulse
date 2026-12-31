import AppIntents
import Foundation

/// 原生 iOS 快捷指令动作：允许用户零代码挂载到「充电 / 起床 / 睡眠 / 特定时间」自动化中，
/// 后台静默执行，零常驻耗电。
struct SyncPhoneStatusIntent: AppIntent {
    static var title: LocalizedStringResource = "同步手机状态"
    static var description = IntentDescription("将当前电量、昨夜睡眠、今日步数与心率摘要静默同步给 ChatLuna。")
    static var openAppWhenRun: Bool = false

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await SyncEngine.shared.run(manual: true)
        if outcome.ok {
            return .result(dialog: "已同步手机状态给机器人")
        }
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

struct PhonePulseShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: SyncPhoneStatusIntent(),
            phrases: [
                "用 \(.applicationName) 同步手机状态",
                "更新 \(.applicationName) 状态"
            ],
            shortTitle: "同步手机状态",
            systemImageName: "waveform.path.ecg"
        )
    }
}
