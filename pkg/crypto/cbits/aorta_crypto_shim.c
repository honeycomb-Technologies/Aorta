/*
 * Minimal C FFI shim for Aorta Plutus cryptographic primitives:
 *   - CIP-0049: libsecp256k1 ECDSA (compressed 33B pk, 32B msg hash, 64B low-S sig)
 *               and BIP-340 Schnorr (32B x-only pk, arbitrary msg, 64B sig)
 *   - CIP-0381: libblst BLS12-381 G1/G2 group ops, hash-to-group, and pairings
 *
 * All public entry points take/write flat byte buffers so Blood code requires
 * zero `std.Unsafe` and avoids pointer-alignment UB via `memcpy`.
 */

#include <pthread.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#include <blst.h>
#include <secp256k1.h>
#include <secp256k1_extrakeys.h>
#include <secp256k1_schnorrsig.h>

_Static_assert(sizeof(blst_p1) == 144, "blst_p1 must be 144 bytes");
_Static_assert(sizeof(blst_p2) == 288, "blst_p2 must be 288 bytes");
_Static_assert(sizeof(blst_fp12) == 576, "blst_fp12 must be 576 bytes");
_Static_assert(sizeof(blst_scalar) == 32, "blst_scalar must be 32 bytes");

/* -------------------------------------------------------------------------- */
/* secp256k1 (CIP-0049)                                                       */
/* -------------------------------------------------------------------------- */

static pthread_once_t g_secp256k1_once = PTHREAD_ONCE_INIT;

static void aorta_secp256k1_init_once(void) {
    secp256k1_selftest();
}

static const secp256k1_context *aorta_secp256k1_verify_ctx(void) {
    pthread_once(&g_secp256k1_once, aorta_secp256k1_init_once);
    return secp256k1_context_static;
}

/*
 * Returns:
 *    1  valid signature (strictly low-S)
 *    0  signature failed verification (including high-S)
 *   -1  invalid compressed 33-byte public key
 *   -2  invalid compact 64-byte signature encoding
 */
int32_t aorta_secp256k1_verify_ecdsa(
    const uint8_t *pk33,
    const uint8_t *msg32,
    const uint8_t *sig64
) {
    if (pk33 == NULL || msg32 == NULL || sig64 == NULL) {
        return -1;
    }
    if (pk33[0] != 0x02 && pk33[0] != 0x03) {
        return -1;
    }

    const secp256k1_context *ctx = aorta_secp256k1_verify_ctx();
    secp256k1_pubkey pk;
    if (secp256k1_ec_pubkey_parse(ctx, &pk, pk33, 33) != 1) {
        return -1;
    }

    secp256k1_ecdsa_signature sig;
    if (secp256k1_ecdsa_signature_parse_compact(ctx, &sig, sig64) != 1) {
        return -2;
    }

    return secp256k1_ecdsa_verify(ctx, &sig, msg32, &pk) == 1 ? 1 : 0;
}

/*
 * Returns:
 *    1  valid BIP-340 Schnorr signature
 *    0  signature failed verification
 *   -1  invalid 32-byte x-only public key
 */
int32_t aorta_secp256k1_verify_schnorr(
    const uint8_t *xonly_pk32,
    const uint8_t *msg,
    size_t msg_len,
    const uint8_t *sig64
) {
    if (xonly_pk32 == NULL || sig64 == NULL || (msg == NULL && msg_len != 0)) {
        return -1;
    }

    const secp256k1_context *ctx = aorta_secp256k1_verify_ctx();
    secp256k1_xonly_pubkey pk;
    if (secp256k1_xonly_pubkey_parse(ctx, &pk, xonly_pk32) != 1) {
        return -1;
    }

    const unsigned char *m = msg_len == 0 ? NULL : msg;
    return secp256k1_schnorrsig_verify(ctx, sig64, m, msg_len, &pk) == 1 ? 1 : 0;
}

/* -------------------------------------------------------------------------- */
/* BLS12-381 G1 (CIP-0381)                                                    */
/* -------------------------------------------------------------------------- */

void aorta_bls12_381_g1_zero(uint8_t *out144) {
    memset(out144, 0, sizeof(blst_p1));
}

void aorta_bls12_381_g1_generator(uint8_t *out144) {
    memcpy(out144, blst_p1_generator(), sizeof(blst_p1));
}

void aorta_bls12_381_g1_compress(uint8_t *out48, const uint8_t *in144) {
    blst_p1 p;
    memcpy(&p, in144, sizeof(blst_p1));
    blst_p1_compress(out48, &p);
}

/*
 * Returns 0 (BLST_SUCCESS) on valid canonical compressed point in G1 subgroup,
 * or non-zero BLST_ERROR code otherwise.
 */
int32_t aorta_bls12_381_g1_uncompress(uint8_t *out144, const uint8_t *in48) {
    blst_p1_affine aff;
    BLST_ERROR err = blst_p1_uncompress(&aff, in48);
    if (err != BLST_SUCCESS) {
        return (int32_t)err;
    }
    blst_p1 p;
    blst_p1_from_affine(&p, &aff);
    if (!blst_p1_in_g1(&p)) {
        return (int32_t)BLST_POINT_NOT_IN_GROUP;
    }
    memcpy(out144, &p, sizeof(blst_p1));
    return 0;
}

int32_t aorta_bls12_381_g1_equal(const uint8_t *a144, const uint8_t *b144) {
    blst_p1 a, b;
    memcpy(&a, a144, sizeof(blst_p1));
    memcpy(&b, b144, sizeof(blst_p1));
    return blst_p1_is_equal(&a, &b) ? 1 : 0;
}

void aorta_bls12_381_g1_add(uint8_t *out144, const uint8_t *a144, const uint8_t *b144) {
    blst_p1 a, b, out;
    memcpy(&a, a144, sizeof(blst_p1));
    memcpy(&b, b144, sizeof(blst_p1));
    blst_p1_add_or_double(&out, &a, &b);
    memcpy(out144, &out, sizeof(blst_p1));
}

void aorta_bls12_381_g1_neg(uint8_t *out144, const uint8_t *a144) {
    blst_p1 p;
    memcpy(&p, a144, sizeof(blst_p1));
    blst_p1_cneg(&p, true);
    memcpy(out144, &p, sizeof(blst_p1));
}

void aorta_bls12_381_g1_scalar_mul(
    uint8_t *out144,
    const uint8_t *scalar_be32,
    const uint8_t *p144
) {
    blst_scalar s;
    blst_scalar_from_bendian(&s, scalar_be32);
    blst_p1 p, out;
    memcpy(&p, p144, sizeof(blst_p1));
    blst_p1_mult(&out, &p, s.b, 256);
    memcpy(out144, &out, sizeof(blst_p1));
}

int32_t aorta_bls12_381_g1_hash_to_group(
    uint8_t *out144,
    const uint8_t *msg,
    size_t msg_len,
    const uint8_t *dst,
    size_t dst_len
) {
    if (dst_len > 255) {
        return -1;
    }
    blst_p1 out;
    blst_hash_to_g1(
        &out,
        msg_len == 0 ? NULL : msg,
        msg_len,
        dst_len == 0 ? NULL : dst,
        dst_len,
        NULL,
        0
    );
    memcpy(out144, &out, sizeof(blst_p1));
    return 0;
}

/* -------------------------------------------------------------------------- */
/* BLS12-381 G2 (CIP-0381)                                                    */
/* -------------------------------------------------------------------------- */

void aorta_bls12_381_g2_zero(uint8_t *out288) {
    memset(out288, 0, sizeof(blst_p2));
}

void aorta_bls12_381_g2_generator(uint8_t *out288) {
    memcpy(out288, blst_p2_generator(), sizeof(blst_p2));
}

void aorta_bls12_381_g2_compress(uint8_t *out96, const uint8_t *in288) {
    blst_p2 p;
    memcpy(&p, in288, sizeof(blst_p2));
    blst_p2_compress(out96, &p);
}

int32_t aorta_bls12_381_g2_uncompress(uint8_t *out288, const uint8_t *in96) {
    blst_p2_affine aff;
    BLST_ERROR err = blst_p2_uncompress(&aff, in96);
    if (err != BLST_SUCCESS) {
        return (int32_t)err;
    }
    blst_p2 p;
    blst_p2_from_affine(&p, &aff);
    if (!blst_p2_in_g2(&p)) {
        return (int32_t)BLST_POINT_NOT_IN_GROUP;
    }
    memcpy(out288, &p, sizeof(blst_p2));
    return 0;
}

int32_t aorta_bls12_381_g2_equal(const uint8_t *a288, const uint8_t *b288) {
    blst_p2 a, b;
    memcpy(&a, a288, sizeof(blst_p2));
    memcpy(&b, b288, sizeof(blst_p2));
    return blst_p2_is_equal(&a, &b) ? 1 : 0;
}

void aorta_bls12_381_g2_add(uint8_t *out288, const uint8_t *a288, const uint8_t *b288) {
    blst_p2 a, b, out;
    memcpy(&a, a288, sizeof(blst_p2));
    memcpy(&b, b288, sizeof(blst_p2));
    blst_p2_add_or_double(&out, &a, &b);
    memcpy(out288, &out, sizeof(blst_p2));
}

void aorta_bls12_381_g2_neg(uint8_t *out288, const uint8_t *a288) {
    blst_p2 p;
    memcpy(&p, a288, sizeof(blst_p2));
    blst_p2_cneg(&p, true);
    memcpy(out288, &p, sizeof(blst_p2));
}

void aorta_bls12_381_g2_scalar_mul(
    uint8_t *out288,
    const uint8_t *scalar_be32,
    const uint8_t *p288
) {
    blst_scalar s;
    blst_scalar_from_bendian(&s, scalar_be32);
    blst_p2 p, out;
    memcpy(&p, p288, sizeof(blst_p2));
    blst_p2_mult(&out, &p, s.b, 256);
    memcpy(out288, &out, sizeof(blst_p2));
}

int32_t aorta_bls12_381_g2_hash_to_group(
    uint8_t *out288,
    const uint8_t *msg,
    size_t msg_len,
    const uint8_t *dst,
    size_t dst_len
) {
    if (dst_len > 255) {
        return -1;
    }
    blst_p2 out;
    blst_hash_to_g2(
        &out,
        msg_len == 0 ? NULL : msg,
        msg_len,
        dst_len == 0 ? NULL : dst,
        dst_len,
        NULL,
        0
    );
    memcpy(out288, &out, sizeof(blst_p2));
    return 0;
}

/* -------------------------------------------------------------------------- */
/* BLS12-381 Pairings (CIP-0381)                                              */
/* -------------------------------------------------------------------------- */

void aorta_bls12_381_miller_loop(
    uint8_t *out576,
    const uint8_t *g1_144,
    const uint8_t *g2_288
) {
    blst_p1 p1;
    blst_p2 p2;
    blst_p1_affine a1;
    blst_p2_affine a2;
    blst_fp12 out;
    memcpy(&p1, g1_144, sizeof(blst_p1));
    memcpy(&p2, g2_288, sizeof(blst_p2));
    blst_p1_to_affine(&a1, &p1);
    blst_p2_to_affine(&a2, &p2);
    /* Note: blst_miller_loop takes (out, Q in G2, P in G1). */
    blst_miller_loop(&out, &a2, &a1);
    memcpy(out576, &out, sizeof(blst_fp12));
}

void aorta_bls12_381_mul_ml_result(
    uint8_t *out576,
    const uint8_t *a576,
    const uint8_t *b576
) {
    blst_fp12 a, b, out;
    memcpy(&a, a576, sizeof(blst_fp12));
    memcpy(&b, b576, sizeof(blst_fp12));
    blst_fp12_mul(&out, &a, &b);
    memcpy(out576, &out, sizeof(blst_fp12));
}

int32_t aorta_bls12_381_final_verify(const uint8_t *a576, const uint8_t *b576) {
    blst_fp12 a, b;
    memcpy(&a, a576, sizeof(blst_fp12));
    memcpy(&b, b576, sizeof(blst_fp12));
    return blst_fp12_finalverify(&a, &b) ? 1 : 0;
}

/* ==========================================================================
 * Streaming SHA-256 shim over libsodium (unaligned-safe opaque 104B state)
 * ========================================================================== */
#include <sodium/crypto_hash_sha256.h>
_Static_assert(sizeof(crypto_hash_sha256_state) == 104, "crypto_hash_sha256_state size");

int32_t aorta_sha256_init(uint8_t *state104) {
    crypto_hash_sha256_state st;
    int rc = crypto_hash_sha256_init(&st);
    memcpy(state104, &st, sizeof(st));
    return rc;
}

int32_t aorta_sha256_update(uint8_t *state104, const uint8_t *in, uint64_t inlen) {
    crypto_hash_sha256_state st;
    memcpy(&st, state104, sizeof(st));
    int rc = crypto_hash_sha256_update(&st, in, (unsigned long long)inlen);
    memcpy(state104, &st, sizeof(st));
    return rc;
}

int32_t aorta_sha256_final(uint8_t *state104, uint8_t *out32) {
    crypto_hash_sha256_state st;
    memcpy(&st, state104, sizeof(st));
    int rc = crypto_hash_sha256_final(&st, out32);
    memcpy(state104, &st, sizeof(st));
    return rc;
}
