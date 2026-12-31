import Foundation
import HealthKit
import Network
import UIKit

struct SleepStageItem: Equatable {
    let stage: String
    let minutes: Int
}

struct SleepSummary: Equatable {
    let start: Date
    let end: Date
    let minutes: Int
    let stages: [SleepStageItem]
}

struct PhoneSnapshot: Equatable {
    let batteryLevel: Int?
    let charging: Bool?
    let lowPowerMode: Bool
    let network: String
    let steps: Int?
    let distanceM: Int?
    let activeMinutes: Int?
    let heartBpm: Int?
    let heartAt: Date?
    let sleep: SleepSummary?
    let collectedAt: Date
}

final class NetworkProbe {
    static let shared = NetworkProbe()
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "miyakko.phonepulse.netprobe", qos: .utility)
    private let lock = NSLock()
    private var currentType: String = "wifi"
    private var currentOnline: Bool = true

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let online = path.status == .satisfied
            let type: String
            if !online {
                type = "offline"
            } else if path.usesInterfaceType(.wifi) {
                type = "wifi"
            } else if path.usesInterfaceType(.cellular) {
                type = "cell"
            } else if path.usesInterfaceType(.wiredEthernet) {
                type = "ethernet"
            } else {
                type = "other"
            }
            self.lock.lock()
            self.currentOnline = online
            self.currentType = type
            self.lock.unlock()
        }
        monitor.start(queue: queue)
    }

    var isOnline: Bool {
        lock.lock()
        defer { lock.unlock() }
        return currentOnline
    }

    var networkType: String {
        lock.lock()
        defer { lock.unlock() }
        return currentType
    }
}

final class HealthCollector {
    static let shared = HealthCollector()
    let store = HKHealthStore()
    private var observerInstalled = false

    var isHealthAvailable: Bool {
        HKHealthStore.isHealthDataAvailable()
    }

    var readTypes: Set<HKObjectType> {
        var set = Set<HKObjectType>()
        if let sleep = HKObjectType.categoryType(forIdentifier: .sleepAnalysis) { set.insert(sleep) }
        if let steps = HKObjectType.quantityType(forIdentifier: .stepCount) { set.insert(steps) }
        if let dist = HKObjectType.quantityType(forIdentifier: .distanceWalkingRunning) { set.insert(dist) }
        if let exercise = HKObjectType.quantityType(forIdentifier: .appleExerciseTime) { set.insert(exercise) }
        if let hr = HKObjectType.quantityType(forIdentifier: .heartRate) { set.insert(hr) }
        return set
    }

    func requestAuthorization() async -> Bool {
        guard isHealthAvailable else { return false }
        do {
            try await store.requestAuthorization(toShare: [], read: readTypes)
            enableBackgroundObservers()
            return true
        } catch {
            return false
        }
    }

    func authorizationRequested() async -> Bool {
        guard isHealthAvailable else { return false }
        return await withCheckedContinuation { continuation in
            store.getRequestStatusForAuthorization(toShare: [], read: readTypes) { status, _ in
                continuation.resume(returning: status == .unnecessary)
            }
        }
    }

    /// 零耗电后台被动唤醒：当 Apple Watch 或 iPhone 写入新的睡眠/步数样本时，系统主动唤醒上报。
    func enableBackgroundObservers() {
        guard isHealthAvailable, !observerInstalled else { return }
        observerInstalled = true

        let observed: [HKSampleType] = [
            HKObjectType.categoryType(forIdentifier: .sleepAnalysis),
            HKObjectType.quantityType(forIdentifier: .stepCount)
        ].compactMap { $0 }

        for sampleType in observed {
            let query = HKObserverQuery(sampleType: sampleType, predicate: nil) { _, completion, error in
                guard error == nil else {
                    completion()
                    return
                }
                Task {
                    await SyncEngine.shared.syncIfDue(trigger: "healthkit")
                    completion()
                }
            }
            store.execute(query)
            store.enableBackgroundDelivery(for: sampleType, frequency: .hourly) { _, _ in }
        }
    }

    func collectSnapshot() async -> PhoneSnapshot {
        let deviceInfo = await MainActor.run { () -> (Int?, Bool?) in
            UIDevice.current.isBatteryMonitoringEnabled = true
            let rawLevel = UIDevice.current.batteryLevel
            let level = rawLevel >= 0 ? Int((rawLevel * 100).rounded()) : nil
            let state = UIDevice.current.batteryState
            let charging: Bool? = (state == .unknown) ? nil : (state == .charging || state == .full)
            return (level, charging)
        }

        let lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
        let net = NetworkProbe.shared.networkType

        async let stepsVal = queryTodaySum(identifier: .stepCount, unit: .count())
        async let distVal = queryTodaySum(identifier: .distanceWalkingRunning, unit: .meter())
        async let activeVal = queryTodaySum(identifier: .appleExerciseTime, unit: .minute())
        async let hrVal = queryLatestHeartRate()
        async let sleepVal = queryLastNightSleep()

        let (steps, dist, active, hr, sleep) = await (stepsVal, distVal, activeVal, hrVal, sleepVal)

        return PhoneSnapshot(
            batteryLevel: deviceInfo.0,
            charging: deviceInfo.1,
            lowPowerMode: lowPower,
            network: net,
            steps: steps.flatMap { $0 > 0 ? Int($0.rounded()) : nil },
            distanceM: dist.flatMap { $0 > 0 ? Int($0.rounded()) : nil },
            activeMinutes: active.flatMap { $0 > 0 ? Int($0.rounded()) : nil },
            heartBpm: hr?.0,
            heartAt: hr?.1,
            sleep: sleep,
            collectedAt: Date()
        )
    }

    static func deviceId() -> String {
        var sys = utsname()
        uname(&sys)
        let machine = withUnsafePointer(to: &sys.machine) {
            $0.withMemoryRebound(to: CChar.self, capacity: 1) { String(cString: $0) }
        }
        let cleaned = machine.lowercased()
            .replacingOccurrences(of: #"[^a-z0-9._:-]"#, with: "-", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        return cleaned.isEmpty ? "iphone" : String(cleaned.prefix(40))
    }

    // MARK: - HealthKit Queries

    private func queryTodaySum(identifier: HKQuantityTypeIdentifier, unit: HKUnit) async -> Double? {
        guard isHealthAvailable,
              let type = HKObjectType.quantityType(forIdentifier: identifier) else { return nil }
        let start = Calendar.current.startOfDay(for: Date())
        let predicate = HKQuery.predicateForSamples(withStart: start, end: Date(), options: .strictStartDate)
        return await withCheckedContinuation { continuation in
            let query = HKStatisticsQuery(quantityType: type, quantitySamplePredicate: predicate, options: .cumulativeSum) { _, stats, _ in
                continuation.resume(returning: stats?.sumQuantity()?.doubleValue(for: unit))
            }
            store.execute(query)
        }
    }

    private func queryLatestHeartRate() async -> (Int, Date)? {
        guard isHealthAvailable,
              let type = HKObjectType.quantityType(forIdentifier: .heartRate) else { return nil }
        let since = Date().addingTimeInterval(-3 * 3600)
        let predicate = HKQuery.predicateForSamples(withStart: since, end: Date(), options: .strictEndDate)
        let sort = NSSortDescriptor(key: HKSampleSortIdentifierEndDate, ascending: false)
        return await withCheckedContinuation { continuation in
            let query = HKSampleQuery(sampleType: type, predicate: predicate, limit: 1, sortDescriptors: [sort]) { _, samples, _ in
                guard let sample = samples?.first as? HKQuantitySample else {
                    continuation.resume(returning: nil)
                    return
                }
                let bpm = Int(sample.quantity.doubleValue(for: HKUnit(from: "count/min")).rounded())
                guard (20...250).contains(bpm) else {
                    continuation.resume(returning: nil)
                    return
                }
                continuation.resume(returning: (bpm, sample.endDate))
            }
            store.execute(query)
        }
    }

    private func queryLastNightSleep() async -> SleepSummary? {
        guard isHealthAvailable,
              let type = HKObjectType.categoryType(forIdentifier: .sleepAnalysis) else { return nil }
        let end = Date()
        let start = end.addingTimeInterval(-36 * 3600)
        let predicate = HKQuery.predicateForSamples(withStart: start, end: end, options: [])
        let sort = NSSortDescriptor(key: HKSampleSortIdentifierStartDate, ascending: true)

        let samples: [HKCategorySample] = await withCheckedContinuation { continuation in
            let query = HKSampleQuery(sampleType: type, predicate: predicate, limit: 300, sortDescriptors: [sort]) { _, result, _ in
                continuation.resume(returning: (result as? [HKCategorySample]) ?? [])
            }
            store.execute(query)
        }

        let cutoff = end.addingTimeInterval(-20 * 3600)
        let asleepValues: Set<Int> = [
            HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue,
            HKCategoryValueSleepAnalysis.asleepCore.rawValue,
            HKCategoryValueSleepAnalysis.asleepDeep.rawValue,
            HKCategoryValueSleepAnalysis.asleepREM.rawValue
        ]

        let valid = samples.filter { asleepValues.contains($0.value) && $0.endDate > cutoff && $0.endDate > $0.startDate }
        guard !valid.isEmpty else { return nil }

        // 将相邻间隔不超过 90 分钟的睡眠段聚成完整睡眠会话，取最长一段作为昨夜睡眠
        var clusters: [[HKCategorySample]] = []
        for s in valid {
            if var last = clusters.last, let prevEnd = last.map(\.endDate).max(),
               s.startDate.timeIntervalSince(prevEnd) <= 90 * 60 {
                last.append(s)
                clusters[clusters.count - 1] = last
            } else {
                clusters.append([s])
            }
        }

        func clusterDuration(_ list: [HKCategorySample]) -> TimeInterval {
            list.reduce(0) { $0 + $1.endDate.timeIntervalSince($1.startDate) }
        }

        guard let best = clusters.max(by: { clusterDuration($0) < clusterDuration($1) }),
              let minStart = best.map(\.startDate).min(),
              let maxEnd = best.map(\.endDate).max() else {
            return nil
        }

        var stageSeconds: [String: TimeInterval] = [:]
        for item in best {
            let dur = item.endDate.timeIntervalSince(item.startDate)
            switch item.value {
            case HKCategoryValueSleepAnalysis.asleepDeep.rawValue:
                stageSeconds["deep", default: 0] += dur
            case HKCategoryValueSleepAnalysis.asleepREM.rawValue:
                stageSeconds["rem", default: 0] += dur
            case HKCategoryValueSleepAnalysis.asleepCore.rawValue:
                stageSeconds["core", default: 0] += dur
            default:
                break
            }
        }

        let stages = ["deep", "rem", "core"].compactMap { key -> SleepStageItem? in
            guard let sec = stageSeconds[key], sec >= 60 else { return nil }
            return SleepStageItem(stage: key, minutes: Int((sec / 60).rounded()))
        }

        let totalMin = max(1, min(1440, Int((clusterDuration(best) / 60).rounded())))
        return SleepSummary(start: minStart, end: maxEnd, minutes: totalMin, stages: stages)
    }
}
