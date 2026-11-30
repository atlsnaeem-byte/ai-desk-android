# V55 progress

- Baseline mapped at 4fe52e2 and development isolated on upgrade/quant-platform. Draft pull request #1 is open.
- Implemented release signing inputs, isolated test application ID and disabled real-money submissions. No signing identity rotated.
- Added expected net value checks, quote timing, a paper capital ceiling per prediction-market book, and shared in-process entry locking on the same book. Binance auto-entry needs a venue-aligned model and a real quote. Existing manual paper simulations can use legacy quote fallbacks.
- Added an initial CSV-input historical replay CLI. No genuine joined historical dataset is checked in, so no historical returns were generated.
- Added source, model, signing and research notes. Existing Compose screens remain in use.
- Verification pending for Android build and JVM tests in GitHub Actions. No local Java, Android SDK or Gradle command was found on PATH.
- Pending work includes comprehensive feature availability, two-sided scanner, pooled risk and durable order idempotency, model validation and promotion, research splits and baselines, full dashboard upgrade, device and upgrade tests, and consolidated production packaging.
- Production readiness: live execution is locked. The development branch requires independent forward paper validation, compatibility testing and an authorized signing decision.
- Android CI passed compilation, unit/parity tests and test APK packaging at ed83580 (Actions run 46272060193). Subsequent builds cover settlement, model asset and dashboard changes.
- Python replay tests cover fill depth, overlapping capital, feature timing and duplicate entries. All four passed locally with Python 3.14.
- Installation instructions and development release notes are in docs/RELEASE.md.
- Predict exposes Live mode and its Arm Live control. The arm action remains gated in this build and existing armed settings can be cleared. Binance paper auto-entry reports the missing quote configuration or settlement mismatch before querying the venue. Quote freshness is measured from receipt, and the full request time still counts against the entry window.
