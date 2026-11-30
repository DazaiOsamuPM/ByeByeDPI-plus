#!/bin/sh
# Native tests for the byedpi changes (QUIC blocking + composed commands).
# Run from the repository root on Linux: sh tests/run_native_tests.sh
set -eu
cd "$(dirname "$0")/.."

# Build engine first so generated headers/objects exist.
make -C app/src/main/cpp/byedpi -s

echo "== quic unit tests (ASan/UBSan)"
B=app/src/main/cpp/byedpi
FLAGS="-std=c99 -D_DEFAULT_SOURCE -D_XOPEN_SOURCE=500 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -pthread -I$B"
cc $FLAGS -Dmain=ciadpi_main -c $B/main.c -o /tmp/byedpi_main_t.o
cc $FLAGS -DVECTORS='"tests/quic"' tests/quic/test_quic.c /tmp/byedpi_main_t.o \
   $B/packets.c $B/conev.c $B/proxy.c $B/desync.c $B/mpool.c $B/extend.c -o /tmp/test_quic
/tmp/test_quic

echo "== end-to-end composed command selection (E2E)"
cc $FLAGS -DVECTORS='"tests/quic"' tests/quic/test_e2e.c /tmp/byedpi_main_t.o \
   $B/packets.c $B/conev.c $B/proxy.c $B/desync.c $B/mpool.c $B/extend.c -o /tmp/test_e2e
/tmp/test_e2e
