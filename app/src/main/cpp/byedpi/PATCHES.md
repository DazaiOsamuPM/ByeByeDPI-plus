# byedpi in ByeByeDPI+

This directory is a vendored copy of [hufrea/byedpi](https://github.com/hufrea/byedpi)
(MIT license, see `LICENSE`) at commit `ba53229` (0.17.3) with the following changes:

* `quic.c`, `quic.h` — new: QUIC blocking (`-k`, `--quic-block <file|:str|*>`).
  * `*` drops all UDP datagrams to port 443.
  * a host list drops QUIC Initial packets whose TLS SNI matches the list
    (suffix match like `-H`). Initial packets of QUIC v1 (RFC 9001) and v2 (RFC 9369)
    are decrypted, CRYPTO frames are reassembled across packets.
  * addresses of matching flows and addresses learned from plain DNS answers (UDP port 53)
    for listed hosts are blocked for UDP 443 for a while, so clients fall back to TCP/TLS
    where byedpi strategies apply. DNS learning does not see DoH/DoT.
* `proxy.c` — calls the QUIC filter for SOCKS5 UDP relay traffic.
* `main.c` — new option and help text.
* `Makefile` — builds `quic.c`.

Tests: `tests/run_native_tests.sh` in the repository root.
