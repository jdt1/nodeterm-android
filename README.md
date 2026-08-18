# nodeterm-android

Android companion app for [nodeterm](../nodeterm) — the counterpart of *nodeterm mobile* (iOS).
Pairs with a desktop nodeterm and attaches to its tmux terminal sessions from anywhere via the
end-to-end-encrypted phone relay.

Built against the protocol as defined by the desktop repo (the iOS repo is private); the wire
contracts implemented here mirror these desktop sources:

| Layer | Desktop source of truth |
|---|---|
| Pairing QR + `/pair` HTTP exchange | `src/main/pairing-core.ts`, `src/main/pairing-service.ts` |
| Relay endpoints + token mints | `src/main/remote/standing-host.ts` (`api.nodeterm.dev`, `relay.nodeterm.dev`) |
| E2EE (NaCl box, HKDF session key, SAS) | `src/main/remote/e2ee.ts` |
| Sealed frame header + tags + handshake | `src/main/remote/relay-socket.ts` |
| App RPC (legacy opcode dialect: `pty.attach`, `projects.list`, …) | `src/main/remote/host-service.ts` |
| Binary terminal frames (16-byte header) | `src/main/remote/framing.ts` |
| Agent status mirror | `src/core/agent-status-mirror.ts` |

## What works (v1 scope)

- **Pair by QR** (or pasted pairing JSON) on the same LAN: sealed `/pair` exchange (NaCl box when
  the QR carries `hostKey`), SSH pubkey enrollment, relay device mint.
- **Relay connect** with per-connect single-use join tokens, the `e2ee_hello/ready/auth`
  handshake, session-key HKDF, sealed 9-byte-header frames with anti-reflection + seq checks,
  25 s keepalives, reconnect with fresh tokens and backoff.
- **Desktop approval flow**: shows the 6-digit SAS while the desktop shows its approval dialog;
  polls until approved (pin-once afterwards).
- **Session list** from `projects.list` (projects → terminal nodes) with RUNNING / NEEDS YOU
  badges from the agent-status mirror slice.
- **Terminal attach**: xterm.js in a WebView; snapshot replay, live output, keyboard input,
  resize. Detach on leave (`pty.kill` drops the viewer; tmux keeps running).

## Not yet implemented (deliberate v1 gaps)

- The SSH leg (browse/launch/file drops, push grants, read-acks, hook-reply approvals) — the
  Ed25519 keypair is already enrolled at pairing, so this slots in without re-pairing.
- Kanban board mirror, inbox/notifications, dictation, canvas mutations.
- Key storage hardening: secrets currently live in plain DataStore. **Move the box + SSH secret
  keys behind Android Keystore before any public release.**
- The `POST /v1/relay/join` request/response field names are inferred (that endpoint's client
  lives in the private iOS repo); parsing is tolerant (`pairingToken` | `token` | `joinToken`).

## Build

```
# JAVA_HOME must be a JDK 17 (Android Studio's jbr works)
.\gradlew.bat assembleDebug
```

APK lands in `app/build/outputs/apk/debug/`. Note the desktop refuses the relay in unpackaged
dev builds (`relayAllowed()`); test against a packaged desktop build or run the desktop with
`NODETERM_RELAY_URL`/`NODETERM_API_BASE` set.
