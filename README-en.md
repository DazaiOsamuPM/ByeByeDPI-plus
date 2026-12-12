<div align="center">
  <p><img src=".github/images/app.svg" alt="ByeByeDPI+ logo" width="200" /></p>
  <h1>ByeByeDPI+</h1>
  <p>An independent fork of <a href="https://github.com/romanvht/ByeByeDPI">ByeByeDPI</a> with per-service strategies, self-healing and QUIC blocking</p>
  <p>
    <a href="README.md">Русский</a> |
    English |
    <a href="README-tr.md">Türkçe</a>
  </p>
  <p>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/releases/latest"><img src="https://img.shields.io/github/v/release/DazaiOsamuPM/ByeByeDPI-plus" alt="Latest release" /></a>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/releases"><img src="https://img.shields.io/github/downloads/DazaiOsamuPM/ByeByeDPI-plus/total" alt="Downloads" /></a>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/blob/master/LICENSE"><img src="https://img.shields.io/github/license/DazaiOsamuPM/ByeByeDPI-plus" alt="License" /></a>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus"><img src="https://img.shields.io/github/languages/code-size/DazaiOsamuPM/ByeByeDPI-plus" alt="Repository code size" /></a>
  </p>
  <p><a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/releases/latest">Download APK</a> · <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/actions">Builds</a></p>
</div>

ByeByeDPI+ runs the [ByeDPI](https://github.com/hufrea/byedpi) engine locally and redirects device traffic through it. It retains the original VPN/Proxy modes, app filtering, command lists, autostart and settings import/export, while adding service-level automation and diagnostics.

> This is an independent fork, not affiliated with the authors of ByeByeDPI or ByeDPI. It can be installed alongside the original under the package name `io.github.romanvht.byedpi.plus`, but Android allows only one VPN at a time.

## Original / Plus

| Capability | ByeByeDPI | ByeByeDPI+ |
|---|---|---|
| Local ByeDPI engine, VPN and Proxy modes | Yes | Yes |
| Command lists and app filtering | Yes | Yes |
| A separate ranked strategy for each enabled service | No | Yes |
| Periodic checks, automatic switching and post-switch verification | No | Yes |
| Separate Wi-Fi and mobile-network plans | No | Yes |
| Local diagnostics journal and sanitized export | No | Yes |
| Selective QUIC blocking and TCP-fallback statistics | No | Yes |
| Quick two-stage test and blocking diagnostics | No | Yes |
| Strategy list subscription and plan sharing | No | Yes |

## Plus features

### Per-service strategies

Run **Strategy test** with the required domain lists enabled, then choose **Per service** in the menu. ByeByeDPI+ ranks candidates independently for every service and selects a common fallback for other sites. It composes one ByeDPI command, limits each service group to its own domains and merges compatible groups.

### Self-healing and network profiles

When a service fails two consecutive checks while Android reports a working network, the app selects its next ranked candidate and restarts the engine. It immediately checks the replacement through the same local proxy and rolls it back if it performs worse or fails completely. A rollback pauses further automatic switching for that service until a reset or a new test, preventing a loop between two broken candidates.

Results are stored separately for **Wi-Fi**, **mobile** and **other** transport types. Changing the transport activates the saved profile or requests a new strategy test. No SSID or network name is collected.

### Plus status and diagnostics

Open **Plus status** from the main menu or the per-service strategy settings. For every service it shows:

* the active command, score and number of remaining candidates;
* the time and result of the last check;
* the last switch time and reason, including a verification rollback;
* whether automatic switching is paused.

Available actions are **Check now**, **Restore previous strategy** and **Reset self-healing**. The local journal stores up to 500 check, switch, rollback and network events. Its sanitized export is limited to 200 events and excludes the device model, IP addresses, SSID, selected app list, strategy commands and canary URLs. Custom service identifiers are reduced to `custom`.

### Quick test

**Strategy test → Settings → Quick test** first screens all strategies on a few sites of every enabled list, then runs the
full test only for the best ones (10 by default). Screened-out strategies are marked in the results and are not used in the
per-service plan.

### Blocking diagnostics

**Strategy test → menu → Blocking diagnostics** checks sites of the enabled lists directly, without the bypass: it compares
the ISP DNS answer with DNS-over-HTTPS and tries a TCP connection, a TLS handshake with the site name (SNI) and reading the
response. The report shows the blocking type for every site (DNS spoofing, SNI reset or drop, a freeze after ~16 KB, IP
blocking) and what to do about it.

### Strategy list link and plan sharing

The test settings accept an https link to a text file with strategies (one byedpi command per line) that can be updated with
one tap; options the app manages itself (address, port, daemon mode) are rejected. On the Plus status screen the per-service
plan can be shared and imported from the clipboard. The shared text holds strategies and domains only, without check history
or network details, and the command is composed again on import.

### Accurate domain filters

`-H` and `--quic-block` filters use punycode like SNI does, so internationalized domains work. Shared platforms
(`googleapis.com`, `github.io`, CDNs) keep the full host name, so a service strategy does not capture unrelated sites.
When a service block does not fit into the byedpi group limit, the plan says so.

### QUIC blocking and statistics

Many apps use QUIC over UDP/443, while ByeDPI strategies operate on TCP. **Settings → ByeByeDPI+ → QUIC blocking** can drop QUIC for selected domain lists or all UDP/443 traffic so apps can retry over TCP.

Domains are learned from decrypted QUIC Initial packets (v1 and v2) and plain DNS responses. Plus status shows blocked datagram totals and per-service counters. A TCP fallback is counted only after an actual TCP/443 connection to the same normalized address within 30 seconds of a block—not merely because a health check passed. Addresses and packet payloads are never persisted or included in diagnostics exports.

## Important limitations

* This is not a conventional VPN. Android's VPN mode is used for traffic redirection; traffic is not encrypted and your IP address is not hidden.
* Strategies are provider- and network-specific. No single configuration works everywhere.
* Private DNS (DoT) and DNS over HTTPS prevent learning from plain DNS; SNI-based QUIC detection still works.
* Self-healing is disabled when the active command no longer matches the saved plan.
* On Android 12+, background restart in Proxy mode may require battery optimization to be disabled. VPN mode normally does not have this restriction.
* A full strategy test temporarily interrupts the connection.

The upstream community guide is available at [ByeByeDPI-Manual](https://byebyedpi.xyz). It describes the original application; Plus-specific options are documented here.

## Building

1. Clone this repository and all submodules:

```bash
git clone --recurse-submodules https://github.com/DazaiOsamuPM/ByeByeDPI-plus.git
cd ByeByeDPI-plus
```

2. Build the APK:

```bash
./gradlew assembleRelease
```

3. APK files are written to `app/build/outputs/apk/release/`.

Run the JVM and native tests with:

```bash
./gradlew testDebugUnitTest
sh tests/run_native_tests.sh
```

> On Windows, build inside WSL: `hev-socks5-tunnel` does not build natively on Windows.

Changes to the bundled ByeDPI engine are listed in [`app/src/main/cpp/byedpi/PATCHES.md`](app/src/main/cpp/byedpi/PATCHES.md).

## ByeByeDPI+ release signing certificate

SHA-256:
`19:62:40:6A:1E:6F:C1:3C:CC:21:31:88:7B:85:D0:2A:88:C1:30:12:EB:72:19:FD:2F:E5:A6:3D:5F:64:0A:2E`

This fingerprint belongs to ByeByeDPI+ and differs from the original application's certificate.

## Dependencies

* [ByeDPI](https://github.com/hufrea/byedpi)
* [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)

## Acknowledgements

* [romanvht](https://github.com/romanvht) — for [ByeByeDPI](https://github.com/romanvht/ByeByeDPI), the base of this fork
* [hufrea](https://github.com/hufrea) — for [ByeDPI](https://github.com/hufrea/byedpi)
* [dovecoteescapee](https://github.com/dovecoteescapee) — for the original [ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid) implementation

ByeByeDPI+ is licensed under GPLv3, like ByeByeDPI. The ByeDPI engine is MIT-licensed.
