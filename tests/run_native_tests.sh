#!/bin/sh
# Native tests for the byedpi changes (QUIC blocking + composed commands).
# Run from the repository root on Linux: sh tests/run_native_tests.sh
set -eu
cd "$(dirname "$0")/.."

echo "== build ciadpi"
make -C app/src/main/cpp/byedpi -s clean >/dev/null 2>&1 || true
make -C app/src/main/cpp/byedpi -s

echo "== quic unit tests (ASan/UBSan)"
B=app/src/main/cpp/byedpi
FLAGS="-std=c99 -D_DEFAULT_SOURCE -D_XOPEN_SOURCE=500 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -pthread -I$B"
cc $FLAGS -Dmain=ciadpi_main -c $B/main.c -o /tmp/byedpi_main_t.o
cc $FLAGS -DVECTORS='"tests/quic"' tests/quic/test_quic.c /tmp/byedpi_main_t.o \
   $B/packets.c $B/conev.c $B/proxy.c $B/desync.c $B/mpool.c $B/extend.c -o /tmp/test_quic
ASAN_OPTIONS=detect_leaks=0 /tmp/test_quic

echo "== composed command group selection"
python3 tests/e2e/groups_e2e.py \
  '-T5 "-H:youtube.com ytimg.com" -s1 -o1 -a1 -At,r,s,c "-H:youtube.com ytimg.com" -d1 -a1 -An -H:discord.com -n google.com -Qr -f-200 -a1 -An -o1 -a1 -At,r,s,c -s1 -a1' \
  "{'youtube.com': 0, 'i.ytimg.com': 0, 'www.youtube.com': 0, 'discord.com': 2, 'cdn.discord.com': 2, 'example.org': 3, 'notyoutube.com': 3, 'discord.com.evil.org': 3}"
echo "== all native tests passed"
