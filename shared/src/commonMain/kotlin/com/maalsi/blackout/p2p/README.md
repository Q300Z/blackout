# p2p/ — phone-to-phone mesh (P2, not P1)

This package is intentionally empty in **P1**. It is reserved for the P2P layer:
**Kable BLE gossip** with epidemic store-and-forward relaying, so official alerts
keep traveling phone-to-phone when the internet and cellular network are down.

## Contract (validated in the RFC — do not redesign in P2 without a new RFC)

- Transport: **BLE mesh via Kable** (`com.juul.kable` — dependencies are already
  declared in `shared`: `kable-core` in `commonMain`, `kable-default-permissions`
  in `androidMain`). Wi-Fi Direct may be evaluated later.
- Alerts are **signed Ed25519 by MAALSI**; receivers only trust messages whose
  signature verifies. Unsigned messages are displayed as untrusted, never as alerts.
- Message envelope fields: `id`, `ts`, `ttl`, `sig`, `payload`.
- **Payload: 85 bytes** (core signed alert body per the P2P contract), inside an
  envelope kept ≤ 180 bytes for airtime (see CONTENT.md alert templates ALERT-1..3).
- TTL per template: 6 h (outage confirmed / normalization) or 12 h (shelter open).
- Deduplication by `id`; relaying is epidemic store-and-forward, hops ≤ 3.

## P1 boundary

No BLE code, no scanning, no persistence of peers in P1. Progression (kit, quiz)
is persisted locally with androidx DataStore in the `app` module instead.