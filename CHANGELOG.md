# Changelog

All notable changes to this project will be documented in this file.

## [0.3.1] - 2027-01-01

### Added
- **In-App Update (Android & iOS)**: Zero-background-drain update checker via GitHub Releases (at most once per 24h in foreground + manual "Check for Updates" in Settings). Android supports HTTPS GitHub-host-validated APK download with progress bar, SHA-256 digest & ZIP `AndroidManifest.xml` verification, `FileProvider` install handoff, and unknown-source permission guidance; iOS provides 1-tap IPA browser download, 1-tap IPA link copy for TrollStore/SideStore/AltStore, and Release page link.
- **Core Logic Extraction & Unit Tests**: Extracted pure plugin logic into `lib/core.mjs` with 21 real behavioral unit tests and generic privacy scanning.

### Fixed
- **Android**: Opened generic LAN cleartext config (removing hardcoded hostnames), fixed Release signing path resolution & `apksigner` CI verification, fixed `WorkManager` fallback skip during failure streaks via persisted `nextAlarmAt`, added `BackHandler`, Health Connect R8 keep rules, and step counter concurrency/reboot safety.
- **iOS**: Fixed iOS 16 toolbar placement compatibility, immediate `HKObserverQuery` completion callback, `BGAppRefreshTask` expiration/cancellation & `isSyncing` re-entrancy guard, overlapping sleep interval deduplication, ATS `-1022` guidance, and `@MainActor` foreground refresh.
- **Plugin & WebUI**: Exposed latest heart rate in `phone_status`, fixed midnight `h23` formatting, reversed `screen` query limit so latest transitions are never truncated, fixed WebUI `available !== true` missing tone color, and made npm OIDC publish workflow idempotent.

## [0.3.0] - 2027-01-01

### Added
- **ChatLuna v2 Plugin (`chatluna-plugin-phone-status`)**: Packaged `index.mjs` and WebUI dashboard widget `web/client.js` for npm publishing with OIDC provenance.
- **Native iOS Client (`ios/`)**: Pure SwiftUI client (`418 KB` unsigned IPA) with HealthKit background delivery (`HKObserverQuery`), `BGAppRefreshTask`, sleep stages (`deep`/`rem`/`core`), heart rate, low-power mode, and native iOS Shortcuts `AppIntents`.
- **Foolproof Cross-Device Pairing**: `phonepulse://pair?url=...&token=...` deep links, 1-tap clipboard auto-detection (URL/JSON/plain text), and 1-tap share link export between Android and iOS.
- **Automated Dual-Platform CI/CD**: GitHub Actions workflows for plugin verification, Android Release APK, iOS Release IPA, GitHub Releases, and npm OIDC Trusted Publishing.

### Changed
- **Android Battery & Performance Overhaul**:
  - Fixed offline alarm retry loop with exponential backoff (`2m → 4m → 8m → ...` capped at interval) and zero wakeups during quiet hours.
  - Unified `UsageStatsManager` into a single-pass collector with in-memory app label caching.
  - Replaced blocking `CountDownLatch` step sensor read with non-blocking `suspendCancellableCoroutine` (450ms cap).
  - Added `WorkManager` freshness guard (`CONNECTED` constraint + 75% interval skip) and offline fast-fail outbox queuing.
  - Enabled R8 minification and resource shrinking (`12 MB` debug → `1.32 MB` release APK).
- **UI Redesign (Android & iOS)**: Adaptive light/dark themes, Hero status card, 2×2 metric grid, fixed overnight activity timeline, live permission refresh on resume, and collapsible advanced diagnostics.
