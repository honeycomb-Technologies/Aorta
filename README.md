# Aorta

Aorta is a Conway-first Cardano block-producing node written in [Blood](https://blood-lang.org). It compiles to a single native binary with no garbage collector, linear resource handles for sockets/files/keys, typed effects across every package boundary, and embedded SQLite chain indexing via [spatter](https://github.com/rvcas/spatter).

## Features

- **Conway PV 11 consensus and ledger**: Praos VRF leadership (`vrf03`), Sum6KES header signing and verification, operational certificate checks, multi-epoch stake snapshots (`Mark`/`Set`/`Go`), Conway `RUPD` reward settlement, Plutus V1/V2/V3 evaluation, and atomic rollback across epoch boundaries.
- **Ouroboros networking (NtN & NtC)**: Non-blocking multiplexed bearer (`KeepAlive`, `ChainSync`, `BlockFetch`, `TxSubmission2`, `PeerSharing`, `LocalChainSync`, `LocalTxSubmission`, `LocalStateQuery`, `LocalTxMonitor`).
- **Full-duplex NAT diffusion**: Outbound NtN connections negotiate `InitiatorAndResponder` (`initiator_only_diffusion_mode: false`) and serve `KeepAlive`, `ChainSync`, `BlockFetch`, and `TxSubmission` back over outbound sockets alongside inbound `--port` listening.
- **Dynamic PeerGovernor & RollBackward handling**: Deterministic `PeerGovernor` + `ConnManager` drive a bounded outbound worker pool with exponential backoff and SIGHUP topology refresh. Peer `RollBackward` messages are verified against the canonical chain and trigger re-intersection on divergence.
- **TxSubmission2 gossip relay**: Advertises locally submitted mempool transactions to peers and pulls relayed transactions into the local mempool.
- **Mithril v2 bootstrap + UTxO-HD disk backing**: Verifies certified Cardano Database v2 immutable chunks and ancillary ledger snapshots, hydrates sparse CRC-32C sorted base tables (`utxo_base`, `acct_base`, `drep_base`, `rew_base`) under `<database-path>/ledger/`, and replays post-snapshot deltas with bounded `volatile_envelopes` and `undo_stack` pruning.
- **Embedded SQLite indexer (`spatter`)**: Stores canonical blocks, transaction hashes, and rollback counters in `<database-path>/index.sqlite` using `spatter.sqlite.Table` schemas over Blood's pure-Blood `sql.sqlite` (`bsqlite`) WAL engine. Rewinds atomically on chain rollbacks.
- **Built-in web dashboard & telemetry**: Non-blocking, poll-multiplexed HTTP/1.1 server (zero head-of-line blocking, up to 32 concurrent connections) serving a stark black/blood-red/white mobile-responsive operator console at `/` and `/dashboard`, JSON telemetry at `/api/status`, Prometheus 0.0.4 at `/metrics`, and health probes at `/healthz` and `/readyz`.
- **Isolated KES signing**: Supports local `0o600` pool key files or remote Unix-socket signing via `aorta kes-agent` so KES secret keys stay out of the main node process.

## Workspace Layout

| Package | Role |
|---|---|
| `pkg/types` | Core identifiers (`SlotNo`, `BlockNo`, `EpochNo`, `Hash28`, `Hash32`, `PoolId`, `Point`, `Tip`, `MuxHeader`, `Coin`). |
| `pkg/crypto` | Pure-Blood Blake2b/SHA-256/`volatile_zero` plus narrow C FFI wrappers (32 symbols) for `libsodium` (Ed25519), `vrf03` Praos VRF, `libsecp256k1`, and `libblst` (BLS12-381). |
| `pkg/codec` | Pure CBOR and MemPack decoders/encoders for Conway headers, blocks, transactions, certificates, and UTxOs. |
| `pkg/ouroboros` | Pure mux framing (`MuxSegmenter`/`MuxDemuxer`) and NtN/NtC mini-protocol state machines. |
| `pkg/consensus` | Praos parameters, chain selection, header validation, epoch nonce evolution, and VRF leader math. |
| `pkg/storage` | ImmutableDB, VolatileDB, WAL LedgerDB, CRC-32C `SortedBaseWriter`/`SortedBaseReader`, and `ChainDb`. |
| `pkg/plutus` | Untyped Plutus Core (UPLC) CEK evaluator with cost models and builtin crypto. |
| `pkg/ledger` | Conway ledger transition rules, UTxO-HD disk-backed mode, governance, rewards, and atomic rollback. |
| `pkg/keys` | Text-envelope key parsing, permission checks (`0o600`), operational certs, and `kes-agent` wire protocol. |
| `pkg/net` | Non-blocking `MuxBearer` (including full-duplex helpers), session drivers, `TopologyConfig`, `ConnManager`, and `PeerGovernor`. |
| `pkg/mempool` | Fair, fee-aware Conway transaction mempool with disk-overlay prefill and rollback re-insertion. |
| `pkg/forger` | Slot schedule check, block body assembly, VRF/KES signing, and self-validation. |
| `pkg/mithril` | Mithril v2 aggregator client, certificate chain verification, chunk import, and UTxO-HD snapshot hydration. |
| `app/aorta` | Root composition binary, CLI, actor runtime, `spatter` SQLite indexer, observability, HTTP server, and embedded dashboard. |

## Prerequisites

- Blood toolchain `v0.0.21`
- `clang`, `lld`, `libsodium-dev`, `libsecp256k1-dev`
- `supranational/blst` `v0.3.17` installed to `/usr/local/lib/libblst.a` and `/usr/local/include/`

On Debian/Ubuntu, run the repository bootstrap script:

```sh
bash .agents/setup
```

SQLite indexing uses Blood's pure-Blood `sql.sqlite` (`bsqlite`) driver and requires no external `libsqlite3` library.

## Build, Check, Lint, and Test

```sh
blood check --all-errors
blood lint pkg/types pkg/crypto pkg/codec pkg/ouroboros pkg/consensus pkg/storage pkg/uplc pkg/plutus pkg/ledger pkg/keys pkg/net pkg/mempool pkg/forger pkg/mithril app/aorta
BLOOD_NO_VERDICT_CACHE=1 blood test
blood build aorta.main --release -o ./aorta
./aorta --version
```

## Running on Cardano Preview

Keep all runtime state, keys, databases, and sockets inside a gitignored directory (such as `.local-preview/`).

### 1. Bootstrap from Mithril

```sh
./aorta mithril bootstrap \
  --database-path .local-preview/db \
  --aggregator-url https://aggregator.pre-release-preview.api.mithril.network/aggregator \
  --network preview \
  --utxo-tables
```

### 2. Run as a Relay

```sh
./aorta run \
  --config .local-preview/cfg/config.json \
  --topology .local-preview/cfg/topology.json \
  --database-path .local-preview/db \
  --socket-path .local-preview/node.socket \
  --port 0 \
  --metrics-addr 127.0.0.1:9120 \
  --validate-db \
  --log-level info \
  --log-format json
```

### 3. Run as a Block Producer

Supply pool credentials with `0o600` file permissions (either direct local key files or via a separate `aorta kes-agent` Unix socket):

```sh
./aorta run \
  --config .local-preview/cfg/config.json \
  --topology .local-preview/cfg/topology.json \
  --database-path .local-preview/db \
  --socket-path .local-preview/node.socket \
  --port 3001 \
  --shelley-kes-key .local-preview/keys/kes.skey \
  --shelley-vrf-key .local-preview/keys/vrf.skey \
  --shelley-operational-certificate .local-preview/keys/node.cert \
  --metrics-addr 127.0.0.1:9120 \
  --validate-db \
  --log-level info \
  --log-format json
```

For isolated KES signing, start `aorta kes-agent` with `--socket-path`, `--shelley-kes-key`, `--shelley-operational-certificate`, optional `--pool-cold-vkey`, and optional `--allowed-uid` (plus `--log-level` / `--log-format`), then pass `--kes-agent-socket` and `--pool-cold-vkey` to `aorta run` instead of `--shelley-kes-key`.

Send `SIGHUP` to reload credentials and `topology.json` atomically without restarting the node.

To minimize steady-state glibc `brk` heap retention after startup replay of large UTxO-HD epoch crossings (observed dropping Preview VmRSS from ~1.82 GiB to ~980 MiB), set:

```sh
MALLOC_ARENA_MAX=2 MALLOC_MMAP_THRESHOLD_=16384 MALLOC_TRIM_THRESHOLD_=0 ./aorta run ...
```

## Telemetry Endpoints

When `--metrics-addr` is set (for example `127.0.0.1:9120`):

- `GET /` and `GET /dashboard` — live zero-dependency operator dashboard (black, blood-red, and white theme with mobile-responsive layout, live ECG heartbeat, radial epoch ring, CPU/VmRSS sparklines, SQLite index counts, PeerGovernor stats, forging/KES health, and recent adopted blocks).
- `GET /api/status` — JSON snapshot of tip, epoch, UTxO-HD counts, Conway economics, peers/duplex/PeerGovernor, TxSubmission2 gossip counters, SQLite index counts, forging/KES state, `/proc/self` resource telemetry, and the last 16 adopted blocks.
- `GET /metrics` — Prometheus 0.0.4 text format (`cardano_node_metrics_*` and `aorta_*`).
- `GET /healthz` and `GET /readyz` — JSON liveness and readiness probes.

## CLI Subcommands

- `aorta run` — run the node (relay or block producer)
- `aorta probe-peer` — run an NtN handshake and fetch header tips from a remote peer
- `aorta query` — query a running node over its NtC Unix socket (`tip`, `era`, `epoch`, `utxo-count`, etc.)
- `aorta kes-agent` — run the isolated Unix-socket KES signing daemon
- `aorta devnet-init` — generate a self-contained local multi-pool Conway devnet
- `aorta mithril` — inspect and bootstrap from Mithril v2 snapshots
- `aorta version` / `aorta help`
