# Aorta Android app

This folder packages the Aorta Cardano node as an ARM64 Android APK (`org.aorta.node`) supporting `Preview`, `Preprod`, and `Mainnet` alongside a `Maintenance` tab for database checks, storage stats, inbound P2P controls, power profiles (`5G Burst`, `Eco`, `Balanced`, `Performance`), unmetered Wi-Fi gating, low-battery auto-stop, and ChainDB resets.

Aorta compiles with pre-alpha Blood (`v0.0.26`) and unaudited pure-Blood cryptography. Do not rely on the Android app to secure high-value Mainnet funds. The Android app connects only to standard `Preview`, `Preprod`, and `Mainnet` networks and does not run experimental `QuantumDingo` devnet consensus schemes.

## Power profiles

`5G Burst` is the default mobile profile. It wakes on app open or every 30 minutes via Android `JobScheduler`, catches up to the verified tip using `Eco` peer limits (or runs an atomic Mithril 2-chunk fast-forward when the database lags past 14 days on Preview, 10 days on Preprod, or 5 days on Mainnet), writes an offline static dashboard snapshot, closes all TCP sockets, and exits `libaorta.so` cleanly so zero sockets or timers keep the 5G radio awake between bursts.

`Eco` keeps a continuous node running with 3 outbound peers, disables unsolicited relay mempool pulling, ticks relay slots every 5 seconds, acquires a CPU wake lock only while syncing, keeps Wi-Fi radio locks off, pauses dashboard polling when the screen is off, and gates `/proc/self` telemetry sampling to active dashboard sessions.

`Balanced` connects to 6 outbound peers with a 30-second tx pull interval and drops to `Eco` automatically when Android Battery Saver is active. `Performance` keeps desktop defaults (32 outbound peers, 20-second keepalives, CPU and Wi-Fi high-performance locks, 2-second status polls).

## Build the APK

Run the isolated build script. It compiles clean git `HEAD` for `android-arm64` using Blood 0.0.26 and Android NDK `28.2.13676358`, bundles verified config and genesis files from `.local-preview/cfg`, `.local-preprod/cfg`, and `.local-mainnet/cfg`, aligns native libraries to 16 KiB pages, and signs `android/AortaNode.apk`.

```bash
bash android/build-apk.sh
```

The script does not touch `.blood/store-main` or running host nodes.

## Install on a phone

Connect an ARM64 Android 9 or newer device over USB or wireless `adb` and install the APK.

```bash
adb install -r android/AortaNode.apk
```

On first launch for a network, Aorta downloads a verified Mithril snapshot and UTxO-HD tables into private internal storage (`filesDir/net/<network>/db`).

## Launch the local preview

Start the local phone-frame preview server to test network switching between `Preview`, `Preprod`, and `Mainnet` against the running host nodes on ports `9120`, `9121`, and `9122`.

```bash
python3 android/preview_here.py --port 19180
```

Open `http://127.0.0.1:19180` in a browser. The preview server attaches read-only to running host nodes and never stops or modifies `.local-preview`, `.local-preprod`, or `.local-mainnet`.
