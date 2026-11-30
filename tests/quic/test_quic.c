/* Unit tests for the QUIC blocking code (quic.c). Build: see tests/run_native_tests.sh */
#ifndef VECTORS
#define VECTORS "tests/quic"
#endif
#include "../../app/src/main/cpp/byedpi/quic.c"
#include <stdio.h>
#include <arpa/inet.h>

static int fails = 0;
#define CHECK(c, msg) do { if (c) printf("PASS %s\n", msg); else { printf("FAIL %s\n", msg); fails++; } } while (0)

static int unhex(const char *h, uint8_t *out) {
    int n = 0;
    while (h[0] && h[1]) { unsigned v; sscanf(h, "%2x", &v); out[n++] = (uint8_t)v; h += 2; }
    return n;
}
static void tohex(const uint8_t *p, int n, char *out) { for (int i = 0; i < n; i++) sprintf(out + i*2, "%02x", p[i]); }
static char *readf(const char *f) { static char b[8192]; FILE *fp = fopen(f, "r"); size_t r = fread(b, 1, sizeof(b)-1, fp); b[r] = 0; fclose(fp); return b; }

static void reset_state(void) {
    qb_all = 0; qb_hosts = 0;
    qb_blocked_total = 0; qb_tcp_fallback_total = 0;
    memset(qb_fallbacks, 0, sizeof(qb_fallbacks));
    for (int i = 0; i < QUIC_STATS_MAX_SERVICES; i++) {
        qb_services[i].blocked = 0;
        qb_services[i].tcp_fallback = 0;
    }
    if (qb_ips) memset(qb_ips, 0, QB_IP_SLOTS * sizeof(struct qb_ip));
    if (qb_flows) memset(qb_flows, 0, QB_FLOWS * sizeof(struct qb_flow));
}
static void set_hosts(const char *h) { reset_state(); char *d = strdup(h); quic_block_set_hosts(d, strlen(d)); }

/* builds a v1 Initial packet (zero tag) with given plaintext frames */
static int build_initial(const uint8_t *dcid, int dl, uint32_t pn, const uint8_t *frames, int flen, uint8_t *out) {
    uint8_t isec[32], csec[32], key[16], iv[12], hp[16], rk[176], mask[16];
    static const uint8_t salt[20] = {0x38,0x76,0x2c,0xf7,0xf5,0x59,0x34,0xb3,0x4d,0x17,0x9a,0xe6,0xa4,0xc8,0x0c,0xad,0xcc,0xbb,0x7f,0x0a};
    hmac_sha256(salt, 20, dcid, dl, isec);
    hkdf_expand_label(isec, "client in", csec, 32);
    hkdf_expand_label(csec, "quic key", key, 16);
    hkdf_expand_label(csec, "quic iv", iv, 12);
    hkdf_expand_label(csec, "quic hp", hp, 16);
    int p = 0;
    out[p++] = 0xc3; /* long, initial, pn len 4 */
    out[p++] = 0; out[p++] = 0; out[p++] = 0; out[p++] = 1;
    out[p++] = dl; memcpy(out + p, dcid, dl); p += dl;
    out[p++] = 0; /* scid */
    out[p++] = 0; /* token */
    int plen = 4 + flen + 16;
    out[p++] = 0x40 | (plen >> 8); out[p++] = plen & 0xff;
    int pn_off = p;
    out[p++] = pn >> 24; out[p++] = pn >> 16; out[p++] = pn >> 8; out[p++] = pn;
    for (int i = 0; i < 8; i++) iv[11 - i] ^= (uint8_t)((uint64_t)pn >> (8 * i));
    aes128_expand(key, rk);
    uint8_t ctr[16], ks[16]; uint32_t cnt = 2; memcpy(ctr, iv, 12);
    for (int i = 0; i < flen; i += 16) {
        ctr[12] = cnt >> 24; ctr[13] = cnt >> 16; ctr[14] = cnt >> 8; ctr[15] = cnt; cnt++;
        aes128_encrypt(rk, ctr, ks);
        for (int j = 0; j < 16 && i + j < flen; j++) out[p + i + j] = frames[i + j] ^ ks[j];
    }
    p += flen;
    memset(out + p, 0, 16); p += 16;
    aes128_expand(hp, rk);
    aes128_encrypt(rk, out + pn_off + 4, mask);
    out[0] ^= mask[0] & 0x0f;
    for (int i = 0; i < 4; i++) out[pn_off + i] ^= mask[1 + i];
    return p;
}

static int crypto_frame(uint8_t *o, int offs, const uint8_t *d, int len) {
    int p = 0; o[p++] = 0x06;
    o[p++] = 0x40 | (offs >> 8); o[p++] = offs & 0xff;
    o[p++] = 0x40 | (len >> 8); o[p++] = len & 0xff;
    memcpy(o + p, d, len); return p + len;
}

static union sockaddr_u mkaddr(const char *ip, int port) {
    union sockaddr_u a; memset(&a, 0, sizeof(a));
    if (strchr(ip, ':')) { a.in6.sin6_family = AF_INET6; inet_pton(AF_INET6, ip, &a.in6.sin6_addr); a.in6.sin6_port = htons(port); }
    else { a.in.sin_family = AF_INET; inet_pton(AF_INET, ip, &a.in.sin_addr); a.in.sin_port = htons(port); }
    return a;
}

int main(void) {
    uint8_t buf[4096], out[4096]; char hx[8192];
    struct sha256 c; sha256_init(&c); sha256_update(&c, (const uint8_t*)"abc", 3); sha256_final(&c, buf); tohex(buf, 32, hx);
    CHECK(!strcmp(hx, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), "sha256(abc)");
    uint8_t k[16], pt[16], rk[176]; unhex("000102030405060708090a0b0c0d0e0f", k); unhex("00112233445566778899aabbccddeeff", pt);
    aes128_expand(k, rk); aes128_encrypt(rk, pt, buf); tohex(buf, 16, hx);
    CHECK(!strcmp(hx, "69c4e0d86a7b0430d8cdb78070b4c55a"), "aes128 FIPS-197");
    uint8_t dcid[8]; unhex("8394c8f03e515708", dcid);
    static const uint8_t salt[20] = {0x38,0x76,0x2c,0xf7,0xf5,0x59,0x34,0xb3,0x4d,0x17,0x9a,0xe6,0xa4,0xc8,0x0c,0xad,0xcc,0xbb,0x7f,0x0a};
    uint8_t isec[32], csec[32], key[16], iv[12], hp[16];
    hmac_sha256(salt, 20, dcid, 8, isec); hkdf_expand_label(isec, "client in", csec, 32);
    tohex(csec, 32, hx); CHECK(!strcmp(hx, "c00cf151ca5be075ed0ebfb5c80323c42d6b7db67881289af4008f1f6c357aea"), "rfc9001 client_initial_secret");
    hkdf_expand_label(csec, "quic key", key, 16); tohex(key, 16, hx); CHECK(!strcmp(hx, "1f369613dd76d5467730efcbe3b1a22d"), "rfc9001 key");
    hkdf_expand_label(csec, "quic iv", iv, 12); tohex(iv, 12, hx); CHECK(!strcmp(hx, "fa044b2f42a3fd3b46fb255c"), "rfc9001 iv");
    hkdf_expand_label(csec, "quic hp", hp, 16); tohex(hp, 16, hx); CHECK(!strcmp(hx, "9f50449e04a0e810283a1e9933adedd2"), "rfc9001 hp");

    const uint8_t *dc; uint8_t dl;
    int n1 = unhex(readf(VECTORS "/rfc9001_client_initial.hex"), buf);
    int pl = quic_open_initial(buf, n1, out, sizeof(out), &dc, &dl); tohex(out, 16, hx);
    CHECK(pl > 0 && !strncmp(hx, "060040f1010000ed0303ebf8fa56f129", 32), "v1 initial decrypt");
    uint8_t buf2[4096]; int n2 = unhex(readf(VECTORS "/rfc9369_client_initial.hex"), buf2);
    pl = quic_open_initial(buf2, n2, out, sizeof(out), &dc, &dl); tohex(out, 16, hx);
    CHECK(pl > 0 && !strncmp(hx, "060040f1010000ed0303ebf8fa56f129", 32), "v2 initial decrypt");

    union sockaddr_u g = mkaddr("142.250.1.1", 443), g80 = mkaddr("142.250.1.1", 80);
    union sockaddr_u g6 = mkaddr("::ffff:142.250.1.1", 443);

    set_hosts("example.com");
    CHECK(quic_block_outgoing(&g, (char*)buf, n1) == 1, "v1 SNI example.com blocked");
    CHECK(quic_block_outgoing(&g, "\x40garbage-short-header-packet", 28) == 1, "learned ip blocks short header");
    CHECK(quic_block_outgoing(&g6, "\x40garbage", 8) == 1, "v4-mapped v6 ip learned too");
    CHECK(quic_block_outgoing(&g80, (char*)buf, n1) == 0, "port 80 untouched");
    set_hosts("sub.example.com other.org");
    CHECK(quic_block_outgoing(&g, (char*)buf, n1) == 0, "example.com not matched by sub.example.com");
    set_hosts("www.example.com");
    CHECK(quic_block_outgoing(&g, (char*)buf, n1) == 0, "parent domain not blocked by child rule");
    set_hosts("EXAMPLE.com");
    CHECK(quic_block_outgoing(&g, (char*)buf2, n2) == 1, "v2 SNI blocked (case-insensitive rule)");

    /* split ClientHello: take CH from v1 plaintext */
    pl = quic_open_initial(buf, n1, out, sizeof(out), &dc, &dl);
    uint8_t ch[300]; memcpy(ch, out + 4, 241);
    uint8_t fr[1400], pk[1500]; int fl, pk_len;
    uint8_t ndc[8] = {1,2,3,4,5,6,7,8};
    set_hosts("example.com");
    union sockaddr_u h = mkaddr("10.0.0.7", 443);
    fl = 0; fl += crypto_frame(fr + fl, 120, ch + 120, 121); fl += crypto_frame(fr + fl, 0, ch, 60);
    memset(fr + fl, 0, 900); fl += 900;
    pk_len = build_initial(ndc, 8, 0, fr, fl, pk);
    CHECK(quic_block_outgoing(&h, (char*)pk, pk_len) == 0, "split CH part1 forwarded (undecided)");
    fl = 0; fl += crypto_frame(fr + fl, 60, ch + 60, 60); memset(fr + fl, 0, 1000); fl += 1000;
    pk_len = build_initial(ndc, 8, 1, fr, fl, pk);
    CHECK(quic_block_outgoing(&h, (char*)pk, pk_len) == 1, "split CH part2 -> SNI found, blocked");
    CHECK(quic_block_outgoing(&h, "\x41zzzzzzzz", 9) == 1, "following packets to same ip blocked");

    set_hosts("youtube.com");
    union sockaddr_u h2 = mkaddr("10.0.0.8", 443);
    uint8_t ndc2[8] = {9,9,9,9,9,9,9,9};
    fl = 0; fl += crypto_frame(fr + fl, 0, ch, 241); memset(fr + fl, 0, 900); fl += 900;
    pk_len = build_initial(ndc2, 8, 0, fr, fl, pk);
    CHECK(quic_block_outgoing(&h2, (char*)pk, pk_len) == 0, "other SNI allowed");
    CHECK(quic_block_outgoing(&h2, "\x41zzzzzzzz", 9) == 0, "other ip allowed");

    /* DNS learning: www.youtube.com CNAME youtube-ui.l.google.com A 1.2.3.4, AAAA 2a00::1 */
    uint8_t dns[512]; int d = 0;
    uint8_t hdr[12] = {0x12,0x34,0x81,0x80,0,1,0,3,0,0,0,0}; memcpy(dns, hdr, 12); d = 12;
    const char *qn = "\x03www\x07youtube\x03" "com"; memcpy(dns + d, qn, 16); d += 16; dns[d++] = 0;
    dns[d++] = 0; dns[d++] = 1; dns[d++] = 0; dns[d++] = 1;
    /* CNAME */
    dns[d++] = 0xc0; dns[d++] = 12; dns[d++] = 0; dns[d++] = 5; dns[d++] = 0; dns[d++] = 1;
    dns[d++] = 0; dns[d++] = 0; dns[d++] = 0; dns[d++] = 60;
    const char *cn = "\x0ayoutube-ui\x01l\x06google\x03" "com"; int cnl = (int)strlen(cn) + 1;
    dns[d++] = 0; dns[d++] = cnl; memcpy(dns + d, cn, cnl); int cn_off = d; d += cnl;
    /* A */
    dns[d++] = 0xc0; dns[d++] = cn_off; dns[d++] = 0; dns[d++] = 1; dns[d++] = 0; dns[d++] = 1;
    dns[d++] = 0; dns[d++] = 0; dns[d++] = 0; dns[d++] = 60; dns[d++] = 0; dns[d++] = 4;
    dns[d++] = 1; dns[d++] = 2; dns[d++] = 3; dns[d++] = 4;
    /* AAAA */
    dns[d++] = 0xc0; dns[d++] = cn_off; dns[d++] = 0; dns[d++] = 28; dns[d++] = 0; dns[d++] = 1;
    dns[d++] = 0; dns[d++] = 0; dns[d++] = 0; dns[d++] = 60; dns[d++] = 0; dns[d++] = 16;
    uint8_t a6[16]; inet_pton(AF_INET6, "2a00::1", a6); memcpy(dns + d, a6, 16); d += 16;
    union sockaddr_u dnss = mkaddr("8.8.8.8", 53), dnsx = mkaddr("8.8.8.8", 5353);
    quic_block_incoming(&dnsx, (char*)dns, d);
    union sockaddr_u t4 = mkaddr("1.2.3.4", 443), t6 = mkaddr("2a00::1", 443), t5 = mkaddr("1.2.3.5", 443);
    CHECK(quic_block_outgoing(&t4, "\x41zz", 3) == 0, "dns from non-53 port ignored");
    quic_block_incoming(&dnss, (char*)dns, d);
    CHECK(quic_block_outgoing(&t4, "\x41zz", 3) == 1, "dns-learned v4 blocked from first packet");
    CHECK(quic_block_outgoing(&t6, "\x41zz", 3) == 1, "dns-learned v6 blocked");
    CHECK(quic_block_outgoing(&t5, "\x41zz", 3) == 0, "unrelated ip allowed");
    /* truncated / malformed inputs must not crash */
    for (int cut = 0; cut < d; cut++) quic_block_incoming(&dnss, (char*)dns, cut);
    for (int cut = 0; cut < n1; cut += 7) quic_block_outgoing(&t5, (char*)buf, cut);
    srand(1); for (int it = 0; it < 20000; it++) { for (int i = 0; i < 1300; i++) pk[i] = rand(); pk[0] |= 0xc0; pk[1]=0;pk[2]=0;pk[3]=0;pk[4]=1; pk[5] = rand() % 21; quic_block_outgoing(&t5, (char*)pk, 64 + rand() % 1236); quic_block_incoming(&dnss, (char*)pk, rand() % 512); }
    CHECK(1, "fuzz 20000 random packets without crash");

    reset_state(); quic_block_set_all();
    CHECK(quic_block_outgoing(&t5, "x", 1) == 1 && quic_block_outgoing(&g80, "x", 1) == 0, "all mode: every udp/443 dropped, other ports kept");

    set_hosts("example.com");
    CHECK(quic_stats_add_service(0, "example.com", 11) == 0, "statistics service configured");
    CHECK(quic_block_outgoing(&g, (char*)buf, n1) == 1, "statistics packet blocked");
    struct quic_stats_snapshot stats;
    quic_stats_get(&stats);
    CHECK(stats.blocked_total == 1 && stats.blocked[0] == 1, "total and per-service drop counters");
    quic_block_tcp_connected(&g80);
    quic_stats_get(&stats);
    CHECK(stats.tcp_fallback_total == 0, "TCP fallback ignores another port");
    quic_block_tcp_connected(&g);
    quic_block_tcp_connected(&g);
    quic_stats_get(&stats);
    CHECK(stats.tcp_fallback_total == 1 && stats.tcp_fallback[0] == 1, "one confirmed TCP fallback per blocking episode");
    CHECK(stats.blocked_total == 1 && stats.blocked[0] == 1, "TCP confirmation does not alter drop counters");
    CHECK(quic_block_outgoing(&g, (char*)buf, n1) == 1, "another drop in the same blocking episode");
    quic_block_tcp_connected(&g);
    quic_stats_get(&stats);
    CHECK(stats.blocked_total == 2 && stats.blocked[0] == 2, "subsequent drop counted");
    CHECK(stats.tcp_fallback_total == 1 && stats.tcp_fallback[0] == 1, "later TCP connection does not duplicate episode fallback");

    printf(fails ? "\n%d FAILED\n" : "\nALL OK\n", fails);
    return fails != 0;
}
