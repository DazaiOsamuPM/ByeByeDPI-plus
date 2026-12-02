#include "quic.h"

#include <stdint.h>
#ifdef _WIN32
#include <windows.h>
#else
#include <pthread.h>
#endif
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "mpool.h"
#include "packets.h"
#include "error.h"

int parse_hosts(struct mphdr *hdr, char *buffer, size_t size);

#define QB_PORT 443

#define QB_IP_SLOTS 2048
#define QB_IP_PROBE 8
#define QB_IP_TTL_MIN 600
#define QB_IP_TTL_MAX 86400
#define QB_SNI_IP_TTL 1800

#define QB_FLOWS 32
#define QB_FLOW_TTL 30
#define QB_CH_MAX 4096
#define QB_REC 5
#define QB_FALLBACK_TTL 30
#define QB_FALLBACK_SLOTS 256

#define QB_PENDING 1
#define QB_ALLOW 2
#define QB_BLOCK 3

static bool qb_all = 0;
static struct mphdr *qb_hosts = 0;

struct qb_ip {
    uint8_t len;
    uint8_t addr[16];
    time_t exp;
    uint64_t services;
};
static struct qb_ip *qb_ips = 0;

struct qb_flow {
    uint8_t dcid[20];
    uint8_t dcid_len;
    uint8_t state;
    time_t time;
    uint8_t data[QB_REC + QB_CH_MAX];
    uint8_t mask[QB_CH_MAX / 8];
};
static struct qb_flow *qb_flows = 0;

struct qb_service {
    struct mphdr *hosts;
    char *data;
    uint64_t blocked;
    uint64_t tcp_fallback;
};
static struct qb_service qb_services[QUIC_STATS_MAX_SERVICES];

struct qb_fallback {
    uint8_t len;
    uint8_t addr[16];
    uint64_t services;
    time_t exp;
    uint8_t confirmed;
};
static struct qb_fallback qb_fallbacks[QB_FALLBACK_SLOTS];
static uint64_t qb_blocked_total;
static uint64_t qb_tcp_fallback_total;
#ifdef _WIN32
static SRWLOCK qb_stats_lock = SRWLOCK_INIT;
#define QB_STATS_LOCK() AcquireSRWLockExclusive(&qb_stats_lock)
#define QB_STATS_UNLOCK() ReleaseSRWLockExclusive(&qb_stats_lock)
#else
static pthread_mutex_t qb_stats_lock = PTHREAD_MUTEX_INITIALIZER;
#define QB_STATS_LOCK() pthread_mutex_lock(&qb_stats_lock)
#define QB_STATS_UNLOCK() pthread_mutex_unlock(&qb_stats_lock)
#endif


/* ------------------------------------------------------------------ */
/* SHA-256 / HMAC / HKDF                                               */
/* ------------------------------------------------------------------ */

struct sha256 {
    uint32_t h[8];
    uint64_t len;
    uint8_t buf[64];
    size_t n;
};

static const uint32_t sha_k[64] = {
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1,
    0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786,
    0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147,
    0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
    0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a,
    0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
};

#define ROR32(x, n) (((x) >> (n)) | ((x) << (32 - (n))))

static void sha256_block(struct sha256 *c, const uint8_t *p)
{
    uint32_t w[64], a, b, d, e, f, g, h, cc;
    int i;
    for (i = 0; i < 16; i++) {
        w[i] = (uint32_t )p[i * 4] << 24 | (uint32_t )p[i * 4 + 1] << 16
            | (uint32_t )p[i * 4 + 2] << 8 | p[i * 4 + 3];
    }
    for (i = 16; i < 64; i++) {
        uint32_t s0 = ROR32(w[i - 15], 7) ^ ROR32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = ROR32(w[i - 2], 17) ^ ROR32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    a = c->h[0]; b = c->h[1]; cc = c->h[2]; d = c->h[3];
    e = c->h[4]; f = c->h[5]; g = c->h[6]; h = c->h[7];
    
    for (i = 0; i < 64; i++) {
        uint32_t s1 = ROR32(e, 6) ^ ROR32(e, 11) ^ ROR32(e, 25);
        uint32_t ch = (e & f) ^ (~e & g);
        uint32_t t1 = h + s1 + ch + sha_k[i] + w[i];
        uint32_t s0 = ROR32(a, 2) ^ ROR32(a, 13) ^ ROR32(a, 22);
        uint32_t mj = (a & b) ^ (a & cc) ^ (b & cc);
        uint32_t t2 = s0 + mj;
        h = g; g = f; f = e; e = d + t1;
        d = cc; cc = b; b = a; a = t1 + t2;
    }
    c->h[0] += a; c->h[1] += b; c->h[2] += cc; c->h[3] += d;
    c->h[4] += e; c->h[5] += f; c->h[6] += g; c->h[7] += h;
}


static void sha256_init(struct sha256 *c)
{
    static const uint32_t iv[8] = {
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
    };
    memcpy(c->h, iv, sizeof(iv));
    c->len = 0;
    c->n = 0;
}


static void sha256_update(struct sha256 *c, const uint8_t *p, size_t n)
{
    c->len += n;
    while (n > 0) {
        size_t k = 64 - c->n;
        if (k > n) k = n;
        memcpy(c->buf + c->n, p, k);
        c->n += k; p += k; n -= k;
        if (c->n == 64) {
            sha256_block(c, c->buf);
            c->n = 0;
        }
    }
}


static void sha256_final(struct sha256 *c, uint8_t out[32])
{
    uint64_t bits = c->len * 8;
    uint8_t pad = 0x80, zero = 0, lb[8];
    int i;
    sha256_update(c, &pad, 1);
    while (c->n != 56) {
        sha256_update(c, &zero, 1);
    }
    for (i = 0; i < 8; i++) {
        lb[i] = (uint8_t )(bits >> (56 - i * 8));
    }
    sha256_update(c, lb, 8);
    for (i = 0; i < 8; i++) {
        out[i * 4] = (uint8_t )(c->h[i] >> 24);
        out[i * 4 + 1] = (uint8_t )(c->h[i] >> 16);
        out[i * 4 + 2] = (uint8_t )(c->h[i] >> 8);
        out[i * 4 + 3] = (uint8_t )c->h[i];
    }
}


static void hmac_sha256(const uint8_t *key, size_t klen,
        const uint8_t *msg, size_t mlen, uint8_t out[32])
{
    uint8_t k[64], ipad[64], opad[64], ih[32];
    struct sha256 c;
    int i;
    memset(k, 0, sizeof(k));
    if (klen > 64) {
        sha256_init(&c);
        sha256_update(&c, key, klen);
        sha256_final(&c, k);
    } else {
        memcpy(k, key, klen);
    }
    for (i = 0; i < 64; i++) {
        ipad[i] = k[i] ^ 0x36;
        opad[i] = k[i] ^ 0x5c;
    }
    sha256_init(&c);
    sha256_update(&c, ipad, 64);
    sha256_update(&c, msg, mlen);
    sha256_final(&c, ih);
    
    sha256_init(&c);
    sha256_update(&c, opad, 64);
    sha256_update(&c, ih, 32);
    sha256_final(&c, out);
}


/* HKDF-Expand-Label with empty context, out_len <= 32 */
static void hkdf_expand_label(const uint8_t secret[32],
        const char *label, uint8_t *out, size_t out_len)
{
    uint8_t info[2 + 1 + 255 + 1 + 1], t[32];
    size_t llen = strlen(label), p = 0;
    
    info[p++] = (uint8_t )(out_len >> 8);
    info[p++] = (uint8_t )out_len;
    info[p++] = (uint8_t )(6 + llen);
    memcpy(info + p, "tls13 ", 6);
    p += 6;
    memcpy(info + p, label, llen);
    p += llen;
    info[p++] = 0;
    info[p++] = 1;
    
    hmac_sha256(secret, 32, info, p, t);
    memcpy(out, t, out_len);
}


/* ------------------------------------------------------------------ */
/* AES-128 (encryption only)                                           */
/* ------------------------------------------------------------------ */

static const uint8_t aes_sbox[256] = {
    0x63,0x7c,0x77,0x7b,0xf2,0x6b,0x6f,0xc5,0x30,0x01,0x67,0x2b,0xfe,0xd7,0xab,0x76,
    0xca,0x82,0xc9,0x7d,0xfa,0x59,0x47,0xf0,0xad,0xd4,0xa2,0xaf,0x9c,0xa4,0x72,0xc0,
    0xb7,0xfd,0x93,0x26,0x36,0x3f,0xf7,0xcc,0x34,0xa5,0xe5,0xf1,0x71,0xd8,0x31,0x15,
    0x04,0xc7,0x23,0xc3,0x18,0x96,0x05,0x9a,0x07,0x12,0x80,0xe2,0xeb,0x27,0xb2,0x75,
    0x09,0x83,0x2c,0x1a,0x1b,0x6e,0x5a,0xa0,0x52,0x3b,0xd6,0xb3,0x29,0xe3,0x2f,0x84,
    0x53,0xd1,0x00,0xed,0x20,0xfc,0xb1,0x5b,0x6a,0xcb,0xbe,0x39,0x4a,0x4c,0x58,0xcf,
    0xd0,0xef,0xaa,0xfb,0x43,0x4d,0x33,0x85,0x45,0xf9,0x02,0x7f,0x50,0x3c,0x9f,0xa8,
    0x51,0xa3,0x40,0x8f,0x92,0x9d,0x38,0xf5,0xbc,0xb6,0xda,0x21,0x10,0xff,0xf3,0xd2,
    0xcd,0x0c,0x13,0xec,0x5f,0x97,0x44,0x17,0xc4,0xa7,0x7e,0x3d,0x64,0x5d,0x19,0x73,
    0x60,0x81,0x4f,0xdc,0x22,0x2a,0x90,0x88,0x46,0xee,0xb8,0x14,0xde,0x5e,0x0b,0xdb,
    0xe0,0x32,0x3a,0x0a,0x49,0x06,0x24,0x5c,0xc2,0xd3,0xac,0x62,0x91,0x95,0xe4,0x79,
    0xe7,0xc8,0x37,0x6d,0x8d,0xd5,0x4e,0xa9,0x6c,0x56,0xf4,0xea,0x65,0x7a,0xae,0x08,
    0xba,0x78,0x25,0x2e,0x1c,0xa6,0xb4,0xc6,0xe8,0xdd,0x74,0x1f,0x4b,0xbd,0x8b,0x8a,
    0x70,0x3e,0xb5,0x66,0x48,0x03,0xf6,0x0e,0x61,0x35,0x57,0xb9,0x86,0xc1,0x1d,0x9e,
    0xe1,0xf8,0x98,0x11,0x69,0xd9,0x8e,0x94,0x9b,0x1e,0x87,0xe9,0xce,0x55,0x28,0xdf,
    0x8c,0xa1,0x89,0x0d,0xbf,0xe6,0x42,0x68,0x41,0x99,0x2d,0x0f,0xb0,0x54,0xbb,0x16
};


static void aes128_expand(const uint8_t key[16], uint8_t rk[176])
{
    static const uint8_t rcon[10] = {
        0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1b, 0x36
    };
    int i;
    memcpy(rk, key, 16);
    for (i = 16; i < 176; i += 4) {
        uint8_t t[4];
        memcpy(t, rk + i - 4, 4);
        if (i % 16 == 0) {
            uint8_t x = t[0];
            t[0] = aes_sbox[t[1]] ^ rcon[i / 16 - 1];
            t[1] = aes_sbox[t[2]];
            t[2] = aes_sbox[t[3]];
            t[3] = aes_sbox[x];
        }
        rk[i] = rk[i - 16] ^ t[0];
        rk[i + 1] = rk[i - 15] ^ t[1];
        rk[i + 2] = rk[i - 14] ^ t[2];
        rk[i + 3] = rk[i - 13] ^ t[3];
    }
}


#define XTIME(x) ((uint8_t )(((x) << 1) ^ (((x) & 0x80) ? 0x1b : 0)))

static void aes128_encrypt(const uint8_t rk[176],
        const uint8_t in[16], uint8_t out[16])
{
    uint8_t s[16], t[16];
    int r, i, c;
    for (i = 0; i < 16; i++) {
        s[i] = in[i] ^ rk[i];
    }
    for (r = 1; r <= 10; r++) {
        /* SubBytes + ShiftRows (state is column-major) */
        for (c = 0; c < 4; c++) {
            for (i = 0; i < 4; i++) {
                t[c * 4 + i] = aes_sbox[s[((c + i) % 4) * 4 + i]];
            }
        }
        if (r != 10) {
            /* MixColumns */
            for (c = 0; c < 4; c++) {
                uint8_t *p = t + c * 4;
                uint8_t a0 = p[0], a1 = p[1], a2 = p[2], a3 = p[3];
                uint8_t all = a0 ^ a1 ^ a2 ^ a3;
                p[0] ^= all ^ XTIME((uint8_t )(a0 ^ a1));
                p[1] ^= all ^ XTIME((uint8_t )(a1 ^ a2));
                p[2] ^= all ^ XTIME((uint8_t )(a2 ^ a3));
                p[3] ^= all ^ XTIME((uint8_t )(a3 ^ a0));
            }
        }
        for (i = 0; i < 16; i++) {
            s[i] = t[i] ^ rk[r * 16 + i];
        }
    }
    memcpy(out, s, 16);
}


/* ------------------------------------------------------------------ */
/* QUIC Initial                                                        */
/* ------------------------------------------------------------------ */

static int quic_varint(const uint8_t *p, size_t n, size_t *off, uint64_t *v)
{
    if (*off >= n) {
        return -1;
    }
    size_t l = (size_t )1 << (p[*off] >> 6), i;
    if (*off + l > n) {
        return -1;
    }
    *v = p[*off] & 0x3f;
    for (i = 1; i < l; i++) {
        *v = (*v << 8) | p[*off + i];
    }
    *off += l;
    return 0;
}


/*
 * Removes header protection and decrypts the first (Initial) packet
 * of the datagram. The AEAD tag is not verified: only the plaintext
 * is needed. Returns plaintext length or -1.
 */
static int quic_open_initial(const uint8_t *pkt, size_t n,
        uint8_t *out, size_t out_size, const uint8_t **dcid, uint8_t *dcid_len)
{
    static const uint8_t salt_v1[20] = {
        0x38, 0x76, 0x2c, 0xf7, 0xf5, 0x59, 0x34, 0xb3, 0x4d, 0x17,
        0x9a, 0xe6, 0xa4, 0xc8, 0x0c, 0xad, 0xcc, 0xbb, 0x7f, 0x0a
    };
    static const uint8_t salt_v2[20] = {
        0x0d, 0xed, 0xe3, 0xde, 0xf7, 0x00, 0xa6, 0xdb, 0x81, 0x93,
        0x81, 0xbe, 0x6e, 0x26, 0x9d, 0xcb, 0xf9, 0xbd, 0x2e, 0xd9
    };
    if (n < 64 || !(pkt[0] & 0x80)) {
        return -1;
    }
    uint32_t ver = (uint32_t )pkt[1] << 24 | (uint32_t )pkt[2] << 16
        | (uint32_t )pkt[3] << 8 | pkt[4];
    int type = (pkt[0] >> 4) & 3;
    bool v2;
    
    if (ver == 0x00000001 && type == 0) {
        v2 = 0;
    }
    else if (ver == 0x6b3343cf && type == 1) {
        v2 = 1;
    }
    else return -1;
    
    size_t off = 5;
    uint8_t dl = pkt[off++];
    if (dl > 20 || off + dl >= n) {
        return -1;
    }
    *dcid = pkt + off;
    *dcid_len = dl;
    off += dl;
    
    uint8_t sl = pkt[off++];
    if (sl > 20 || off + sl >= n) {
        return -1;
    }
    off += sl;
    
    uint64_t tlen, plen;
    if (quic_varint(pkt, n, &off, &tlen) || tlen > n - off) {
        return -1;
    }
    off += tlen;
    if (quic_varint(pkt, n, &off, &plen) || plen > n - off || plen < 20) {
        return -1;
    }
    size_t pn_off = off;
    if (pn_off + 4 + 16 > n) {
        return -1;
    }
    uint8_t isec[32], csec[32], key[16], iv[12], hp[16];
    uint8_t rk[176], mask[16];
    
    hmac_sha256(v2 ? salt_v2 : salt_v1, 20, *dcid, dl, isec);
    hkdf_expand_label(isec, "client in", csec, 32);
    hkdf_expand_label(csec, v2 ? "quicv2 key" : "quic key", key, 16);
    hkdf_expand_label(csec, v2 ? "quicv2 iv" : "quic iv", iv, 12);
    hkdf_expand_label(csec, v2 ? "quicv2 hp" : "quic hp", hp, 16);
    
    aes128_expand(hp, rk);
    aes128_encrypt(rk, pkt + pn_off + 4, mask);
    
    uint8_t b0 = pkt[0] ^ (mask[0] & 0x0f);
    size_t pnl = (b0 & 3) + 1, i;
    uint64_t pn = 0;
    for (i = 0; i < pnl; i++) {
        pn = (pn << 8) | (uint8_t )(pkt[pn_off + i] ^ mask[1 + i]);
    }
    if (plen < pnl + 16) {
        return -1;
    }
    size_t pay = pn_off + pnl, len = plen - pnl - 16;
    if (len > out_size) {
        return -1;
    }
    for (i = 0; i < 8; i++) {
        iv[11 - i] ^= (uint8_t )(pn >> (8 * i));
    }
    aes128_expand(key, rk);
    
    uint8_t ctr[16], ks[16];
    uint32_t cnt = 2;
    memcpy(ctr, iv, 12);
    
    for (i = 0; i < len; i += 16) {
        size_t j, k = len - i < 16 ? len - i : 16;
        ctr[12] = (uint8_t )(cnt >> 24);
        ctr[13] = (uint8_t )(cnt >> 16);
        ctr[14] = (uint8_t )(cnt >> 8);
        ctr[15] = (uint8_t )cnt;
        cnt++;
        aes128_encrypt(rk, ctr, ks);
        for (j = 0; j < k; j++) {
            out[i + j] = pkt[pay + i + j] ^ ks[j];
        }
    }
    return (int )len;
}


static void flow_store(struct qb_flow *f,
        uint64_t offs, const uint8_t *p, uint64_t len)
{
    if (offs >= QB_CH_MAX) {
        return;
    }
    if (offs + len > QB_CH_MAX) {
        len = QB_CH_MAX - offs;
    }
    memcpy(f->data + QB_REC + offs, p, len);
    uint64_t i;
    for (i = offs; i < offs + len; i++) {
        f->mask[i / 8] |= (uint8_t )(1 << (i % 8));
    }
}


/* collects CRYPTO frames; returns -1 on malformed payload */
static int flow_collect(struct qb_flow *f, const uint8_t *p, size_t n)
{
    size_t off = 0;
    while (off < n) {
        uint64_t type, a, b, cnt, i;
        if (quic_varint(p, n, &off, &type)) {
            return -1;
        }
        switch (type) {
        case 0x00: /* PADDING */
        case 0x01: /* PING */
            break;
        case 0x02: /* ACK */
        case 0x03:
            if (quic_varint(p, n, &off, &a)
                    || quic_varint(p, n, &off, &a)
                    || quic_varint(p, n, &off, &cnt)
                    || quic_varint(p, n, &off, &a)) {
                return -1;
            }
            for (i = 0; i < cnt; i++) {
                if (quic_varint(p, n, &off, &a)
                        || quic_varint(p, n, &off, &b)) {
                    return -1;
                }
            }
            if (type == 0x03) {
                for (i = 0; i < 3; i++) {
                    if (quic_varint(p, n, &off, &a)) {
                        return -1;
                    }
                }
            }
            break;
        case 0x06: /* CRYPTO */
            if (quic_varint(p, n, &off, &a)
                    || quic_varint(p, n, &off, &b) || b > n - off) {
                return -1;
            }
            flow_store(f, a, p + off, b);
            off += b;
            break;
        default:
            return 0;
        }
    }
    return 0;
}


static size_t flow_prefix(const struct qb_flow *f)
{
    size_t i = 0;
    while (i < QB_CH_MAX && (f->mask[i / 8] & (1 << (i % 8)))) {
        i++;
    }
    return i;
}


/* ------------------------------------------------------------------ */
/* hosts and addresses                                                 */
/* ------------------------------------------------------------------ */

static int host_key(const char *name, int len, char buf[256])
{
    int i;
    if (len <= 0 || len > 253) {
        return 0;
    }
    for (i = 0; i < len; i++) {
        char c = name[i];
        buf[i] = (c >= 'A' && c <= 'Z') ? (char )(c + 32) : c;
    }
    if (buf[len - 1] == '.') {
        len--;
    }
    return len;
}

static bool host_blocked(const char *name, int len)
{
    char buf[256];
    if (!qb_hosts || !(len = host_key(name, len, buf))) {
        return 0;
    }
    struct elem *v = mem_get(qb_hosts, buf, len);
    return v && v->len <= len;
}

static uint64_t host_service_mask(const char *name, int len)
{
    char buf[256];
    uint64_t mask = 0;
    if (!(len = host_key(name, len, buf))) {
        return 0;
    }
    for (unsigned int i = 0; i < QUIC_STATS_MAX_SERVICES; i++) {
        const struct mphdr *hosts = qb_services[i].hosts;
        if (!hosts) {
            continue;
        }
        struct elem *v = mem_get(hosts, buf, len);
        if (v && v->len <= len) {
            mask |= (uint64_t )1 << i;
        }
    }
    return mask;
}


static int addr_key(const union sockaddr_u *a, uint8_t out[16])
{
    if (a->sa.sa_family == AF_INET) {
        memcpy(out, &a->in.sin_addr, 4);
        return 4;
    }
    if (a->sa.sa_family == AF_INET6) {
        const uint8_t *p = (const uint8_t *)&a->in6.sin6_addr;
        static const uint8_t mapped[12] = {
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff
        };
        if (!memcmp(p, mapped, 12)) {
            memcpy(out, p + 12, 4);
            return 4;
        }
        memcpy(out, p, 16);
        return 16;
    }
    return 0;
}


static uint32_t ip_hash(const uint8_t *a, int len)
{
    uint32_t h = 2166136261u;
    int i;
    for (i = 0; i < len; i++) {
        h = (h ^ a[i]) * 16777619u;
    }
    return h;
}


static void ip_add(const uint8_t *a, int len, uint32_t ttl, uint64_t services)
{
    if (!qb_ips || !len) {
        return;
    }
    time_t now = time(0);
    uint32_t h = ip_hash(a, len);
    struct qb_ip *slot = 0;
    bool same = 0;
    int i;
    for (i = 0; i < QB_IP_PROBE; i++) {
        struct qb_ip *s = &qb_ips[(h + i) % QB_IP_SLOTS];
        if (s->len == len && !memcmp(s->addr, a, len)) {
            slot = s;
            same = 1;
            break;
        }
        if (!slot || s->exp < slot->exp) {
            slot = s;
        }
    }
    if (!same) {
        slot->services = 0;
    }
    slot->len = (uint8_t )len;
    memcpy(slot->addr, a, len);
    slot->services |= services;
    if (slot->exp < now + (time_t )ttl) {
        slot->exp = now + ttl;
    }
}


static struct qb_ip *ip_find(const uint8_t *a, int len)
{
    if (!qb_ips || !len) {
        return 0;
    }
    time_t now = time(0);
    uint32_t h = ip_hash(a, len);
    int i;
    for (i = 0; i < QB_IP_PROBE; i++) {
        struct qb_ip *s = &qb_ips[(h + i) % QB_IP_SLOTS];
        if (s->len == len && !memcmp(s->addr, a, len)) {
            return s->exp > now ? s : 0;
        }
    }
    return 0;
}


static struct qb_flow *flow_get(const uint8_t *dcid, uint8_t dl)
{
    time_t now = time(0);
    struct qb_flow *old = &qb_flows[0];
    int i;
    for (i = 0; i < QB_FLOWS; i++) {
        struct qb_flow *f = &qb_flows[i];
        if (f->state && f->dcid_len == dl && !memcmp(f->dcid, dcid, dl)
                && now - f->time < QB_FLOW_TTL) {
            f->time = now;
            return f;
        }
        if (!f->state || f->time < old->time) {
            old = f;
        }
    }
    memset(old, 0, sizeof(*old));
    memcpy(old->dcid, dcid, dl);
    old->dcid_len = dl;
    old->state = QB_PENDING;
    old->time = now;
    return old;
}


static void fallback_mark(const union sockaddr_u *dst, uint64_t services)
{
    uint8_t ip[16];
    int len = addr_key(dst, ip);
    if (!len) {
        return;
    }
    time_t now = time(0);
    struct qb_fallback *slot = 0;
    bool same = 0;
    for (int i = 0; i < QB_FALLBACK_SLOTS; i++) {
        struct qb_fallback *s = &qb_fallbacks[i];
        if (s->len == len && !memcmp(s->addr, ip, len) && s->exp >= now) {
            slot = s;
            same = 1;
            break;
        }
        if (!slot || s->exp < slot->exp) {
            slot = s;
        }
    }
    if (!same) {
        slot->services = 0;
        slot->confirmed = 0;
    }
    slot->len = (uint8_t )len;
    memcpy(slot->addr, ip, len);
    if (!slot->confirmed) {
        slot->services |= services;
    }
    slot->exp = now + QB_FALLBACK_TTL;
}

static void stats_drop(const union sockaddr_u *dst, uint64_t services)
{
    QB_STATS_LOCK();
    qb_blocked_total++;
    for (unsigned int i = 0; i < QUIC_STATS_MAX_SERVICES; i++) {
        if (services & ((uint64_t )1 << i)) {
            qb_services[i].blocked++;
        }
    }
    fallback_mark(dst, services);
    QB_STATS_UNLOCK();
}


/* ------------------------------------------------------------------ */
/* public                                                              */
/* ------------------------------------------------------------------ */

void quic_block_set_all(void)
{
    qb_all = 1;
}


int quic_block_set_hosts(char *data, size_t size)
{
    if (!qb_hosts) {
        qb_hosts = mem_pool(MF_STATIC, CMP_HOST);
        if (!qb_hosts) {
            return -1;
        }
    }
    if (!qb_ips) {
        qb_ips = calloc(QB_IP_SLOTS, sizeof(struct qb_ip));
    }
    if (!qb_flows) {
        qb_flows = calloc(QB_FLOWS, sizeof(struct qb_flow));
    }
    if (!qb_ips || !qb_flows) {
        return -1;
    }
    return parse_hosts(qb_hosts, data, size);
}


int quic_stats_add_service(unsigned int index, char *data, size_t size)
{
    if (index >= QUIC_STATS_MAX_SERVICES || !data || !size) {
        return -1;
    }
    QB_STATS_LOCK();
    bool occupied = qb_services[index].hosts != 0;
    QB_STATS_UNLOCK();
    if (occupied) {
        return -1;
    }
    struct mphdr *hosts = mem_pool(MF_STATIC, CMP_HOST);
    char *copy = malloc(size + 1);
    if (!hosts || !copy) {
        mem_destroy(hosts);
        free(copy);
        return -1;
    }
    memcpy(copy, data, size);
    copy[size] = 0;
    if (parse_hosts(hosts, copy, size)) {
        mem_destroy(hosts);
        free(copy);
        return -1;
    }
    QB_STATS_LOCK();
    qb_services[index].hosts = hosts;
    qb_services[index].data = copy;
    QB_STATS_UNLOCK();
    return 0;
}


void quic_stats_get(struct quic_stats_snapshot *out)
{
    if (!out) {
        return;
    }
    memset(out, 0, sizeof(*out));
    QB_STATS_LOCK();
    out->blocked_total = qb_blocked_total;
    out->tcp_fallback_total = qb_tcp_fallback_total;
    for (unsigned int i = 0; i < QUIC_STATS_MAX_SERVICES; i++) {
        out->blocked[i] = qb_services[i].blocked;
        out->tcp_fallback[i] = qb_services[i].tcp_fallback;
    }
    QB_STATS_UNLOCK();
}


void quic_block_tcp_connected(const union sockaddr_u *dst)
{
    if (!dst || ntohs(dst->in.sin_port) != QB_PORT) {
        return;
    }
    uint8_t ip[16];
    int len = addr_key(dst, ip);
    if (!len) {
        return;
    }
    time_t now = time(0);
    QB_STATS_LOCK();
    for (int i = 0; i < QB_FALLBACK_SLOTS; i++) {
        struct qb_fallback *s = &qb_fallbacks[i];
        if (s->len != len || memcmp(s->addr, ip, len)) {
            continue;
        }
        if (s->exp < now) {
            s->len = 0;
            s->services = 0;
            s->confirmed = 0;
            continue;
        }
        if (s->confirmed) {
            break;
        }
        qb_tcp_fallback_total++;
        for (unsigned int j = 0; j < QUIC_STATS_MAX_SERVICES; j++) {
            if (s->services & ((uint64_t )1 << j)) {
                qb_services[j].tcp_fallback++;
            }
        }
        /* Keep the confirmed marker until this blocking episode expires. */
        s->confirmed = 1;
        break;
    }
    QB_STATS_UNLOCK();
}


bool quic_block_enabled(void)
{
    return qb_all || qb_hosts;
}


bool quic_block_outgoing(const union sockaddr_u *dst,
        const char *data, ssize_t n)
{
    if (!dst || ntohs(dst->in.sin_port) != QB_PORT) {
        return 0;
    }
    if (qb_all) {
        stats_drop(dst, 0);
        return 1;
    }
    if (!qb_hosts || n <= 0) {
        return 0;
    }
    uint8_t ip[16];
    int iplen = addr_key(dst, ip);
    struct qb_ip *known = ip_find(ip, iplen);
    if (known) {
        stats_drop(dst, known->services);
        return 1;
    }
    static uint8_t plain[2048];
    const uint8_t *dcid = 0;
    uint8_t dl = 0;

    int pl = quic_open_initial((const uint8_t *)data, n,
        plain, sizeof(plain), &dcid, &dl);
    if (pl < 0) {
        return 0;
    }
    struct qb_flow *f = flow_get(dcid, dl);

    if (f->state == QB_BLOCK) {
        known = ip_find(ip, iplen);
        stats_drop(dst, known ? known->services : 0);
        return 1;
    }
    if (f->state == QB_ALLOW) {
        return 0;
    }
    if (flow_collect(f, plain, pl) < 0) {
        f->state = QB_ALLOW;
        return 0;
    }
    size_t have = flow_prefix(f);
    if (have < 4) {
        return 0;
    }
    uint8_t *ch = f->data + QB_REC;
    if (ch[0] != 0x01) {
        f->state = QB_ALLOW;
        return 0;
    }
    size_t total = 4 + ((size_t )ch[1] << 16 | (size_t )ch[2] << 8 | ch[3]);
    if (have > total) {
        have = total;
    }
    f->data[0] = 0x16;
    f->data[1] = 0x03;
    f->data[2] = 0x01;
    f->data[3] = (uint8_t )(total >> 8);
    f->data[4] = (uint8_t )total;

    char *host = 0;
    int hlen = parse_tls((char *)f->data, QB_REC + have, &host);

    if (hlen > 0) {
        if (host_blocked(host, hlen)) {
            uint64_t services = host_service_mask(host, hlen);
            f->state = QB_BLOCK;
            ip_add(ip, iplen, QB_SNI_IP_TTL, services);
            stats_drop(dst, services);
            LOG(LOG_S, "quic blocked: %.*s\n", hlen, host);
            return 1;
        }
        f->state = QB_ALLOW;
        return 0;
    }
    if (have >= total || total > QB_CH_MAX) {
        f->state = QB_ALLOW;
    }
    return 0;
}


static int dns_skip_name(const uint8_t *p, size_t n, size_t *off)
{
    while (*off < n) {
        uint8_t l = p[*off];
        if (l == 0) {
            (*off)++;
            return 0;
        }
        if ((l & 0xc0) == 0xc0) {
            *off += 2;
            return *off <= n ? 0 : -1;
        }
        if (l & 0xc0) {
            return -1;
        }
        *off += 1 + l;
    }
    return -1;
}


static int dns_read_name(const uint8_t *p, size_t n,
        size_t off, char *out, int out_size)
{
    int len = 0, jumps = 0;
    while (off < n) {
        uint8_t l = p[off];
        if (l == 0) {
            return len;
        }
        if ((l & 0xc0) == 0xc0) {
            if (off + 1 >= n || ++jumps > 16) {
                return -1;
            }
            off = ((size_t )(l & 0x3f) << 8) | p[off + 1];
            continue;
        }
        if ((l & 0xc0) || off + 1 + l > n
                || len + l + 1 >= out_size) {
            return -1;
        }
        if (len) {
            out[len++] = '.';
        }
        memcpy(out + len, p + off + 1, l);
        len += l;
        off += 1 + l;
    }
    return -1;
}


void quic_block_incoming(const union sockaddr_u *src,
        const char *data, ssize_t sn)
{
    if (!qb_hosts || sn < 12 || ntohs(src->in.sin_port) != 53) {
        return;
    }
    const uint8_t *p = (const uint8_t *)data;
    size_t n = (size_t )sn;
    
    if (!(p[2] & 0x80) || (p[3] & 0x0f)) {
        return;
    }
    uint16_t qd = (uint16_t )(p[4] << 8 | p[5]);
    uint16_t an = (uint16_t )(p[6] << 8 | p[7]);
    if (qd != 1 || !an) {
        return;
    }
    char name[256];
    int nlen = dns_read_name(p, n, 12, name, sizeof(name));
    if (nlen <= 0 || !host_blocked(name, nlen)) {
        return;
    }
    uint64_t services = host_service_mask(name, nlen);
    size_t off = 12;
    if (dns_skip_name(p, n, &off) || off + 4 > n) {
        return;
    }
    off += 4;
    
    int i, added = 0;
    for (i = 0; i < an; i++) {
        if (dns_skip_name(p, n, &off) || off + 10 > n) {
            return;
        }
        uint16_t type = (uint16_t )(p[off] << 8 | p[off + 1]);
        uint32_t ttl = (uint32_t )p[off + 4] << 24 | (uint32_t )p[off + 5] << 16
            | (uint32_t )p[off + 6] << 8 | p[off + 7];
        uint16_t rdlen = (uint16_t )(p[off + 8] << 8 | p[off + 9]);
        off += 10;
        if (off + rdlen > n) {
            return;
        }
        if (ttl < QB_IP_TTL_MIN) ttl = QB_IP_TTL_MIN;
        if (ttl > QB_IP_TTL_MAX) ttl = QB_IP_TTL_MAX;
        
        if ((type == 1 && rdlen == 4) || (type == 28 && rdlen == 16)) {
            ip_add(p + off, rdlen, ttl, services);
            added++;
        }
        off += rdlen;
    }
    if (added) {
        LOG(LOG_S, "quic block: learned %d addr for %.*s\n", added, nlen, name);
    }
}
