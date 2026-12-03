# Signet Universal 0.2.29 candidate audit

Audit date: 2026-12-03. Target branch: `feature/stability-0.2.27`, existing PR #14.

## Verified baseline

The remote and local branch start at `5ad617474228778ede33d823b3422ccdf9656993`.
No later work was overwritten. PR #14 is open, draft, with base
`feature/rust-core-0.2.26`. GitHub Actions run 47052144070 (#227) completed
Build and Runtime successfully. Those are historical baseline checks, not
validation of changes described below.

Official Xray-core and libXray latest stable release pages both resolve to
v26.11.9 at audit time. The existing pinned libXray artifact is retained:
SHA-256 `1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48`.
Go remains the default. Rust remains experimental; no automatic fallback to
an untested Rust engine is introduced.

## Findings and scope

This section records findings at the baseline, before implementation. Completed
changes and their actual checks are recorded in RELEASE_0_2_29.md and
TEST_REPORT.md; the VPN process migration remains incomplete.

- CI artifact names were hardcoded to 0.2.24 despite Gradle building 0.2.26.
  Packaging now derives name, code, package and ABI from actual output metadata,
  includes the universal APK, and generates checksums. No release is published.
- Universal candidate version is 0.2.29, code 290000, above previous Go and Rust
  test codes (`28 + workflow run`). Future updates must increase this code.
  Experimental Rust codes use the reserved 280000 range. Package IDs and signing
  configuration are unchanged; CI/local signing identities still need comparison.
- Ping's persistent cache already hashed server configuration, but automatic
  in-memory reuse did not check configuration, URL/options or network identity.
  Both paths must use the same fingerprint. Per-row cache rewrites also scale
  poorly for large subscriptions.
- VPN currently shares the main process. Repository owns Room/DataStore writes;
  VPN, widget and activity directly share process-local StateFlows. Moving only
  the manifest process attribute would break control/recovery and create multiple
  writers. A process migration requires a complete IPC/session-storage change
  plus death/rebind runtime tests; until then no process-isolation claim is made.
- VPN's watchdog currently stops the core outside its command mutex. Network
  recovery only compares Network handles, missing in-place IP/DNS renewals.
- Geo generations are immutable but never pruned; checksum validation alone
  does not validate protobuf structure. Cleanup must retain active generations
  across processes and a rollback generation.
- APK updater already enforces trusted redirect hosts, byte count and SHA-256,
  uses private PackageInstaller sessions, requires user action, abandons cancelled
  sessions, and relies on Android for package/signature/version enforcement.
  Preflight archive checks and rejection tests remain to be added.

## Release gate

This document records an audit, not a stable-release certification. Local and
current-head CI results belong in TEST_REPORT.md. Real-device Android 8–16,
radio handover, Doze and energy evidence must be explicitly distinguished from
emulator tests. No production infrastructure or Remnawave template is changed.
