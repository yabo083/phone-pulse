import SwiftUI

struct PulsePalette {
    let isDark: Bool
    let bg: Color
    let card: Color
    let cardMuted: Color
    let border: Color
    let ink: Color
    let secondary: Color
    let tertiary: Color
    let accent: Color
    let accentSoft: Color
    let onAccent: Color
    let amber: Color
    let amberSoft: Color
    let danger: Color
    let dangerSoft: Color

    static let light = PulsePalette(
        isDark: false,
        bg: Color(hex: 0xF4F6F8),
        card: Color(hex: 0xFFFFFF),
        cardMuted: Color(hex: 0xEEF1F4),
        border: Color(hex: 0xE3E7EC),
        ink: Color(hex: 0x111418),
        secondary: Color(hex: 0x5A6470),
        tertiary: Color(hex: 0x8B95A1),
        accent: Color(hex: 0x10B981),
        accentSoft: Color(hex: 0x10B981).opacity(0.11),
        onAccent: .white,
        amber: Color(hex: 0xD97706),
        amberSoft: Color(hex: 0xD97706).opacity(0.11),
        danger: Color(hex: 0xDC2626),
        dangerSoft: Color(hex: 0xDC2626).opacity(0.11)
    )

    static let dark = PulsePalette(
        isDark: true,
        bg: Color(hex: 0x0A0C0E),
        card: Color(hex: 0x14181C),
        cardMuted: Color(hex: 0x1D2228),
        border: Color(hex: 0x252B33),
        ink: Color(hex: 0xF3F6F9),
        secondary: Color(hex: 0x94A0AD),
        tertiary: Color(hex: 0x64707D),
        accent: Color(hex: 0x34D399),
        accentSoft: Color(hex: 0x34D399).opacity(0.15),
        onAccent: Color(hex: 0x042218),
        amber: Color(hex: 0xF59E0B),
        amberSoft: Color(hex: 0xF59E0B).opacity(0.15),
        danger: Color(hex: 0xF87171),
        dangerSoft: Color(hex: 0xF87171).opacity(0.15)
    )

    static func forScheme(_ scheme: ColorScheme) -> PulsePalette {
        scheme == .dark ? .dark : .light
    }
}

extension Color {
    init(hex: UInt32) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(red: r, green: g, blue: b)
    }
}

struct PulseCard<Content: View>: View {
    @Environment(\.colorScheme) private var scheme
    var accentBorder: Color? = nil
    @ViewBuilder let content: Content

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        VStack(alignment: .leading, spacing: 0) {
            content
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(p.card)
        .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .stroke(accentBorder ?? p.border, lineWidth: 1)
        )
    }
}

struct PulseDot: View {
    let color: Color
    var breathing: Bool = false
    @State private var animate = false

    var body: some View {
        ZStack {
            if breathing {
                Circle()
                    .fill(color.opacity(animate ? 0 : 0.42))
                    .frame(width: 9, height: 9)
                    .scaleEffect(animate ? 2.1 : 1.0)
                    .onAppear {
                        withAnimation(.easeOut(duration: 1.8).repeatForever(autoreverses: false)) {
                            animate = true
                        }
                    }
            }
            Circle()
                .fill(color)
                .frame(width: 9, height: 9)
        }
        .frame(width: 18, height: 18)
    }
}

struct BrandMark: View {
    @Environment(\.colorScheme) private var scheme
    var size: CGFloat = 54

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                .fill(p.accentSoft)
                .overlay(
                    RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                        .stroke(p.accent.opacity(0.25), lineWidth: 1)
                )
            Image(systemName: "waveform.path.ecg")
                .font(.system(size: size * 0.46, weight: .semibold))
                .foregroundStyle(p.accent)
        }
        .frame(width: size, height: size)
    }
}

struct QuietTimelineBar: View {
    @Environment(\.colorScheme) private var scheme
    let startHour: Int
    let endHour: Int

    var body: some View {
        let p = PulsePalette.forScheme(scheme)
        VStack(spacing: 6) {
            GeometryReader { geo in
                let w = geo.size.width
                let h = geo.size.height
                let y = h / 2
                let sx = w * CGFloat(startHour) / 24.0
                let ex = w * CGFloat(endHour) / 24.0

                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(p.cardMuted)
                        .frame(height: 7)

                    if startHour != endHour {
                        if startHour < endHour {
                            Capsule()
                                .fill(p.accent)
                                .frame(width: max(6, ex - sx), height: 7)
                                .offset(x: sx)
                        } else {
                            Capsule()
                                .fill(p.accent)
                                .frame(width: max(6, w - sx), height: 7)
                                .offset(x: sx)
                            Capsule()
                                .fill(p.accent)
                                .frame(width: max(6, ex), height: 7)
                        }
                    }

                    if startHour != endHour {
                        Circle()
                            .fill(p.card)
                            .frame(width: 11, height: 11)
                            .overlay(Circle().fill(p.accent).frame(width: 7, height: 7))
                            .position(x: min(max(6, sx), w - 6), y: y)
                        Circle()
                            .fill(p.card)
                            .frame(width: 11, height: 11)
                            .overlay(Circle().fill(p.accent).frame(width: 7, height: 7))
                            .position(x: min(max(6, ex), w - 6), y: y)
                    }
                }
            }
            .frame(height: 18)

            HStack {
                Text("00:00")
                Spacer()
                Text("06:00")
                Spacer()
                Text("12:00")
                Spacer()
                Text("18:00")
                Spacer()
                Text("24:00")
            }
            .font(.system(size: 11).monospacedDigit())
            .foregroundStyle(p.tertiary)
        }
    }
}

enum Formatters {
    static func duration(_ minutes: Int) -> String {
        let h = minutes / 60
        let m = minutes % 60
        if h <= 0 { return "\(m)分" }
        if m == 0 { return "\(h)小时" }
        return String(format: "%dh %02dm", h, m)
    }

    static func clock(_ date: Date) -> String {
        let f = DateFormatter()
        f.dateFormat = "HH:mm"
        return f.string(from: date)
    }

    static func ago(_ timestamp: TimeInterval, now: Date = Date()) -> String {
        let mins = max(0, Int((now.timeIntervalSince1970 - timestamp) / 60))
        if mins < 1 { return "刚刚" }
        if mins < 60 { return "\(mins) 分钟前" }
        if mins < 60 * 24 { return "\(mins / 60) 小时前" }
        return "\(mins / (60 * 24)) 天前"
    }

    static func networkLabel(_ raw: String) -> String {
        switch raw {
        case "wifi": return "Wi-Fi"
        case "cell": return "蜂窝网络"
        case "ethernet": return "有线网络"
        case "offline": return "离线"
        default: return "在线"
        }
    }
}
