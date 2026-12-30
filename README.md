# Aorta

Aorta is a Cardano node, block producer, and query server written in [Blood](https://blood-lang.org). It compiles to one native binary with no garbage collector, linear handles for sockets, files, and keys, and typed capability grants across 21 workspace packages. Dynamic linkage uses only `libc` and `libm`.

Inside the binary you get Praos VRF and KES consensus, Genesis `.Origin` sync from Byron through Conway with experimental pre-activation Dijkstra support, Mithril UTxO-HD snapshot bootstrap, full-duplex NtN and NtC networking with `PeerGovernor` and `TxSubmission2`, Plutus V1, V2, and V3 evaluation through [Nash](https://github.com/rvcas/nash) (`pkg/uplc`), embedded SQLite chain indexing through [Spatter](https://github.com/rvcas/spatter) over Blood's pure-Blood `bsqlite` WAL engine, Aorta Query & Index APIs, out-of-process KES isolation, a background Mithril SPO signer, and a built-in web dashboard.

All cryptography is pure Blood with zero C crypto libraries. Active Cardano networks (`Mainnet`, `Preprod`, and `Preview`) use classical primitives only: Ed25519, Praos VRF-03, `Sum6KES`, `secp256k1`, `BLS12-381`, Blake2b, and SHA-256. Proposed, unactivated CIP-0206 Plutus V4 verification builtins and experimental `QuantumDingo` devnet research prototypes live separately in `pkg/pq` and are not active on Cardano `Mainnet`, `Preprod`, or `Preview`.

## Status and security notice

- **Unaudited software and cryptography.** Aorta compiles with pre-alpha Blood (`v0.0.26`), whose runtime and TLS stack are unaudited. The pure-Blood cryptographic packages (`pkg/crypto` and `pkg/pq`) are independent implementations that have not received an independent cryptographic or side-channel security audit. Do not rely on Aorta to secure high-value Mainnet funds.
- **No post-quantum protocol status on Cardano.** Nothing on Cardano is post-quantum at the protocol level today. Do not describe Aorta or its devnet builds as post-quantum Cardano.
- **Separate standards work from devnet experiments.** `pkg/pq` holds two distinct groups of code. One group wires unactivated CIP-0206 Plutus V4 verification builtins for NIST-finalized FIPS 204 (`ML-DSA`) and FIPS 205 (`SLH-DSA`). The other group implements experimental `QuantumDingo` devnet consensus prototypes using pre-release `FN-DSA-512` (draft FIPS 206, not finalized by NIST) and unstandardized `LaV-128-FS` (from `blinklabs-io/gouroboros/internal/lav`, with no standard and no published security proof).

See [SECURITY.md](SECURITY.md) for scope details and vulnerability reporting.

## Install from release

Download the latest Linux x86_64 archive and checksum file from [GitHub Releases](https://github.com/honeycomb-Technologies/Aorta/releases), verify the SHA-256 hash, and extract `aorta`.

```sh
ver=v0.2.21
pkg="aorta-${ver}-linux-x86_64"
base="https://github.com/honeycomb-Technologies/Aorta/releases/download/${ver}"
curl -fsSL "${base}/${pkg}.tar.gz" -o "${pkg}.tar.gz"
curl -fsSL "${base}/${pkg}.tar.gz.sha256" -o "${pkg}.tar.gz.sha256"
sha256sum -c "${pkg}.tar.gz.sha256"
tar -xzf "${pkg}.tar.gz"
install -m 0755 "${pkg}/aorta" ./aorta
./aorta --version
```

The Linux release workflow publishes `aorta-<tag>-linux-x86_64.tar.gz` and `aorta-<tag>-linux-x86_64.tar.gz.sha256`. Build the ARM64 Android APK (`android/AortaNode.apk`) locally with `bash android/build-apk.sh`.

## Build from source

You need Blood `v0.0.26`, `clang`, and `lld`. On Debian or Ubuntu, `bash .agents/setup` installs the toolchain and fetches the locked Blood dependencies.

```sh
bash .agents/setup
python3 .agents/comments.py --check
blood check --all-errors
blood lint \
	pkg/types pkg/crypto pkg/pq pkg/codec pkg/ouroboros pkg/consensus \
	pkg/storage pkg/uplc pkg/plutus pkg/ledger pkg/keys pkg/net \
	pkg/mempool pkg/forger pkg/mithril pkg/query pkg/api_minibf \
	pkg/api_minikupo pkg/api_utxorpc pkg/api_trp app/aorta
BLOOD_NO_VERDICT_CACHE=1 BLOOD_TEST_ALL_REACHING=1 blood test
blood build aorta.main --release -o ./aorta
./aorta --version
ldd ./aorta
```

`ldd ./aorta` prints only `linux-vdso.so.1`, `libm.so.6`, `libc.so.6`, and `/lib64/ld-linux-x86-64.so.2`.

## Run a Mithril-bootstrapped relay

Start a relay on Preview, Preprod, or Mainnet with one command. Aorta downloads the official config, topology, and genesis files into `--state-dir` (default `.aorta-<network>`), verifies the pinned genesis hashes, bootstraps the latest verified Mithril snapshot and UTxO-HD tables on first boot, and starts syncing. Restarts skip snapshot bootstrap once the database already holds a chain or snapshot.

```sh
./aorta run --network preview --port 0 --metrics-addr 127.0.0.1:9120
./aorta run --network preprod --port 0 --metrics-addr 127.0.0.1:9121
./aorta run --network mainnet --port 0 --metrics-addr 127.0.0.1:9122
```

Use `--state-dir <DIR>` to store files under a custom path. For explicit configuration files, pass `--config`, `--topology`, `--database-path`, and `--socket-path`.

```sh
./aorta run \
	--config .local-mainnet/cfg/config.json \
	--topology .local-mainnet/cfg/topology.json \
	--database-path .local-mainnet/db \
	--socket-path .local-mainnet/node.socket \
	--host-addr 127.0.0.1 \
	--port 3003 \
	--metrics-addr 127.0.0.1:9122 \
	--validate-db \
	--log-level info \
	--log-format json
```

Common relay flags:

- `--host-addr <IP>` sets the NtN TCP listen address (default `127.0.0.1`).
- `--port <PORT>` sets the NtN TCP listen port (default `3001`, `0` disables listening).
- `--log-level <debug|info|warn|error>` sets log verbosity (default `info`).
- `--log-format <json|text>` sets log output format (default `json`).
- `--validate-db` verifies ImmutableDB, VolatileDB, and LedgerDB integrity at startup.
- `--no-client-id-signal` emits CIP-0203 opt-out minor version `255` instead of `33`.
- `--max-slots <N>` stops cleanly after processing `N` slots.
- `--slot-length-ms <MS>` overrides the genesis slot length for devnets or testing.
- `--system-start-now` anchors genesis `systemStart` to the current wall clock.

## Sync from Genesis Origin

Disable first-boot Mithril bootstrap with `--no-mithril-bootstrap` and retain full chain history with `--history-mode full` to validate from Byron block `0` through Conway and Dijkstra.

```sh
./aorta run \
	--network mainnet \
	--state-dir .local-mainnet-origin \
	--port 3005 \
	--metrics-addr 127.0.0.1:9124 \
	--no-mithril-bootstrap \
	--history-mode full
```

Explicit path form:

```sh
./aorta run \
	--config .local-mainnet-origin/cfg/config.json \
	--topology .local-mainnet-origin/cfg/topology.json \
	--database-path .local-mainnet-origin/db \
	--socket-path .local-mainnet-origin/node.sock \
	--host-addr 127.0.0.1 \
	--port 3005 \
	--metrics-addr 127.0.0.1:9124 \
	--no-mithril-bootstrap \
	--history-mode full \
	--log-level info \
	--log-format json
```

History and index options:

- `--history-mode <none|rolling|rolling:SLOTS|full>` selects history retention. Block producers default to `none`.
- `--history-rolling-slots <N>` sets the rolling retention window when `--history-mode rolling` is used.
- `--sqlite-index-expanded` enables expanded SQLite tables (`utxos`, `native_assets`, `scripts`, and `datums`).

## Run Aorta Query & Index APIs

Relay nodes serve four built-in Cardano query APIs directly from pure Blood: Blockfrost-compatible REST (`MiniBF`), Kupo-compatible UTxO indexer (`MiniKupo`), UTxO RPC `v1beta`, and Tx3 `TRP`. Block producers reject these flags by design to keep producer exposure isolated. When `--history-mode full` or `rolling` is active on a relay, expanded and historical archive indexing turn on automatically.

```sh
./aorta run \
	--network mainnet \
	--state-dir .local-mainnet-origin \
	--port 3005 \
	--metrics-addr 127.0.0.1:9124 \
	--minibf-addr 127.0.0.1:9125 \
	--minikupo-addr 127.0.0.1:9126 \
	--utxorpc-addr 127.0.0.1:9127 \
	--trp-addr 127.0.0.1:9128 \
	--no-mithril-bootstrap \
	--history-mode full
```

- `--minibf-addr <IP:PORT>` serves the Blockfrost-compatible MiniBF HTTP API.
- `--minikupo-addr <IP:PORT>` serves the Kupo-compatible MiniKupo HTTP API.
- `--utxorpc-addr <IP:PORT>` serves UTxO RPC `v1beta` over gRPC and gRPC-Web.
- `--trp-addr <IP:PORT>` serves Tx3 TRP JSON-RPC over HTTP.

## Run a block producer and KES agent

Generate pool credentials (`0o600` permissions) or rotate an existing KES key and operational certificate:

```sh
./aorta pool-keygen \
	--keys-dir .local-preview/keys \
	--network preview \
	--socket-path .local-preview/node.socket \
	--bls-key
```

Add `--rotate-kes` to rotate the KES key and increment the operational certificate counter. Pass `--kes-period <N>` and `--opcert-seq <N>` instead of `--socket-path` when signing offline.

Run with local credential files:

```sh
./aorta run \
	--config .local-preview/cfg/config.json \
	--topology .local-preview/cfg/topology.json \
	--database-path .local-preview/db \
	--socket-path .local-preview/node.socket \
	--host-addr 0.0.0.0 \
	--port 3001 \
	--shelley-vrf-key .local-preview/keys/vrf.skey \
	--shelley-kes-key .local-preview/keys/kes.skey \
	--shelley-operational-certificate .local-preview/keys/node.cert \
	--bls-signing-key .local-preview/keys/bls.skey \
	--metrics-addr 127.0.0.1:9120 \
	--validate-db
```

To keep the KES signing key outside the main node process, start `aorta kes-agent` first and pass `--kes-agent-socket` and `--pool-cold-vkey` to `aorta run`:

```sh
./aorta kes-agent \
	--socket-path .local-preview/kes-agent.socket \
	--shelley-kes-key .local-preview/keys/kes.skey \
	--shelley-operational-certificate .local-preview/keys/node.cert \
	--pool-cold-vkey .local-preview/keys/cold.vkey

./aorta kes-agent --socket-path .local-preview/kes-agent.socket --status

./aorta run \
	--config .local-preview/cfg/config.json \
	--topology .local-preview/cfg/topology.json \
	--database-path .local-preview/db \
	--socket-path .local-preview/node.socket \
	--host-addr 0.0.0.0 \
	--port 3001 \
	--kes-agent-socket .local-preview/kes-agent.socket \
	--pool-cold-vkey .local-preview/keys/cold.vkey \
	--bls-signing-key .local-preview/keys/bls.skey \
	--shelley-vrf-key .local-preview/keys/vrf.skey \
	--shelley-operational-certificate .local-preview/keys/node.cert \
	--metrics-addr 127.0.0.1:9120 \
	--validate-db
```

Register a pool on-chain over the NtC Unix socket (`--dry-run` builds the transaction without submitting it, and `--out-tx <FILE>` writes the signed CBOR transaction to disk):

```sh
./aorta register-pool \
	--socket-path .local-preview/node.socket \
	--keys-dir .local-preview/keys \
	--pledge 100000000 \
	--cost 170000000 \
	--margin-num 1 \
	--margin-den 100 \
	--relay-dns relay.example.com \
	--relay-port 3001 \
	--metadata-url https://example.com/pool.json \
	--metadata-hash <HEX> \
	--bls-key
```

When block-producer credentials are loaded on a verified public network, Aorta runs a background Mithril SPO signer that registers STM keys and signs epochs. Pass `--no-mithril-signer` to disable it, `--mithril-signer-aggregator-url <URL>` to target another aggregator, or `--mithril-signer-interval-ms <MS>` to adjust polling (default `60000`, minimum `100`). Send `SIGHUP` to reload keys and `topology.json` without restarting.

## Experimental research cryptography and QuantumDingo devnet

> **Warning.** Nothing on Cardano is post-quantum at the protocol level yet, and none of the schemes in `pkg/pq/` are active on Cardano `Mainnet`, `Preprod`, or `Preview`. Combining a pre-release signature scheme (`FN-DSA-512`) with an experimental VRF (`LaV-128-FS`) that lacks a published security proof produces a devnet research build, not post-quantum security. Every pure-Blood implementation in `pkg/pq/` is unaudited, including constant-time execution and floating-point side-channel behavior.

Aorta separates proposed CIP-0206 Plutus V4 verification builtins from experimental `QuantumDingo` (network magic `165`) devnet consensus prototypes inside `pkg/pq/`.

### Proposed CIP-0206 Plutus V4 builtins (unactivated, unaudited)

[CIP-0206](https://github.com/cardano-foundation/CIPs/blob/master/CIP-0206/README.md) (`Status: Proposed`, not yet activated on Cardano) defines versioned framing `0x01 || alg_id_u16 || kind_u8 || body` strictly for `kind = 0x01` (public key) and `kind = 0x02` (signature) across four NIST-finalized identifiers:

- `0x0001` FIPS 204 `ML-DSA-44`
- `0x0002` FIPS 204 `ML-DSA-65`
- `0x0003` FIPS 204 `ML-DSA-87`
- `0x0004` FIPS 205 `SLH-DSA-SHA2-128s`

`pkg/pq/object.blood`, `pkg/pq/ml_dsa.blood`, and `pkg/pq/slh_dsa.blood` implement these schemes and framing checks. `pkg/uplc/src/builtins.blood` and `pkg/plutus/cek.blood` wire `verifyMlDsaSignature` (built-in tag `106`) and `verifySlhDsaSignature` (built-in tag `107`), gated to Plutus V4 at major protocol version `13` and newer, which is inactive on current Cardano networks. `pkg/pq/pq_tests.blood` checks the CIP-0206 test vectors; the pure-Blood implementation has not received an independent security audit.

### Experimental QuantumDingo devnet consensus prototypes (pre-standard, unstandardized, research only)

Identifiers in `0xF000` through `0xFFFF` and `kind = 0x03` (`VrfProof`) are private-use extensions for `QuantumDingo` (magic `165`) devnet interoperability. They are **not** part of CIP-0206.

- `FN-DSA-512` (`0xF001`, `pkg/pq/fn_dsa.blood`, `pkg/pq/fn_dsa_kgen.blood`, `pkg/pq/fn_dsa_sign.blood`) is ported from [`pornin/go-fn-dsa` `v0.3.0`](https://github.com/pornin/go-fn-dsa/tree/v0.3.0/fndsa), a pre-release implementation of draft FIPS 206 that NIST has not finalized and that does not guarantee backward compatibility or wire stability. Signing uses floating-point arithmetic and has not been side-channel audited.
- `LaV-128-FS` VRF (`0xF202`, `pkg/pq/lav.blood`) is ported from [`blinklabs-io/gouroboros/internal/lav`](https://github.com/blinklabs-io/gouroboros/tree/30c41160dd48/internal/lav), a private and unstable internal Go package, with **no standard** and **no published security proof**. It runs with secret rank `40`, public rank `48`, CRT and NTT arithmetic, 6,144-byte public keys, and 128-byte VRF outputs solely for experimental devnet leader election research.
- `HashedCompactSum6KesFnDsa512` (`0xF102`, `pkg/pq/kes.blood`) and private-use tags `Sum6KesFnDsa512` (`0xF101`), `Sum6KesMlDsa44` (`0xF103`), `HashedCompactSum6KesMlDsa44` (`0xF104`), and `FnDsa512VoteList` (`0xF301`) are ported from [`blinklabs-io/gouroboros/kes/sum_leaf.go`](https://github.com/blinklabs-io/gouroboros/blob/30c41160dd48/kes/sum_leaf.go) for experimental `QuantumDingo` devnet block signing and Leios vote framing. They are neither standardized nor audited. `HashedCompactSum6KesFnDsa512` uses 64 periods with a 608-byte linear secret key that volatile-zeroes on evolution and wipe, a 32-byte Merkle root verification key, and 1,755-byte signatures.

### Experimental devnet consensus, ledger, forging, and API wiring

- `pkg/codec/pq_header.blood` and `pkg/codec/genesis.blood` decode and encode experimental `PqDijkstra` devnet blocks (`PqEraBlock`), `PqVrfCert`, `PqOperationalCert` (direct cold signatures and stateful `opcertReuse` cold-key introduction), `pq_vkey_witnesses`, and Shelley `pqCrypto` genesis parameters (`vrfParamsSeed`, `leiosVotes`, `kes`, `opcertReuse`).
- `pkg/consensus/header_verify.blood` verifies experimental `PqDijkstra` devnet headers (`validate_pq_header`), enforcing `opcertReuse` state via `introduced_opcerts`.
- `pkg/ledger/apply.blood`, `pkg/ledger/state.blood`, and `pkg/ledger/tx_validate.blood` seed `LaV-128-FS` public parameters from devnet genesis, apply `PqDijkstra` blocks (`apply_pq_dijkstra_block`), and validate `pq_vkey_witnesses` against Blake2b-224 hashes of versioned public-key objects.
- `pkg/forger/forge.blood` mints experimental `PqDijkstra` devnet blocks (`forge_pq_block_from_context_local`), and `pkg/query/`, `pkg/api_minibf/`, and `pkg/api_utxorpc/` project `PqDijkstra` blocks across NtC queries, MiniBF HTTP endpoints, and UTxO RPC `v1beta`.

### Run experimental QuantumDingo devnet commands

`pq-wallet-keygen` generates unaudited `ML-DSA-44` devnet wallet keys and accepts `--network <quantum-dingo|preview|preprod|mainnet>` or `--magic <U32>` with optional `--network-id <0|1>`. `pq-pool-keygen` generates unaudited pre-standard `FN-DSA-512`, `HashedCompactSum6`, and unstandardized `LaV-128-FS` devnet pool keys (not usable on `Mainnet`, `Preprod`, or `Preview`) and accepts `--vrf-params-seed <64-HEX>`, either `--kes-period <N>` or `--socket-path <PATH>`, and optional `--magic <U32>` (default `165`), `--slots-per-kes-period <N>` (default `129600`), and `--timeout-ms <MS>`.

```sh
./aorta pq-wallet-keygen --keys-dir .local-quantum-dingo/wallet --network quantum-dingo

./aorta pq-pool-keygen \
	--out-dir .local-quantum-dingo/keys \
	--vrf-params-seed <HEX> \
	--socket-path .local-quantum-dingo/node.socket \
	--magic 165

./aorta register-pool \
	--socket-path .local-quantum-dingo/node.socket \
	--keys-dir .local-quantum-dingo/keys \
	--magic 165 \
	--pq

./aorta run \
	--config .local-quantum-dingo/config/config.json \
	--topology .local-quantum-dingo/config/topology-public.json \
	--database-path .local-quantum-dingo/db \
	--socket-path .local-quantum-dingo/node.socket \
	--host-addr 0.0.0.0 \
	--port 3004 \
	--metrics-addr 127.0.0.1:9123 \
	--shelley-vrf-key .local-quantum-dingo/keys/vrf.skey \
	--shelley-kes-key .local-quantum-dingo/keys/kes.skey \
	--shelley-operational-certificate .local-quantum-dingo/keys/node.cert
```

Use `upgrade-config` to migrate a node configuration directory to Dijkstra:

```sh
./aorta upgrade-config \
	--config-dir .local-preview/cfg \
	--dijkstra-genesis .local-preview/cfg/dijkstra-genesis.json \
	--target-version 5
```

## Mithril, query, and utility commands

### Mithril snapshots

```sh
./aorta mithril list --network preview --limit 5
./aorta mithril verify --network preprod --snapshot latest --verify-digests
./aorta mithril bootstrap --network mainnet --database-path .local-mainnet/db --utxo-tables
```

Useful `mithril bootstrap` and `run --mithril-bootstrap` flags include `--aggregator-url <URL>`, `--genesis-vkey <HEX>`, `--genesis-vkey-file <FILE>`, `--ancillary-vkey <HEX>`, `--ancillary-vkey-file <FILE>`, `--no-ancillary`, `--no-utxo-tables`, `--recent-chunks <N>`, `--from-chunk <A> --to-chunk <B>`, and `--no-import-chaindb`. On `aorta run`, prefix those flags with `--mithril-` (for example `--mithril-recent-chunks 3`).

### NtC queries

Run local state queries and transaction submission over `--socket-path`:

```sh
./aorta query --socket-path .local-mainnet/node.socket tip
./aorta query --socket-path .local-mainnet/node.socket era
./aorta query --socket-path .local-mainnet/node.socket epoch
./aorta query --socket-path .local-mainnet/node.socket utxo-count
./aorta query --socket-path .local-mainnet/node.socket mempool
./aorta query --socket-path .local-mainnet/node.socket pparams
./aorta query --socket-path .local-mainnet/node.socket utxos <ADDR>
./aorta query --socket-path .local-mainnet/node.socket pool <ID>
./aorta query --socket-path .local-mainnet/node.socket pool-state --pool-id <ID> --delegators
./aorta query --socket-path .local-mainnet/node.socket leios-committee
./aorta query --socket-path .local-mainnet/node.socket account <STAKE>
./aorta query --socket-path .local-mainnet/node.socket schedule --epoch <N>
./aorta query --socket-path .local-mainnet/node.socket block <HEIGHT|HASH>
./aorta query --socket-path .local-mainnet/node.socket tx <HASH>
./aorta query --socket-path .local-mainnet/node.socket submit-tx <FILE>
```

### Peer probes, devnets, and benchmarks

```sh
./aorta probe-peer --host 127.0.0.1 --port 3001 --magic 2 --headers 10 --fetch-tip
./aorta devnet-init --out-dir .local-devnet --pools 2 --magic 42 --slot-length-ms 1000 --epoch-length 20
./aorta bench-leios --repeat 7 --txs 3000 --votes 600 --committee 900 --plutus-steps 200000000000
./aorta version
./aorta help
```

## Dashboard, metrics, and health endpoints

When `--metrics-addr` is set, Aorta serves:

- `/` and `/dashboard` for the live operator dashboard.
- `/api/status` for JSON node, peer, storage, sync, forge, and process telemetry.
- `/metrics` for Prometheus scraping.
- `/healthz` for liveness (`200` when the process is running).
- `/readyz` for readiness (`200` when synced, `503` while syncing).

## Android app

`android/` packages Aorta as an ARM64 Android APK (`org.aorta.node`) supporting Preview, Preprod, and Mainnet with `5G Burst` (default), `Eco`, `Balanced`, and `Performance` power profiles.

```sh
adb install -r android/AortaNode.apk
bash android/build-apk.sh
python3 android/preview_here.py --port 19180
```

Power profile and burst flags on `aorta run` control mobile CPU, wakeup, and peer budgets:

- `--power-profile <performance|balanced|eco>` sets wakeup intervals and peer limits (default `performance`).
- `--burst-sync` catches up to tip, writes an optional offline snapshot, and exits cleanly.
- `--burst-snapshot-dir <DIR>` writes static `dashboard.html` and `status.json` snapshots for offline viewing.
- `--burst-timeout-secs <SECS>` bounds `--burst-sync` runtime before clean shutdown (default `180`).

See [android/README.md](android/README.md) for power profile behavior, NDK build details, and the local phone-frame preview server.
