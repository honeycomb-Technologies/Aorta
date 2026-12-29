# Aorta

Aorta is a lightweight Cardano node and block producer written in [Blood](https://blood-lang.org). It compiles to a single native binary with no garbage collector, linear handles for sockets, files, and keys, and typed effects across 15 workspace packages (including `pkg/uplc`). On live Preview it runs in about 25 to 36 MiB of RAM.

Aorta targets Conway because Conway is the live Cardano era. Mithril snapshots let a node verify and jump straight to the current tip with UTxO-HD disk tables instead of replaying history back to 2017. Inside the binary you get Praos VRF/KES consensus, full-duplex NtN and NtC networking with PeerGovernor and TxSubmission2 gossip, smart contract evaluation through [Nash](https://github.com/rvcas/nash) (`pkg/uplc`) with dynamic protocol cost models, embedded SQLite chain indexing through [Spatter](https://github.com/rvcas/spatter) over Blood's pure-Blood `bsqlite` WAL engine, and a built-in web dashboard.

Blake2b, SHA-256, and memory zeroing live in pure Blood. `pkg/crypto` keeps a narrow 32-symbol C FFI boundary for `libsodium` (Ed25519), `vrf03` (Praos VRF), `libsecp256k1`, and `libblst` (BLS12-381). SQLite needs no `libsqlite3`.

## Setup and build

You need Blood `v0.0.21`, `clang`, `lld`, `libsodium-dev`, `libsecp256k1-dev`, and `supranational/blst` `v0.3.17` installed under `/usr/local`. On Debian or Ubuntu, `bash .agents/setup` installs the dependencies.

```sh
blood check --all-errors
blood lint pkg/types pkg/crypto pkg/codec pkg/ouroboros pkg/consensus pkg/storage pkg/uplc pkg/plutus pkg/ledger pkg/keys pkg/net pkg/mempool pkg/forger pkg/mithril app/aorta
BLOOD_NO_VERDICT_CACHE=1 blood test
blood build aorta.main --release -o ./aorta
./aorta --version
```

## Running on Preview

Start a relay with one command. Aorta fetches the official config, topology, and genesis files into `.aorta-preview/`, verifies the pinned genesis hashes, bootstraps the latest verified Mithril snapshot and UTxO-HD tables on first boot, and starts syncing. Restarts skip network bootstrap when the database already holds a chain or snapshot.

```sh
./aorta run --network preview --port 0 --metrics-addr 127.0.0.1:9120
```

Use `--state-dir <DIR>` to choose a different state directory. Preprod and Mainnet work the same way with `--network preprod` or `--network mainnet`. Pass `--no-mithril-bootstrap` to disable automatic first-boot snapshot bootstrap.

For explicit paths, keep runtime state, keys, databases, and sockets inside a gitignored directory like `.local-preview/` and pass `--config`, `--topology`, `--database-path`, and `--socket-path`.

To run as a block producer, set `--port 3001` and pass `0o600` pool credentials with `--shelley-kes-key`, `--shelley-vrf-key`, and `--shelley-operational-certificate`. To keep the KES signing key out of the main node process, start `aorta kes-agent` on a Unix socket and pass `--kes-agent-socket` and `--pool-cold-vkey` to `aorta run` instead of `--shelley-kes-key`. When block-producer credentials are loaded on a verified public network, Aorta automatically registers STM keys and signs Mithril epochs in the background. Pass `--no-mithril-signer` to turn that off or `--mithril-signer-aggregator-url` to target a different aggregator. Sending `SIGHUP` reloads keys and `topology.json` without a restart.

## Dashboard, index, and CLI

When `--metrics-addr` is set, Aorta serves a live operator dashboard at `/` and `/dashboard`, JSON telemetry at `/api/status`, Prometheus metrics at `/metrics`, and health probes at `/healthz` and `/readyz`. The Spatter indexer writes blocks, transaction hashes, and rollback counters to `<database-path>/index.sqlite` and rewinds atomically on rollbacks.

Available subcommands are `run`, `mithril` (`list`, `verify`, `bootstrap`), `probe-peer`, `query` (`tip`, `era`, `epoch`, `utxo-count`, `mempool`, `pparams`, `utxos <ADDR>`, `pool <ID>`, `account <STAKE>`, `submit-tx <FILE>` over the NtC Unix socket), `register-pool` (native Conway pool registration, stake registration, and stake delegation over NtC), `kes-agent`, `devnet-init`, `version`, and `help`.
