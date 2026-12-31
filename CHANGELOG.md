# Changelog

All notable changes to this project will be documented in this file.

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
  - Enabled R8 minification, resource shrinking, and Baseline Profiles (`12 MB` debug → `1.32 MB` release APK).
- **UI Redesign (Android & iOS)**: Adaptive light/dark themes, Hero status card, 2×2 metric grid, fixed overnight activity timeline, live permission refresh on resume, and collapsible advanced diagnostics.
