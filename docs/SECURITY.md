# Signing and live execution

The baseline tracked a PKCS#12 signing container and embedded its unlock credentials in Gradle. Treat that signing identity as exposed. This branch removes the container from the tracked tree and takes signing inputs from environment variables. Historical revisions and published copies still carry the exposure.

The existing key is required for a direct upgrade of APK installations signed with that certificate. Compare the V48 and candidate APK certificates with Android SDK apksigner, and verify the candidate versionCode exceeds the installed versionCode. For a temporary compatible release, an authorized maintainer can import the existing key into protected CI secrets and explicitly dispatch the workflow. Restrict access to the release secrets and review the branch before dispatch. The long-term options are an authorized Android signing lineage where supported or a new signing identity with a documented backup and reinstall migration. Confirm distribution channel and supported Android versions before choosing. No signing identity was rotated.

Debug builds use the standard debug signer and the pk.aidesk.app.test application ID. They install alongside the production application with a separate data directory.

Mainnet Binance mutations and both prediction venue submission methods fail before network submission. Production order cancellation and protection updates are covered by the Binance mutation block. Existing external live positions must be managed at the venue. Binance testnet and demo remain available.

Store uses Android Keystore AES-GCM for exchange and wallet credentials. Android backup is disabled. Server response messages and legacy diagnostics still require a complete redaction review before production use.
