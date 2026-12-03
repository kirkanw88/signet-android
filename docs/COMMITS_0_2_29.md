# Коммиты кандидата 0.2.29

Исходная точка: `5ad617474228778ede33d823b3422ccdf9656993`.
Ветка: `feature/stability-0.2.27`, [PR #14](https://github.com/kirkanw88/signet-android/pull/14).
Список коммитов кода до `5e9078b`; следующий коммит сохраняет отчёты и результаты проверок.

| Коммит | Изменение |
|---|---|
| `f7bd9d3` | build: derive 0.2.29 candidate artifacts from APK metadata |
| `a2f3b9c` | fix: invalidate Ping cache across configuration and network changes |
| `2dc39ea` | security: preflight APK identity and remove private staging before install |
| `0dc5d3c` | fix: serialize VPN watchdog and recover from IP or DNS renewal |
| `00bedfd` | fix: validate Geo generations natively and protect active VPN assets |
| `1fc865c` | feat: add opt-in capability-protected Android automation |
| `8582477` | fix: resume widget control after activity recreation |
| `050d03a` | fix: apply routing presets consistently without changing stored Auto policies |
| `86c8006` | security: validate Geo categories required by imported profiles |
| `713d8a0` | test: expand native transport and security gates for candidate APKs |
| `d2fcd3b` | test: verify real APK upgrade preserves HWID and encrypted user data |
| `5add5b0` | fix: preserve service errors and test Hysteria2 and proxy recovery |
| `4ed2b47` | fix: retain TUN while waiting for restored network and document release gates |
| `0f8b73b` | ci: reuse strictly verified cache after build-script changes |
| `15562e0` | ci: copy only actual generated assets into upgrade baseline |
| `35e4a32` | fix: distinguish update ABI tokens and preserve universal x86 support |
| `70daa05` | perf: adapt Ping workers to memory pressure and batch network snapshots |
| `7c46ac1` | test: require void return for upgrade instrumentation method |
| `ab83006` | test: exercise Auto fallback through VK reserve on failed primary auth |
| `2decc18` | fix: ignore superseded VPN commands and reject stale mode requests |
| `db83095` | test: exercise authorized automation commands and revoked capabilities |
| `273fc18` | fix: normalize absent or obsolete saved server selection |
| `1ffcccf` | fix: fail safely when Android denies foreground VPN permission |
| `b5635a2` | ui: remove legacy cyan button gradients from Universal theme |
| `735bdf4` | test: verify globe gestures survive light dark and system theme changes |
| `5e9078b` | ui: use themed primary-action text contrast and settle theme captures |
