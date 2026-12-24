# Upstream Attribution

`pkg/uplc` is vendored from `rvcas/nash` (`packages/uplc`, MIT License):
- Repository: https://github.com/rvcas/nash
- Upstream commit: `ee1bce0d26da2dc531ee6a0f379383506e895aab`
- License: [LICENSE](LICENSE) (MIT, Copyright (c) 2026 Lucas Rosa)

## Aorta Consensus Adaptations

1. **Native cryptography (`aorta_crypto`)**: Replaced pure-Blood `bls12_381.blood`, `bls12_381_consts.blood`, and `secp256k1.blood` with `NativeCrypto: Crypto needs { aorta_crypto.Sodium, aorta_crypto.Secp256k1, aorta_crypto.Bls12381 }` backed by `libsodium`, `libsecp256k1`, and `libblst.a`. `BlsG1`, `BlsG2`, and `BlsMlResult` wrap `aorta_crypto.Bls12381{G1,G2,MlResult}` directly with zero Montgomery conversion overhead.
2. **Dynamic consensus cost models (`budget.blood`, `builtins.blood`, `vm.blood`)**: Replaced hardcoded mainnet V3 constants with dynamic `CostModel` evaluation (`CostFun`, `BuiltinCost`, `MachineCosts`, `BuiltinSemanticsVariant{A,B,C,D,E}`) supporting on-chain `[i64]` `ProtocolParams` vectors (`166..350` parameters) across Plutus V1/V2/V3 through Conway PV 11.0, including PV11 `TextCostedByByteLength`, exact `ExMemory` slots (`ValueMaxDepth`, `ValueTotalSize`, `DataNodeCount`, `NumBytesCostedAsNumWords`, `IntegerCostedLiterally`), builtin protocol/version gating, CIP-0158 PV11 constant/`Data` `case` gating, MSM scalar range check (`|s| < 2^4095`), and non-negative remaining budget clamping on `.OutOfBudget`.
