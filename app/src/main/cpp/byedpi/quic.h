#ifndef QUIC_BLOCK_H
#define QUIC_BLOCK_H

/*
 * QUIC (HTTP/3) blocking for selected domains.
 *
 * Dropping QUIC makes browsers and apps (Chrome, YouTube, Instagram...)
 * fall back to TCP/TLS, where the desync strategies of ByeDPI work.
 *
 * Detection:
 *   1. SNI from the QUIC Initial packet (v1 and v2). The ClientHello
 *      is reassembled from CRYPTO frames, so it works even when the
 *      ClientHello spans several packets (post-quantum key shares).
 *   2. Addresses learned from plain DNS answers for blocked domains,
 *      so the very first packet to such an address is dropped.
 *   3. Addresses of connections already detected via SNI.
 *
 * Only UDP traffic to port 443 is ever affected.
 */

#include <stdbool.h>
#include <stddef.h>
#include <sys/types.h>

#include "params.h"

/* block QUIC for every destination */
void quic_block_set_all(void);

/* block QUIC for hosts from the list (space/newline separated) */
int quic_block_set_hosts(char *data, size_t size);

bool quic_block_enabled(void);

/* client -> server datagram; returns true when it must be dropped */
bool quic_block_outgoing(const union sockaddr_u *dst,
        const char *data, ssize_t n);

/* server -> client datagram (used to learn addresses from DNS) */
void quic_block_incoming(const union sockaddr_u *src,
        const char *data, ssize_t n);

#endif
