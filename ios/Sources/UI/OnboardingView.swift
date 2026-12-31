import SwiftUI
import UIKit

struct OnboardingView: View {
    @Environment(\.colorScheme) private var scheme
    @Binding var incomingCreds: PairingCredentials?
    let onConnected: () -> Void

    @State private var serverUrl: String = PrefsStore.shared.serverUrl
    @State private var token: String = PrefsStore.shared.token
    @State private var showToken: Bool = false
    @State private var connecting: Bool = false
    @State private var errorText: String = ""
    @State private var pasteFeedback: String = ""
    @State private var showHelp: Bool = false

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Spacer().frame(height: 36)
                BrandMark(size: 54)
                Spacer().frame(height: 18)
                Text("Phone Pulse")
                    .font(.system(size: 28, weight: .bold))
                    .foregroundStyle(p.ink)
                Spacer().frame(height: 8)
                Text("零后台轮询、极低功耗同步睡眠、步数与电量给 ChatLuna，让早晚安问候更懂你的作息。")
                    .font(.system(size: 14))
                    .foregroundStyle(p.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                Spacer().frame(height: 24)

                PulseCard {
                    HStack {
                        Text("连接服务器")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(p.ink)
                        Spacer()
                        Button(action: pasteFromClipboard) {
                            Text("一键粘贴配对码")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(p.accent)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(p.accentSoft)
                                .clipShape(Capsule())
                        }
                    }

                    if !pasteFeedback.isEmpty {
                        Text(pasteFeedback)
                            .font(.system(size: 12))
                            .foregroundStyle(p.accent)
                            .padding(.top, 10)
                    }

                    Spacer().frame(height: 16)

                    Text("服务器地址")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(p.secondary)
                    TextField("例如 http://192.168.0.107:5028", text: $serverUrl)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(13)
                        .background(p.cardMuted)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .padding(.top, 6)
                        .onChange(of: serverUrl) { _ in errorText = "" }

                    Spacer().frame(height: 14)

                    Text("上报令牌")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(p.secondary)
                    HStack {
                        Group {
                            if showToken {
                                TextField("粘贴服务器生成的令牌", text: $token)
                            } else {
                                SecureField("粘贴服务器生成的令牌", text: $token)
                            }
                        }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .onChange(of: token) { _ in errorText = "" }

                        Button(showToken ? "隐藏" : "显示") {
                            showToken.toggle()
                        }
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(p.secondary)
                    }
                    .padding(13)
                    .background(p.cardMuted)
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .padding(.top, 6)

                    if !errorText.isEmpty {
                        Text(errorText)
                            .font(.system(size: 12))
                            .foregroundStyle(p.danger)
                            .padding(12)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(p.dangerSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            .padding(.top, 14)
                    }

                    Spacer().frame(height: 18)

                    Button(action: connect) {
                        HStack {
                            if connecting {
                                ProgressView()
                                    .tint(p.onAccent)
                            } else {
                                Text("连接并开始守护")
                                    .font(.system(size: 15, weight: .semibold))
                            }
                        }
                        .foregroundStyle(p.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 50)
                        .background(canConnect ? p.accent : p.accent.opacity(0.45))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                    .disabled(!canConnect || connecting)
                }

                Spacer().frame(height: 14)

                Button {
                    withAnimation(.easeInOut(duration: 0.2)) { showHelp.toggle() }
                } label: {
                    HStack {
                        Text("不知道令牌在哪？")
                            .font(.system(size: 12))
                            .foregroundStyle(p.secondary)
                        Spacer()
                        Text(showHelp ? "收起" : "查看说明")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(p.accent)
                    }
                    .padding(.horizontal, 6)
                    .padding(.vertical, 8)
                }

                if showHelp {
                    PulseCard {
                        Text("1. 在 ChatLuna WebUI 的「插件设置 → 手机状态」中查看或复制令牌。\n2. 也可在安卓端 Phone Pulse 里点「复制配对链接」，发到本机后点击上方「一键粘贴配对码」自动填入。\n3. 本应用只发送电量、睡眠、步数与心率摘要，不读取聊天内容或精确位置。")
                            .font(.system(size: 12))
                            .foregroundStyle(p.secondary)
                            .lineSpacing(4)
                    }
                    .padding(.top, 4)
                }

                Spacer().frame(height: 36)
            }
            .padding(.horizontal, 20)
        }
        .background(p.bg.ignoresSafeArea())
        .onChange(of: incomingCreds) { creds in
            if let creds {
                serverUrl = creds.serverUrl
                token = creds.token
                pasteFeedback = "已自动识别配对链接"
                errorText = ""
                incomingCreds = nil
            }
        }
        .onAppear {
            if let creds = incomingCreds {
                serverUrl = creds.serverUrl
                token = creds.token
                pasteFeedback = "已自动识别配对链接"
                incomingCreds = nil
            }
        }
    }

    private var canConnect: Bool {
        !serverUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func pasteFromClipboard() {
        let text = UIPasteboard.general.string ?? ""
        if let parsed = PairingParser.parse(text) {
            serverUrl = parsed.serverUrl
            token = parsed.token
            pasteFeedback = "已自动填好地址和令牌"
            errorText = ""
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
        } else if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            errorText = "剪贴板为空，请先复制配对链接或服务器信息"
        } else {
            errorText = "剪贴板里没识别到「地址 + 令牌」，请确认包含 http:// 与完整令牌"
        }
    }

    private func connect() {
        connecting = true
        errorText = ""
        Task {
            let outcome = await SyncEngine.shared.pingDirect(serverUrl: serverUrl, token: token)
            await MainActor.run {
                connecting = false
                if outcome.ok {
                    PrefsStore.shared.serverUrl = serverUrl
                    PrefsStore.shared.token = token
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                    onConnected()
                } else {
                    errorText = outcome.message
                    UINotificationFeedbackGenerator().notificationOccurred(.error)
                }
            }
        }
    }
}
