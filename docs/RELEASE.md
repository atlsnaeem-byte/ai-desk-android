# V55 development build

The test archive contains AI-Desk-Quant-Pro-V55-test.apk. Extract it and install with Android's APK installer or adb install. It runs beside the production app under its own application ID and starts with independent settings. This package cannot exercise the V48 in-place upgrade path.

The signed release requires a reviewed signing workflow dispatch with the four protected CI inputs documented in SECURITY.md. Compare certificates and versionCode before testing an upgrade on a disposable device with backed-up data.

This build adds cost-aware prediction paper entries, official settlement for new wager results, per-market paper cash and exposure readouts, a timestamped replay CLI and an independent test package. The prediction dashboard preserves the existing layout and removes live arming controls. The exchange submission lock covers the execution boundary.

The research CLI was tested with synthetic fixtures. Joined historical quotes, feature timestamps and venue payouts are required to produce independent results. Device testing, portfolio-wide risk, the full dashboard redesign and model promotion remain outstanding. See PROGRESS.md and RESEARCH.md for current verification and forward validation.
