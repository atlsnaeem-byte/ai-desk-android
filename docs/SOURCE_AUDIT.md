# V48 source inventory

The supplied baseline is repository commit 4fe52e2. Git labels the latest feature series Build 47. The requested V48 binary was absent locally, so binary equivalence remains unverified.

- MainActivity owns Compose navigation and biometric access. AppVM owns UI state and delegates to the core package. UI files cover signals, strategies, settings, prediction, position journals, manual trading and bots.
- TraderService and alarm/boot/action receivers schedule scans and trading automation. Notifier sends local alerts. Network code uses HTTP polling and one-second data caching. No WebSocket implementation was found.
- Binance handles public spot and futures data and signed futures operations. Prediction and BnPublic cover Binance prediction data and order submission. Polymarket implements Gamma lookup, CLOB depth, fee math, official resolution and an authenticated order adapter.
- Btc5mBook and Btc5mStructBook own the prediction journals. The structured book records calls and wagers, handles quote acquisition, risk checks, sizing, official results, provisional chart labels and fill reconciliation. Engine handles futures paper and exchange workflows.
- Store uses SharedPreferences and private JSON files for configuration, positions and history. No Room or SQLite schema is present. Exchange and wallet secrets use Android Keystore-backed AES-GCM.
- The tests contain JVM inference, feature parity, sizing, settlement and API response fixtures. No Android instrumentation suite or reproducible training pipeline was found.
- GitHub Actions uses Java 17, Gradle 8.11.1 and JVM tests before APK packaging. See SECURITY.md for changes to signing and live execution.
