# Blackout!

**Offline-first crisis communication for Android** — built by [MAALSI Corp](https://github.com/Maalsi-Corp) for the *national blackout* scenario: when cellular networks and the internet go down, phones keep talking to each other directly over **BLE** and **Wi-Fi Direct**, storing and forwarding messages in an epidemic mesh until delivery.

> ⚠️ **Demo / educational project.** This is not a certified emergency tool. Do not rely on it for real-life safety-critical communication.

## The scenario

A nationwide power outage takes down mobile networks and the internet. Phones can no longer reach a server — but two phones in the same room can still reach *each other*. Blackout! turns every handset into a node of an ad-hoc mesh that propagates alerts, messages and locations peer-to-peer, with no infrastructure required.

## Features

- 📢 **Alerts** — broadcast alerts received, stored and re-relayed hop by hop (store-and-forward epidemic gossip, hop ≤ 3, single-forward per source).
- 💬 **Direct messages** — end-to-end AEAD-encrypted DMs between paired peers (hop ≤ 2).
- 📍 **Tracer** — share your last known location through the mesh so people can find each other when the grid is out.
- 🔁 **Waiting & auto-retry (P4d)** — a transmission that fails because every link is down is *parked* (non-terminal `WAITING`), persisted across process death, and retried automatically with exponential backoff (5 s → 60 s cap, 12 attempts) — plus an **immediate retry the moment the Wi-Fi Direct link comes back**. The UI blinks a ⏳ waiting state so it reads as *waiting*, not blocked.
- 📴 **Offline-first storage** — conversations, alerts and locations survive reboots and long outages.
- 🔐 **Device identity** — Ed25519 keypairs per device; signed presence handshakes.

## How the mesh works

```
        Wi-Fi Direct (primary)                 BLE 5 (fallback / discovery)
   ┌──────────────────────────┐            ┌──────────────────────────────┐
   │ TCP group, GO election,  │            │ extended advertising,        │
   │ invites, ~10–50 m range  │            │ ServiceData, short payloads  │
   └────────────┬─────────────┘            └──────────────┬───────────────┘
                └───────────────┬────────────────────────┘
                        GossipEngine (KMP)
              epidemic store-and-forward, dedup,
              relay windows, queue with retries
```

- Every send tries **Wi-Fi Direct first, BLE second**; if both fail, the job parks in `WAITING` and auto-retries (see above).
- A receiving peer **re-relays** what it cannot deliver yet — messages travel through intermediaries even when no end-to-end link exists (bounded hops, one forward per source, bounded relay windows).
- Wi-Fi Direct group ownership is elected deterministically; a `P2pManager` bind retry and a success-sentinel/epoch guard prevent zombie group-owner states observed on real hardware.

## Tech stack

| | |
|---|---|
| Language | Kotlin (Kotlin Multiplatform for the mesh core) |
| UI | Jetpack Compose (Material 3), 100 % English |
| Modules | `:app` — Android app (service, UI) · `:shared` — KMP mesh engine, stores, crypto |
| Min / target SDK | 26 (Android 8.0) / 36 |
| Radios | Bluetooth LE 5, Wi-Fi Aware-less Wi-Fi Direct (`WifiP2pManager`) |
| Tests | ~190 unit tests (mesh engine, queue lifecycle, retry policy, Wi-Fi codec/election, crypto) |

## Building

Requirements: **JDK 21**, Android SDK (compileSdk 36), Android device with BLE + Wi-Fi Direct.

```bash
# Unit tests
./gradlew :shared:testDebugUnitTest

# Debug APK
./gradlew :app:assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

Install on a device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app needs Nearby devices / Bluetooth / Location permissions at runtime (granted on first launch); Wi-Fi Direct group formation works without a confirm dialog on the tested devices.

## Project layout

```
blackout/
├── app/                        # Android application
│   └── src/main/kotlin/com/maalsi/blackout/app/
│       ├── mesh/               # foreground mesh service, UI state bridge
│       └── ui/                 # Compose screens (alerts, threads, tracer, settings…)
├── shared/                     # Kotlin Multiplatform module
│   └── src/commonMain/kotlin/com/maalsi/blackout/
│       ├── p2p/                # GossipEngine, transports, queue, retry policy, wifi codec
│       └── data/               # offline stores (messages, positions, settings)
└── docs/                       # design & hardware-test notes
```

## Hardware validation

Validated on real devices (Pixel 9 Pro, Sony Xperia) : Wi-Fi Direct group formation, client auto-join without dialog, BLE 5 extended advertising, epidemic delivery, and the P4d waiting/retry flow.

## License

Released under the [MIT License](LICENSE) — © 2026 MAALSI Corp.