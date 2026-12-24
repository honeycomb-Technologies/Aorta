# Upstream Attribution

`pkg/uplc` is vendored from `rvcas/nash` (`packages/uplc`, MIT License):
- Repository: https://github.com/rvcas/nash
- Upstream commits: `7706e71ca6da507c1b99ddd40b16f8029436f73b` (`main` `packages/uplc`) and `977e927` (`rvcas/nash#3`, `fix/uplc-consensus-bounds`, merged in `e18f5dc0739e11b5721b1d7ad9d0e9ed1b7b3248`)
- License: [LICENSE](LICENSE) (MIT, Copyright (c) 2026 Lucas Rosa)

## Aorta Consensus Adaptations

1. **Native cryptography (`aorta_crypto`)**: Replaced pure-Blood `bls12_381.blood`, `bls12_381_consts.blood`, and `secp256k1.blood` with `NativeCrypto: Crypto needs { aorta_crypto.Sodium, aorta_crypto.Secp256k1, aorta_crypto.Bls12381 }` backed by `libsodium`, `libsecp256k1`, and `libblst.a`. `BlsG1`, `BlsG2`, and `BlsMlResult` wrap `aorta_crypto.Bls12381{G1,G2,MlResult}` directly with zero Montgomery conversion overhead. `text.blood` calls `Crypto.bls_g{1,2}_{uncompress,compress}` so no pure-Blood curve files are retained.
2. **Cardano Flat wire tags for BLS12-381 (`types.blood`, `cost_params.blood`, `budget.blood`, `builtins.blood`)**: Remapped tags `58/59/60` and `65/66/67` from Haskell constructor order to `IntersectMBO/plutus` `instance Flat DefaultFun` wire order (`compress = 58/65`, `uncompress = 59/66`, `hashToGroup = 60/67`) across dispatch, default cost table entries, and all three ledger descriptor tables.
3. **Budget tracking & clamping (`vm.blood`, `builtins.blood`)**: Added `run_ir_tracked` (`rem_out` + `errdefer`) with non-negative remaining budget clamping on errors, negative dynamic builtin cost clamping to `0` (overflow-safe `cpu_rem`/`mem_rem` check), and `step_case` gating constant casing on `PROTO_VAN_ROSSEM` (`V4`/PV11+) while gating `Data` casing (`caseBuiltinData`: `Data.Constr` only) on `UPLC >= 1.2.0` and `PROTO_DIJKSTRA` (PV12+).
4. **Private descriptor tables (`cost_params.blood`)**: Marked `ledger_param_descriptors_v{1,2,3}` `priv` to keep the package surface clean and satisfy `blood lint`.
