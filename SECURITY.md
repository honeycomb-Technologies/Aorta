# Security policy

## Audit status

Aorta is built with pre-alpha [Blood](https://blood-lang.org) (`v0.0.26`). Blood's standard library notes that its runtime cryptography and TLS stack are unaudited and not intended for production use. Aorta's own pure-Blood cryptographic packages (`pkg/crypto` and `pkg/pq`) have not undergone an independent cryptographic or side-channel security audit.

Do not rely on Aorta to secure high-value Cardano Mainnet funds.

## Cryptographic scope

Keep these three categories separate when describing or evaluating Aorta:

- **Active Cardano networks (`Mainnet`, `Preprod`, `Preview`).** Consensus and transactions use classical primitives in `pkg/crypto` only: Ed25519, Praos VRF-03, `Sum6KES`, `secp256k1`, `BLS12-381`, Blake2b, and SHA-256. These implementations are pure Blood and unaudited.
- **Proposed CIP-0206 Plutus V4 builtins (`pkg/pq/object.blood`, `pkg/pq/ml_dsa.blood`, `pkg/pq/slh_dsa.blood`).** [CIP-0206](https://github.com/cardano-foundation/CIPs/blob/master/CIP-0206/README.md) is `Status: Proposed` and not activated on Cardano. It defines `kind = 0x01` (public key) and `kind = 0x02` (signature) framing strictly for `0x0001` (`ML-DSA-44`), `0x0002` (`ML-DSA-65`), `0x0003` (`ML-DSA-87`), and `0x0004` (`SLH-DSA-SHA2-128s`). `verifyMlDsaSignature` (tag `106`) and `verifySlhDsaSignature` (tag `107`) are gated to Plutus V4 at major protocol version `13` and newer, which is inactive on current Cardano networks. Although `pkg/pq/pq_tests.blood` checks the CIP-0206 test vectors, the pure-Blood implementations remain unaudited.
- **Experimental `QuantumDingo` devnet prototypes (`pkg/pq/fn_dsa*.blood`, `pkg/pq/kes.blood`, `pkg/pq/lav.blood`).** Private-use identifiers `0xF000` through `0xFFFF` and `kind = 0x03` (`VrfProof`) are not part of CIP-0206 and are not active on Cardano `Mainnet`, `Preprod`, or `Preview`. `FN-DSA-512` (`0xF001`) is ported from [`pornin/go-fn-dsa` `v0.3.0`](https://github.com/pornin/go-fn-dsa/tree/v0.3.0/fndsa), a pre-release of draft FIPS 206 that NIST has not finalized, with no backward-compatibility guarantee and unaudited floating-point signing. `LaV-128-FS` (`0xF202`) is ported from [`blinklabs-io/gouroboros/internal/lav`](https://github.com/blinklabs-io/gouroboros/tree/30c41160dd48/internal/lav), a private and unstable internal Go package, with no standard and no published security proof. `HashedCompactSum6KesFnDsa512` (`0xF102`) and sibling `0xF1xx` and `0xF301` tags are ported from [`blinklabs-io/gouroboros/kes/sum_leaf.go`](https://github.com/blinklabs-io/gouroboros/blob/30c41160dd48/kes/sum_leaf.go) for devnet research only.

Nothing on Cardano is post-quantum at the protocol level today. Do not represent Aorta's experimental devnet builds as post-quantum security.

## Reporting a vulnerability

Report suspected security vulnerabilities privately through [GitHub Security Advisories](https://github.com/honeycomb-Technologies/Aorta/security/advisories). Do not open public issues for exploitable key-handling, consensus, or cryptographic defects.
