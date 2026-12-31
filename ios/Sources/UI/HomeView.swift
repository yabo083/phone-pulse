import SwiftUI
import UIKit

struct HomeView: View {
    @Environment(\.colorScheme) private var scheme
    let snapshot: PhoneSnapshot?
    let healthAuthorized: Bool
    let availableUpdate: AppReleaseInfo?
    let syncing: Bool
    let toast: String
    let now: Date
    let onOpenUpdate: () -> Void
    let onSyncNow: () -> Void
    let onRequestHealth: () -> Void
    let onOpenSettings: () -> Void

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        let prefs = PrefsStore.shared
        let queue = OutboxStore.shared.count
        let hour = Calendar.current.component(.hour, from: now)
        let isQuiet = prefs.isQuiet(hour: hour)
        let hasError = !prefs.lastError.isEmpty
        let lastAt = prefs.lastReportAt
        let stale = lastAt > 0 && (now.timeIntervalSince1970 - lastAt) > 180 * 60

        let status: (String, Color, Bool) = {
            if syncing { return ("正在同步…", p.accent, true) }
            if hasError && queue > 0 { return ("待补发 \(queue) 条", p.amber, false) }
            if hasError { return ("连接暂不可用", p.danger, false) }
            if isQuiet { return ("夜间静默中", p.accent, false) }
            if lastAt == 0 { return ("准备就绪", p.accent, true) }
            if stale { return ("同步偏久", p.amber, false) }
            return ("后台守护中", p.accent, true)
        }()

        let nextClock = Formatters.clock(prefs.nextSyncDate(from: now))
        let subtitle: String = {
            if !toast.isEmpty { return toast }
            if hasError { return prefs.lastError }
            if isQuiet { return "静默期间零唤醒省电 · \(nextClock) 恢复同步" }
            if lastAt == 0 { return "点击右侧按钮完成首次同步" }
            let lastDate = Date(timeIntervalSince1970: lastAt)
            return "上次 \(Formatters.ago(lastAt, now: now)) (\(Formatters.clock(lastDate))) · 下次 \(nextClock)"
        }()

        ScrollView {
            VStack(spacing: 14) {
                // 顶部栏
                HStack(alignment: .center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Phone Pulse")
                            .font(.system(size: 26, weight: .bold))
                            .foregroundStyle(p.ink)
                        Text(todayHeader())
                            .font(.system(size: 12))
                            .foregroundStyle(p.secondary)
                    }
                    Spacer()
                    Button(action: onOpenSettings) {
                        ZStack(alignment: .topTrailing) {
                            Circle()
                                .fill(p.card)
                                .frame(width: 42, height: 42)
                                .overlay(Circle().stroke(p.border, lineWidth: 1))
                                .overlay(
                                    Image(systemName: "gearshape.fill")
                                        .font(.system(size: 17))
                                        .foregroundStyle(p.ink)
                                )
                            if !healthAuthorized && HealthCollector.shared.isHealthAvailable {
                                Circle()
                                    .fill(p.amber)
                                    .frame(width: 9, height: 9)
                                    .offset(x: -4, y: 4)
                            }
                        }
                    }
                }
                .padding(.top, 8)

                // Hero 守护状态卡
                PulseCard(accentBorder: hasError ? p.danger.opacity(0.45) : nil) {
                    HStack(spacing: 10) {
                        PulseDot(color: status.1, breathing: status.2)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(status.0)
                                .font(.system(size: 18, weight: .semibold))
                                .foregroundStyle(p.ink)
                            Text(subtitle)
                                .font(.system(size: 12).monospacedDigit())
                                .foregroundStyle(hasError ? p.danger : p.secondary)
                                .lineLimit(2)
                        }
                        Spacer(minLength: 8)
                        Button {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            onSyncNow()
                        } label: {
                            HStack(spacing: 5) {
                                Image(systemName: "arrow.clockwise")
                                    .font(.system(size: 13, weight: .semibold))
                                Text(syncing ? "同步中" : "同步")
                                    .font(.system(size: 13, weight: .semibold))
                            }
                            .foregroundStyle(syncing ? p.secondary : p.accent)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .background(syncing ? p.cardMuted : p.accentSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                        .disabled(syncing)
                    }
                }

                // 发现新版本温和提示条
                if let update = availableUpdate {
                    Button(action: onOpenUpdate) {
                        HStack(spacing: 10) {
                            Circle()
                                .fill(p.accent)
                                .frame(width: 8, height: 8)
                            Text("发现新版本 v\(update.version)")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(p.ink)
                            Spacer()
                            Text("查看更新 ›")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(p.accent)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 13)
                        .background(p.accentSoft)
                        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .stroke(p.accent.opacity(0.35), lineWidth: 1)
                        )
                    }
                }

                // 一键授权 Apple 健康提示条
                if !healthAuthorized && HealthCollector.shared.isHealthAvailable {
                    Button(action: onRequestHealth) {
                        HStack(spacing: 10) {
                            Circle()
                                .fill(p.amber)
                                .frame(width: 8, height: 8)
                            Text("开启 Apple 健康授权，自动零耗电同步睡眠、步数与心率")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(p.ink)
                                .multilineTextAlignment(.leading)
                            Spacer()
                            Text("一键开启 ›")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(p.amber)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 13)
                        .background(p.amberSoft)
                        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .stroke(p.amber.opacity(0.35), lineWidth: 1)
                        )
                    }
                }

                // 2x2 核心今日指标
                let columns = [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)]
                LazyVGrid(columns: columns, spacing: 12) {
                    MetricCard(
                        title: "昨夜睡眠",
                        value: snapshot?.sleep.map { Formatters.duration($0.minutes) } ?? "—",
                        sub: snapshot?.sleep.map { "\(Formatters.clock($0.start))–\(Formatters.clock($0.end))" } ?? "暂无睡眠记录"
                    )
                    MetricCard(
                        title: "今日步数",
                        value: snapshot?.steps.map { formattedInt($0) } ?? "—",
                        sub: snapshot?.distanceM.map { String(format: "%.1f 公里", Double($0) / 1000.0) } ?? "来自 Apple 健康"
                    )
                    MetricCard(
                        title: "最近心率",
                        value: snapshot?.heartBpm.map { "\($0) bpm" } ?? "—",
                        sub: snapshot?.activeMinutes.map { "今日活动 \($0) 分钟" } ?? "3 小时内心率"
                    )
                    MetricCard(
                        title: "当前电量",
                        value: snapshot?.batteryLevel.map { "\($0)%" } ?? "—",
                        sub: batterySubtitle(snapshot),
                        valueColor: batteryColor(snapshot, p: p)
                    )
                }

                // 睡眠阶段分布卡（Apple Watch / 睡眠专注有分段时展示）
                if let sleep = snapshot?.sleep {
                    PulseCard {
                        HStack {
                            Text("昨夜睡眠结构")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(p.ink)
                            Spacer()
                            let pct = min(100, Int(Double(sleep.minutes) / 480.0 * 100))
                            Text("目标 8h · \(pct)%")
                                .font(.system(size: 11).monospacedDigit())
                                .foregroundStyle(p.tertiary)
                        }
                        Spacer().frame(height: 12)
                        if sleep.stages.isEmpty {
                            ProgressView(value: min(1.0, Double(sleep.minutes) / 480.0))
                                .tint(p.accent)
                            Text("\(Formatters.clock(sleep.start)) 入睡 — \(Formatters.clock(sleep.end)) 醒来")
                                .font(.system(size: 12).monospacedDigit())
                                .foregroundStyle(p.secondary)
                                .padding(.top, 8)
                        } else {
                            SleepStageBar(stages: sleep.stages)
                        }
                    }
                }

                // 零耗电后台说明卡（iOS 特色引导）
                PulseCard {
                    HStack {
                        Text("低功耗同步策略")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(p.ink)
                        Spacer()
                        Text("零轮询")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(p.accent)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(p.accentSoft)
                            .clipShape(Capsule())
                    }
                    Spacer().frame(height: 8)
                    Text("iOS 端由 Apple 健康变更推送 + 系统智能后台刷新驱动，待机零耗电。如需在充电或起床时 100% 准点上报，可在「设置」里 10 秒挂接原生快捷指令自动化。")
                        .font(.system(size: 12))
                        .foregroundStyle(p.secondary)
                        .lineSpacing(3)
                }

                Spacer().frame(height: 20)
            }
            .padding(.horizontal, 18)
        }
        .background(p.bg.ignoresSafeArea())
    }

    private func todayHeader() -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_CN")
        f.dateFormat = "M月d日 EEEE"
        return f.string(from: now)
    }

    private func formattedInt(_ value: Int) -> String {
        let f = NumberFormatter()
        f.numberStyle = .decimal
        return f.string(from: NSNumber(value: value)) ?? "\(value)"
    }

    private func batterySubtitle(_ s: PhoneSnapshot?) -> String {
        guard let s else { return "读取中" }
        var parts: [String] = []
        if s.charging == true { parts.append("充电中") }
        if s.lowPowerMode { parts.append("低电量模式") }
        parts.append(Formatters.networkLabel(s.network))
        return parts.joined(separator: " · ")
    }

    private func batteryColor(_ s: PhoneSnapshot?, p: PulsePalette) -> Color {
        if s?.charging == true { return p.accent }
        if let lvl = s?.batteryLevel, lvl <= 20 { return p.danger }
        return p.ink
    }
}

private struct MetricCard: View {
    @Environment(\.colorScheme) private var scheme
    let title: String
    let value: String
    let sub: String
    var valueColor: Color? = nil

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        PulseCard {
            Text(title)
                .font(.system(size: 12))
                .foregroundStyle(p.secondary)
            Spacer().frame(height: 10)
            Text(value)
                .font(.system(size: 24, weight: .semibold).monospacedDigit())
                .foregroundStyle(valueColor ?? p.ink)
                .lineLimit(1)
                .minimumScaleFactor(0.75)
            Spacer().frame(height: 4)
            Text(sub)
                .font(.system(size: 11).monospacedDigit())
                .foregroundStyle(p.tertiary)
                .lineLimit(1)
        }
    }
}

private struct SleepStageBar: View {
    @Environment(\.colorScheme) private var scheme
    let stages: [SleepStageItem]

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        let total = max(1, stages.reduce(0) { $0 + $1.minutes })
        VStack(alignment: .leading, spacing: 10) {
            GeometryReader { geo in
                HStack(spacing: 3) {
                    ForEach(stages, id: \.stage) { item in
                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                            .fill(colorFor(item.stage, p: p))
                            .frame(width: max(8, geo.size.width * CGFloat(item.minutes) / CGFloat(total) - 3))
                    }
                }
            }
            .frame(height: 10)

            HStack(spacing: 14) {
                ForEach(stages, id: \.stage) { item in
                    HStack(spacing: 5) {
                        Circle()
                            .fill(colorFor(item.stage, p: p))
                            .frame(width: 7, height: 7)
                        Text("\(labelFor(item.stage)) \(Formatters.duration(item.minutes))")
                            .font(.system(size: 11).monospacedDigit())
                            .foregroundStyle(p.secondary)
                    }
                }
            }
        }
    }

    private func labelFor(_ stage: String) -> String {
        switch stage {
        case "deep": return "深睡"
        case "rem": return "快速眼动"
        case "core": return "核心"
        default: return stage
        }
    }

    private func colorFor(_ stage: String, p: PulsePalette) -> Color {
        switch stage {
        case "deep": return p.accent
        case "rem": return p.accent.opacity(0.6)
        default: return p.accent.opacity(0.32)
        }
    }
}
