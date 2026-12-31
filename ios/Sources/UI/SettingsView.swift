import SwiftUI
import UIKit

struct SettingsView: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss

    let snapshot: PhoneSnapshot?
    let healthAuthorized: Bool
    let onRequestHealth: () -> Void
    let onScheduleChanged: () -> Void
    let onUnpaired: () -> Void

    @State private var interval: Int = PrefsStore.shared.intervalMinutes
    @State private var quietStart: Int = PrefsStore.shared.quietStart
    @State private var quietEnd: Int = PrefsStore.shared.quietEnd
    @State private var showAdvanced: Bool = false
    @State private var showJsonSheet: Bool = false
    @State private var jsonPreview: String = "{}"
    @State private var confirmUnpair: Bool = false
    @State private var feedback: String = ""

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.3.0"
    }

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if !feedback.isEmpty {
                        Text(feedback)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(p.accent)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(p.accentSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    }

                    // 1. 同步频率与夜间免打扰
                    PulseCard {
                        HStack {
                            Text("后台同步频率")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(p.ink)
                            Spacer()
                            Text("越长越省电")
                                .font(.system(size: 11))
                                .foregroundStyle(p.tertiary)
                        }
                        Spacer().frame(height: 12)
                        HStack(spacing: 8) {
                            ForEach([15, 30, 60, 120], id: \.self) { val in
                                let label = val < 60 ? "\(val)分" : "\(val / 60)小时"
                                Button {
                                    interval = val
                                    PrefsStore.shared.intervalMinutes = val
                                    onScheduleChanged()
                                } label: {
                                    Text(label)
                                        .font(.system(size: 13, weight: interval == val ? .semibold : .medium))
                                        .lineLimit(1)
                                        .minimumScaleFactor(0.8)
                                        .foregroundStyle(interval == val ? p.accent : p.ink)
                                        .frame(maxWidth: .infinity)
                                        .padding(.horizontal, 4)
                                        .padding(.vertical, 10)
                                        .background(interval == val ? p.accentSoft : p.cardMuted)
                                        .clipShape(Capsule())
                                        .overlay(
                                            Capsule().stroke(interval == val ? p.accent.opacity(0.5) : .clear, lineWidth: 1)
                                        )
                                }
                            }
                        }

                        Divider().padding(.vertical, 16)

                        HStack {
                            Text("夜间免打扰（零唤醒）")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(p.ink)
                            Spacer()
                            Text("手动同步不受限")
                                .font(.system(size: 11))
                                .foregroundStyle(p.tertiary)
                        }
                        Spacer().frame(height: 12)
                        QuietTimelineBar(startHour: quietStart, endHour: quietEnd)
                        Spacer().frame(height: 12)

                        HStack(spacing: 10) {
                            HourPickerBox(label: "开始", hour: $quietStart) {
                                PrefsStore.shared.quietStart = quietStart
                                onScheduleChanged()
                            }
                            HourPickerBox(label: "结束", hour: $quietEnd) {
                                PrefsStore.shared.quietEnd = quietEnd
                                onScheduleChanged()
                            }
                        }
                    }

                    // 2. 权限与零耗电自动化
                    PulseCard {
                        Text("健康权限与快捷指令")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(p.ink)
                        Spacer().frame(height: 12)

                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Apple 健康读取")
                                    .font(.system(size: 14, weight: .medium))
                                    .foregroundStyle(p.ink)
                                Text("读取睡眠分段、步数、距离与心率，并启用变更推送")
                                    .font(.system(size: 11))
                                    .foregroundStyle(p.secondary)
                            }
                            Spacer()
                            Button(action: onRequestHealth) {
                                Text(healthAuthorized ? "已请求" : "查看健康权限")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundStyle(healthAuthorized ? p.accent : p.amber)
                                    .padding(.horizontal, 11)
                                    .padding(.vertical, 6)
                                    .background(healthAuthorized ? p.accentSoft : p.amberSoft)
                                    .clipShape(Capsule())
                            }
                        }

                        Divider().padding(.vertical, 12)

                        VStack(alignment: .leading, spacing: 6) {
                            Text("快捷指令零耗电自动化（强烈推荐）")
                                .font(.system(size: 14, weight: .medium))
                                .foregroundStyle(p.ink)
                            Text("打开系统「快捷指令 → 自动化 → 新建个人自动化」，选「充电器连接 / 起床闹钟 / 睡眠」，添加动作「Phone Pulse → 同步手机状态」，勾选「立即运行」，即可 100% 准点上报且 0 额外耗电。")
                                .font(.system(size: 11))
                                .foregroundStyle(p.secondary)
                                .lineSpacing(3)
                        }
                    }

                    // 3. 跨设备快速配对
                    PulseCard {
                        Text("跨设备快速配对")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(p.ink)
                        Spacer().frame(height: 6)
                        Text("复制当前配对链接发给安卓手机或另一台 iPhone，点「一键粘贴配对码」即可直连。")
                            .font(.system(size: 12))
                            .foregroundStyle(p.secondary)
                        Spacer().frame(height: 12)
                        Button {
                            let link = PairingParser.buildShareLink(
                                serverUrl: PrefsStore.shared.serverUrl,
                                token: PrefsStore.shared.token
                            )
                            UIPasteboard.general.string = link
                            feedback = "已复制配对链接，可直接粘贴到另一台设备"
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        } label: {
                            Text("复制配对链接（含令牌）")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(p.accent)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 11)
                                .background(p.accentSoft)
                                .clipShape(Capsule())
                        }
                    }

                    // 4. 折叠高级诊断
                    Button {
                        withAnimation(.easeInOut(duration: 0.2)) { showAdvanced.toggle() }
                    } label: {
                        HStack {
                            Text("高级与诊断")
                                .font(.system(size: 12))
                                .foregroundStyle(p.secondary)
                            Spacer()
                            Text(showAdvanced ? "收起" : "展开")
                                .font(.system(size: 12))
                                .foregroundStyle(p.tertiary)
                        }
                        .padding(.horizontal, 6)
                        .padding(.vertical, 8)
                    }

                    if showAdvanced {
                        PulseCard {
                            Text("服务器：\(PrefsStore.shared.serverUrl)")
                                .font(.system(size: 12))
                                .foregroundStyle(p.secondary)
                            Text("离线待发队列：\(OutboxStore.shared.count) 条 · v\(appVersion)")
                                .font(.system(size: 12).monospacedDigit())
                                .foregroundStyle(p.secondary)
                                .padding(.top, 4)

                            Spacer().frame(height: 12)

                            HStack(spacing: 8) {
                                Button {
                                    Task {
                                        if let snap = snapshot,
                                           let str = await SyncEngine.shared.buildPayloadJSON(from: snap, pretty: true) {
                                            jsonPreview = str
                                        } else {
                                            jsonPreview = "{}"
                                        }
                                        showJsonSheet = true
                                    }
                                } label: {
                                    Text("查看发送数据")
                                        .font(.system(size: 13, weight: .medium))
                                        .foregroundStyle(p.ink)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 10)
                                        .background(p.cardMuted)
                                        .clipShape(Capsule())
                                }

                                Button {
                                    Task {
                                        let res = await SyncEngine.shared.run(manual: true)
                                        await MainActor.run {
                                            feedback = res.ok ? "已补发 \(res.sent) 条" : res.message
                                        }
                                    }
                                } label: {
                                    Text("立即补发")
                                        .font(.system(size: 13, weight: .medium))
                                        .foregroundStyle(p.ink)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 10)
                                        .background(p.cardMuted)
                                        .clipShape(Capsule())
                                }
                            }

                            Spacer().frame(height: 10)

                            HStack(spacing: 8) {
                                Button {
                                    OutboxStore.shared.clear()
                                    feedback = "离线队列已清空"
                                } label: {
                                    Text("清空队列")
                                        .font(.system(size: 13, weight: .medium))
                                        .foregroundStyle(p.ink)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 10)
                                        .background(p.cardMuted)
                                        .clipShape(Capsule())
                                }

                                Button {
                                    confirmUnpair = true
                                } label: {
                                    Text("解除配对")
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundStyle(p.danger)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 10)
                                        .background(p.dangerSoft)
                                        .clipShape(Capsule())
                                }
                            }
                        }
                    }

                    Spacer().frame(height: 24)
                }
                .padding(.horizontal, 18)
                .padding(.top, 8)
            }
            .background(p.bg.ignoresSafeArea())
            .navigationTitle("设置与权限")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("完成") { dismiss() }
                        .foregroundStyle(p.accent)
                        .fontWeight(.semibold)
                }
            }
            .sheet(isPresented: $showJsonSheet) {
                NavigationStack {
                    ScrollView {
                        Text(jsonPreview)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(p.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(16)
                    }
                    .background(p.bg.ignoresSafeArea())
                    .navigationTitle("上报载荷预览")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            Button("关闭") { showJsonSheet = false }
                        }
                    }
                }
            }
            .alert("解除服务器配对？", isPresented: $confirmUnpair) {
                Button("取消", role: .cancel) {}
                Button("确定解除", role: .destructive) {
                    dismiss()
                    onUnpaired()
                }
            } message: {
                Text("解除后将停止后台同步并清除本地令牌，可随时重新配对。")
            }
        }
    }
}

private struct HourPickerBox: View {
    @Environment(\.colorScheme) private var scheme
    let label: String
    @Binding var hour: Int
    let onChange: () -> Void

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        HStack {
            Text(label)
                .font(.system(size: 12))
                .foregroundStyle(p.secondary)
            Spacer()
            Picker(label, selection: $hour) {
                ForEach(0..<24, id: \.self) { h in
                    Text(String(format: "%02d:00", h)).tag(h)
                }
            }
            .pickerStyle(.menu)
            .tint(p.ink)
            .onChange(of: hour) { _ in onChange() }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .background(p.cardMuted)
        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}
