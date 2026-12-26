#!/usr/bin/env bash
set -euo pipefail

DRY_RUN=0
FIX_PERMISSIONS=0
COLD_VKEY=""
KES_SKEY=""
OPCERT=""
VRF_SKEY=""
NODE_CONFIG="/etc/aorta/config.json"
NODE_TOPOLOGY="/etc/aorta/topology.json"
DATABASE_PATH="/var/lib/aorta/db"
NODE_SOCKET="/run/aorta/node.socket"
KES_AGENT_SOCKET="/run/aorta-kes/kes-agent.socket"
OUTPUT_DIR="/etc/aorta/cutover"
KES_ENV_FILE=""
PRODUCER_ENV_FILE=""
PRODUCER_ARGS_FILE=""
PRODUCER_DROPIN_FILE=""
PRODUCER_UID=""
PRODUCER_USER=""
KES_USER="aorta-kes"
KES_GROUP="aorta-kes"
AORTA_BIN="/usr/local/bin/aorta"
HOST_ADDR="127.0.0.1"
PORT="3001"
METRICS_ADDR=""
LOG_LEVEL="info"
LOG_FORMAT="json"

usage() {
    cat <<'EOF'
Usage: cutover-kes-agent.sh [OPTIONS]

Required:
  --cold-vkey <FILE>            Stake pool cold verification key TextEnvelope
  --kes-skey <FILE>             Stake pool KES signing key TextEnvelope (mode 0600)
  --opcert <FILE>               Operational certificate TextEnvelope
  --vrf-skey <FILE>             Stake pool VRF signing key TextEnvelope (mode 0600)

Optional:
  --output-dir <DIR>            Staging directory for generated files (default: /etc/aorta/cutover)
  --kes-env-file <FILE>         Output path for KES agent env file
  --producer-env-file <FILE>    Output path for producer env file
  --producer-args-file <FILE>   Output path for producer CLI args file
  --producer-dropin-file <FILE> Output path for systemd producer drop-in file
  --kes-agent-socket <PATH>     KES agent Unix socket path (default: /run/aorta-kes/kes-agent.socket)
  --config <FILE>               Producer config.json path (default: /etc/aorta/config.json)
  --topology <FILE>             Producer topology.json path (default: /etc/aorta/topology.json)
  --database-path <DIR>         Producer ChainDb directory (default: /var/lib/aorta/db)
  --node-socket <PATH>          Producer NtC socket path (default: /run/aorta/node.socket)
  --host-addr <IP>              Producer NtN listen IP (default: 127.0.0.1)
  --port <PORT>                 Producer NtN listen port (default: 3001)
  --metrics-addr <IP:PORT>      Producer metrics/dashboard bind address
  --log-level <LEVEL>           Log verbosity: debug|info|warn|error (default: info)
  --log-format <FORMAT>         Log format: json|text (default: json)
  --aorta-bin <PATH>            Path to aorta binary (default: /usr/local/bin/aorta)
  --producer-uid <UID>          Allowed client UID for KES agent PeerPolicy
  --producer-user <USER>        Resolve --producer-uid via id -u <USER>
  --kes-user <USER>             Expected owner user for KES socket dir (default: aorta-kes)
  --kes-group <GROUP>           Expected owner group for KES socket dir (default: aorta-kes)
  --fix-permissions             Chmod 0600 secret keys and 0750 KES socket directory when needed
  --dry-run                     Validate keys/permissions and print staged output without writing
  -h, --help                    Show this help text
EOF
}

die() {
    printf 'error: %s\n' "$*" >&2
    exit 1
}

require_value() {
    local flag="$1"
    local val="${2-}"
    if [ -z "$val" ]; then
        die "missing value for $flag"
    fi
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --dry-run)
            DRY_RUN=1
            shift
            ;;
        --fix-permissions)
            FIX_PERMISSIONS=1
            shift
            ;;
        --cold-vkey)
            require_value "$1" "${2-}"
            COLD_VKEY="$2"
            shift 2
            ;;
        --cold-vkey=*)
            COLD_VKEY="${1#*=}"
            shift
            ;;
        --kes-skey)
            require_value "$1" "${2-}"
            KES_SKEY="$2"
            shift 2
            ;;
        --kes-skey=*)
            KES_SKEY="${1#*=}"
            shift
            ;;
        --opcert)
            require_value "$1" "${2-}"
            OPCERT="$2"
            shift 2
            ;;
        --opcert=*)
            OPCERT="${1#*=}"
            shift
            ;;
        --vrf-skey)
            require_value "$1" "${2-}"
            VRF_SKEY="$2"
            shift 2
            ;;
        --vrf-skey=*)
            VRF_SKEY="${1#*=}"
            shift
            ;;
        --config)
            require_value "$1" "${2-}"
            NODE_CONFIG="$2"
            shift 2
            ;;
        --config=*)
            NODE_CONFIG="${1#*=}"
            shift
            ;;
        --topology)
            require_value "$1" "${2-}"
            NODE_TOPOLOGY="$2"
            shift 2
            ;;
        --topology=*)
            NODE_TOPOLOGY="${1#*=}"
            shift
            ;;
        --database-path)
            require_value "$1" "${2-}"
            DATABASE_PATH="$2"
            shift 2
            ;;
        --database-path=*)
            DATABASE_PATH="${1#*=}"
            shift
            ;;
        --node-socket)
            require_value "$1" "${2-}"
            NODE_SOCKET="$2"
            shift 2
            ;;
        --node-socket=*)
            NODE_SOCKET="${1#*=}"
            shift
            ;;
        --kes-agent-socket)
            require_value "$1" "${2-}"
            KES_AGENT_SOCKET="$2"
            shift 2
            ;;
        --kes-agent-socket=*)
            KES_AGENT_SOCKET="${1#*=}"
            shift
            ;;
        --output-dir)
            require_value "$1" "${2-}"
            OUTPUT_DIR="$2"
            shift 2
            ;;
        --output-dir=*)
            OUTPUT_DIR="${1#*=}"
            shift
            ;;
        --kes-env-file)
            require_value "$1" "${2-}"
            KES_ENV_FILE="$2"
            shift 2
            ;;
        --kes-env-file=*)
            KES_ENV_FILE="${1#*=}"
            shift
            ;;
        --producer-env-file)
            require_value "$1" "${2-}"
            PRODUCER_ENV_FILE="$2"
            shift 2
            ;;
        --producer-env-file=*)
            PRODUCER_ENV_FILE="${1#*=}"
            shift
            ;;
        --producer-args-file)
            require_value "$1" "${2-}"
            PRODUCER_ARGS_FILE="$2"
            shift 2
            ;;
        --producer-args-file=*)
            PRODUCER_ARGS_FILE="${1#*=}"
            shift
            ;;
        --producer-dropin-file)
            require_value "$1" "${2-}"
            PRODUCER_DROPIN_FILE="$2"
            shift 2
            ;;
        --producer-dropin-file=*)
            PRODUCER_DROPIN_FILE="${1#*=}"
            shift
            ;;
        --producer-uid)
            require_value "$1" "${2-}"
            PRODUCER_UID="$2"
            shift 2
            ;;
        --producer-uid=*)
            PRODUCER_UID="${1#*=}"
            shift
            ;;
        --producer-user)
            require_value "$1" "${2-}"
            PRODUCER_USER="$2"
            shift 2
            ;;
        --producer-user=*)
            PRODUCER_USER="${1#*=}"
            shift
            ;;
        --kes-user)
            require_value "$1" "${2-}"
            KES_USER="$2"
            shift 2
            ;;
        --kes-user=*)
            KES_USER="${1#*=}"
            shift
            ;;
        --kes-group)
            require_value "$1" "${2-}"
            KES_GROUP="$2"
            shift 2
            ;;
        --kes-group=*)
            KES_GROUP="${1#*=}"
            shift
            ;;
        --aorta-bin)
            require_value "$1" "${2-}"
            AORTA_BIN="$2"
            shift 2
            ;;
        --aorta-bin=*)
            AORTA_BIN="${1#*=}"
            shift
            ;;
        --host-addr)
            require_value "$1" "${2-}"
            HOST_ADDR="$2"
            shift 2
            ;;
        --host-addr=*)
            HOST_ADDR="${1#*=}"
            shift
            ;;
        --port)
            require_value "$1" "${2-}"
            PORT="$2"
            shift 2
            ;;
        --port=*)
            PORT="${1#*=}"
            shift
            ;;
        --metrics-addr)
            require_value "$1" "${2-}"
            METRICS_ADDR="$2"
            shift 2
            ;;
        --metrics-addr=*)
            METRICS_ADDR="${1#*=}"
            shift
            ;;
        --log-level)
            require_value "$1" "${2-}"
            LOG_LEVEL="$2"
            shift 2
            ;;
        --log-level=*)
            LOG_LEVEL="${1#*=}"
            shift
            ;;
        --log-format)
            require_value "$1" "${2-}"
            LOG_FORMAT="$2"
            shift 2
            ;;
        --log-format=*)
            LOG_FORMAT="${1#*=}"
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            die "unknown option: $1"
            ;;
    esac
done

[ -n "$COLD_VKEY" ] || die "--cold-vkey is required"
[ -n "$KES_SKEY" ] || die "--kes-skey is required"
[ -n "$OPCERT" ] || die "--opcert is required"
[ -n "$VRF_SKEY" ] || die "--vrf-skey is required"
command -v python3 >/dev/null 2>&1 || die "python3 is required for key and certificate validation"

case "$LOG_LEVEL" in
    debug|info|warn|error) ;;
    *) die "invalid --log-level '$LOG_LEVEL' (expected debug|info|warn|error)" ;;
esac

case "$LOG_FORMAT" in
    json|text) ;;
    *) die "invalid --log-format '$LOG_FORMAT' (expected json|text)" ;;
esac

if ! [[ "$PORT" =~ ^[0-9]+$ ]] || [ "$PORT" -lt 1 ] || [ "$PORT" -gt 65535 ]; then
    die "invalid --port '$PORT' (expected 1..65535)"
fi

if [ -n "$PRODUCER_USER" ] && [ -z "$PRODUCER_UID" ]; then
    PRODUCER_UID="$(id -u "$PRODUCER_USER" 2>/dev/null || true)"
    [ -n "$PRODUCER_UID" ] || die "unable to resolve UID for --producer-user '$PRODUCER_USER'"
fi

if [ -n "$PRODUCER_UID" ] && ! [[ "$PRODUCER_UID" =~ ^[0-9]+$ ]]; then
    die "invalid --producer-uid '$PRODUCER_UID' (expected unsigned integer)"
fi

[ -n "$KES_ENV_FILE" ] || KES_ENV_FILE="${OUTPUT_DIR}/kes-agent.env"
[ -n "$PRODUCER_ENV_FILE" ] || PRODUCER_ENV_FILE="${OUTPUT_DIR}/producer.env"
[ -n "$PRODUCER_ARGS_FILE" ] || PRODUCER_ARGS_FILE="${OUTPUT_DIR}/producer.args"
[ -n "$PRODUCER_DROPIN_FILE" ] || PRODUCER_DROPIN_FILE="${OUTPUT_DIR}/aorta-producer-kes-agent.conf"

for p in "$OUTPUT_DIR" "$KES_ENV_FILE" "$PRODUCER_ENV_FILE" "$PRODUCER_ARGS_FILE" "$PRODUCER_DROPIN_FILE" "$KES_AGENT_SOCKET" "$NODE_SOCKET" "$DATABASE_PATH"; do
    case "$p" in
        *.local-preview*|*/.local-preview*)
            die "refusing path inside .local-preview: $p"
            ;;
    esac
done

validate_keys() {
    python3 - "$COLD_VKEY" "$KES_SKEY" "$OPCERT" "$VRF_SKEY" <<'PY'
import hashlib
import json
import os
import stat
import sys

cold_path, kes_path, opcert_path, vrf_path = sys.argv[1:5]

def check_file(path, label, secret):
    if os.path.islink(path):
        raise SystemExit(f"{label} must not be a symlink: {path}")
    if not os.path.isfile(path):
        raise SystemExit(f"{label} must be an existing regular file: {path}")
    st = os.lstat(path)
    mode = stat.S_IMODE(st.st_mode)
    if st.st_size > 16384:
        raise SystemExit(f"{label} exceeds 16384 bytes: {path}")
    if secret and (mode & 0o077) != 0:
        raise SystemExit(f"{label} has insecure permissions {oct(mode)} (expected 0600 or 0400): {path}")
    with open(path, "r", encoding="utf-8") as f:
        doc = json.load(f)
    if not isinstance(doc, dict):
        raise SystemExit(f"{label} JSON root must be an object: {path}")
    for req in ("type", "description", "cborHex"):
        if req not in doc or not isinstance(doc[req], str):
            raise SystemExit(f"{label} missing string field '{req}': {path}")
    raw_cbor = bytes.fromhex(doc["cborHex"])
    return doc, raw_cbor, mode

def read_cbor_head(buf, pos):
    if pos >= len(buf):
        raise SystemExit("invalid CBOR key encoding: unexpected end of CBOR")
    ib = buf[pos]
    major = ib >> 5
    ai = ib & 0x1F
    pos += 1
    if ai < 24:
        return major, ai, pos
    if ai == 24:
        if pos + 1 > len(buf):
            raise SystemExit("invalid CBOR key encoding: truncated 1-byte header")
        return major, buf[pos], pos + 1
    if ai == 25:
        if pos + 2 > len(buf):
            raise SystemExit("invalid CBOR key encoding: truncated 2-byte header")
        return major, int.from_bytes(buf[pos:pos + 2], "big"), pos + 2
    if ai == 26:
        if pos + 4 > len(buf):
            raise SystemExit("invalid CBOR key encoding: truncated 4-byte header")
        return major, int.from_bytes(buf[pos:pos + 4], "big"), pos + 4
    if ai == 27:
        if pos + 8 > len(buf):
            raise SystemExit("invalid CBOR key encoding: truncated 8-byte header")
        return major, int.from_bytes(buf[pos:pos + 8], "big"), pos + 8
    raise SystemExit(f"invalid CBOR key encoding: unsupported CBOR additional info {ai}")

def read_bstr(buf, pos):
    major, n, pos = read_cbor_head(buf, pos)
    if major != 2 or pos + n > len(buf):
        raise SystemExit("invalid CBOR key encoding: expected CBOR byte string")
    return buf[pos:pos + n], pos + n

def read_uint(buf, pos):
    major, val, pos = read_cbor_head(buf, pos)
    if major != 0:
        raise SystemExit("invalid CBOR key encoding: expected CBOR unsigned int")
    return val, pos

cold_doc, cold_cbor, _ = check_file(cold_path, "cold-vkey", False)
if cold_doc["type"] != "StakePoolVerificationKey_ed25519":
    raise SystemExit(f"cold-vkey unexpected envelope type: {cold_doc['type']}")
cold_vk, end_pos = read_bstr(cold_cbor, 0)
if end_pos != len(cold_cbor) or len(cold_vk) != 32:
    raise SystemExit("cold-vkey must encode a 32-byte Ed25519 public key")

kes_doc, kes_cbor, kes_mode = check_file(kes_path, "kes-skey", True)
if kes_doc["type"] != "KesSigningKey_ed25519_kes_2^6":
    raise SystemExit(f"kes-skey unexpected envelope type: {kes_doc['type']}")
kes_sk, end_pos = read_bstr(kes_cbor, 0)
if end_pos != len(kes_cbor) or len(kes_sk) != 608:
    raise SystemExit("kes-skey must encode a 608-byte Sum6 KES signing key")

vrf_doc, vrf_cbor, vrf_mode = check_file(vrf_path, "vrf-skey", True)
if vrf_doc["type"] != "VrfSigningKey_PraosVRF":
    raise SystemExit(f"vrf-skey unexpected envelope type: {vrf_doc['type']}")
vrf_sk, end_pos = read_bstr(vrf_cbor, 0)
if end_pos != len(vrf_cbor) or len(vrf_sk) not in (32, 64):
    raise SystemExit("vrf-skey must encode a 32-byte or 64-byte VRF signing key")

oc_doc, oc_cbor, _ = check_file(opcert_path, "opcert", False)
if oc_doc["type"] != "NodeOperationalCertificate":
    raise SystemExit(f"opcert unexpected envelope type: {oc_doc['type']}")
major, outer_len, pos = read_cbor_head(oc_cbor, 0)
if major != 4 or outer_len != 2:
    raise SystemExit("opcert CBOR must be a 2-element array")
major2, inner_len, pos = read_cbor_head(oc_cbor, pos)
if major2 != 4 or inner_len != 4:
    raise SystemExit("opcert inner body must be a 4-element array")
hot_vk, pos = read_bstr(oc_cbor, pos)
seq_no, pos = read_uint(oc_cbor, pos)
kes_period, pos = read_uint(oc_cbor, pos)
cold_sig, pos = read_bstr(oc_cbor, pos)
oc_cold_vk, pos = read_bstr(oc_cbor, pos)
if pos != len(oc_cbor) or len(hot_vk) != 32 or len(cold_sig) != 64 or len(oc_cold_vk) != 32:
    raise SystemExit("opcert CBOR field lengths are invalid")
if oc_cold_vk != cold_vk:
    raise SystemExit("opcert embedded cold verification key does not match --cold-vkey")

pool_id = hashlib.blake2b(cold_vk, digest_size=28).hexdigest()
print(f"pool_id={pool_id} cold_vkey_sha256={hashlib.sha256(cold_vk).hexdigest()[:16]} opcert_seq={seq_no} opcert_kes_period={kes_period} kes_mode={oct(kes_mode)} vrf_mode={oct(vrf_mode)}")
PY
}

if ! KEY_REPORT="$(validate_keys)"; then
    if [ "$FIX_PERMISSIONS" -eq 1 ] && [ "$DRY_RUN" -eq 0 ]; then
        [ -f "$KES_SKEY" ] && [ ! -L "$KES_SKEY" ] && chmod 0600 "$KES_SKEY"
        [ -f "$VRF_SKEY" ] && [ ! -L "$VRF_SKEY" ] && chmod 0600 "$VRF_SKEY"
        KEY_REPORT="$(validate_keys)"
    else
        exit 1
    fi
fi

nearest_existing_dir() {
    local d="$1"
    while [ ! -e "$d" ] && [ "$d" != "/" ]; do
        d="$(dirname "$d")"
    done
    printf '%s' "$d"
}

KES_SOCKET_DIR="$(dirname "$KES_AGENT_SOCKET")"
if [ -L "$KES_SOCKET_DIR" ]; then
    die "KES agent socket directory must not be a symlink: $KES_SOCKET_DIR"
fi

if [ -d "$KES_SOCKET_DIR" ]; then
    SOCK_DIR_MODE="$(stat -c '%a' "$KES_SOCKET_DIR")"
    if [ "$((0$SOCK_DIR_MODE & 0027))" -ne 0 ]; then
        if [ "$FIX_PERMISSIONS" -eq 1 ] && [ "$DRY_RUN" -eq 0 ]; then
            chmod 0750 "$KES_SOCKET_DIR"
            SOCK_DIR_MODE="$(stat -c '%a' "$KES_SOCKET_DIR")"
        else
            die "KES socket directory $KES_SOCKET_DIR has permissive mode $SOCK_DIR_MODE (expected <= 0750)"
        fi
    fi
    SOCKET_DIR_STATUS="verified(mode=$SOCK_DIR_MODE)"
elif [ -e "$KES_SOCKET_DIR" ]; then
    die "KES socket directory path exists and is not a directory: $KES_SOCKET_DIR"
else
    if [ "$DRY_RUN" -eq 1 ]; then
        SOCKET_DIR_STATUS="dry-run(would ensure $KES_SOCKET_DIR mode 0750)"
    else
        ANCESTOR_DIR="$(nearest_existing_dir "$KES_SOCKET_DIR")"
        if [ -w "$ANCESTOR_DIR" ]; then
            mkdir -p -m 0750 "$KES_SOCKET_DIR"
            if id "$KES_USER" >/dev/null 2>&1 && getent group "$KES_GROUP" >/dev/null 2>&1 && [ "$(id -u)" -eq 0 ]; then
                chown "${KES_USER}:${KES_GROUP}" "$KES_SOCKET_DIR"
            fi
            SOCKET_DIR_STATUS="created(mode=750)"
        elif [ "${KES_SOCKET_DIR#/run/}" != "$KES_SOCKET_DIR" ]; then
            SOCKET_DIR_STATUS="deferred-to-systemd(RuntimeDirectory mode 0750)"
        else
            die "cannot create KES socket directory $KES_SOCKET_DIR (parent $ANCESTOR_DIR not writable)"
        fi
    fi
fi

if [ -e "$KES_AGENT_SOCKET" ]; then
    if [ ! -S "$KES_AGENT_SOCKET" ]; then
        die "KES agent socket path exists and is not a Unix socket: $KES_AGENT_SOCKET"
    fi
    SOCK_MODE="$(stat -c '%a' "$KES_AGENT_SOCKET")"
    if [ "$((0$SOCK_MODE & 0007))" -ne 0 ]; then
        die "KES agent socket $KES_AGENT_SOCKET has world permissions $SOCK_MODE (expected 0600, 0660, or 0700)"
    fi
    SOCKET_STATUS="active(mode=$SOCK_MODE)"
else
    SOCKET_STATUS="not-yet-bound(systemd RuntimeDirectory will manage $KES_AGENT_SOCKET)"
fi

EXTRA_ARGS=""
if [ -n "$PRODUCER_UID" ]; then
    EXTRA_ARGS="--allowed-uid ${PRODUCER_UID}"
fi

KES_ENV_CONTENT="AORTA_KES_SOCKET=${KES_AGENT_SOCKET}
AORTA_KES_SKEY=${KES_SKEY}
AORTA_KES_OPCERT=${OPCERT}
AORTA_KES_COLD_VKEY=${COLD_VKEY}
AORTA_KES_LOG_LEVEL=${LOG_LEVEL}
AORTA_KES_LOG_FORMAT=${LOG_FORMAT}
AORTA_KES_EXTRA_ARGS=${EXTRA_ARGS}
"

METRICS_ARGS=""
if [ -n "$METRICS_ADDR" ]; then
    METRICS_ARGS=" --metrics-addr ${METRICS_ADDR}"
fi

PRODUCER_ARGS_LINE="${AORTA_BIN} run --config ${NODE_CONFIG} --topology ${NODE_TOPOLOGY} --database-path ${DATABASE_PATH} --socket-path ${NODE_SOCKET} --host-addr ${HOST_ADDR} --port ${PORT} --shelley-vrf-key ${VRF_SKEY} --shelley-operational-certificate ${OPCERT} --kes-agent-socket ${KES_AGENT_SOCKET} --pool-cold-vkey ${COLD_VKEY} --log-level ${LOG_LEVEL} --log-format ${LOG_FORMAT}${METRICS_ARGS}"

PRODUCER_ENV_CONTENT="AORTA_BIN=${AORTA_BIN}
AORTA_CONFIG=${NODE_CONFIG}
AORTA_TOPOLOGY=${NODE_TOPOLOGY}
AORTA_DATABASE_PATH=${DATABASE_PATH}
AORTA_SOCKET_PATH=${NODE_SOCKET}
AORTA_HOST_ADDR=${HOST_ADDR}
AORTA_PORT=${PORT}
AORTA_VRF_SKEY=${VRF_SKEY}
AORTA_OPCERT=${OPCERT}
AORTA_KES_AGENT_SOCKET=${KES_AGENT_SOCKET}
AORTA_POOL_COLD_VKEY=${COLD_VKEY}
AORTA_LOG_LEVEL=${LOG_LEVEL}
AORTA_LOG_FORMAT=${LOG_FORMAT}
AORTA_METRICS_ADDR=${METRICS_ADDR}
"

PRODUCER_DROPIN_CONTENT="[Unit]
After=aorta-kes-agent.service
Requires=aorta-kes-agent.service

[Service]
EnvironmentFile=${PRODUCER_ENV_FILE}
ExecStart=
ExecStart=${PRODUCER_ARGS_LINE}
"

write_staged_file() {
    local dest="$1"
    local mode="$2"
    local content="$3"
    if [ "$DRY_RUN" -eq 1 ]; then
        printf '[dry-run] stage %s (mode %s)\n' "$dest" "$mode"
        return 0
    fi
    local parent
    parent="$(dirname "$dest")"
    mkdir -p -m 0755 "$parent"
    local tmp
    tmp="$(mktemp "${dest}.tmp.XXXXXX")"
    printf '%s' "$content" > "$tmp"
    chmod "$mode" "$tmp"
    if [ -f "$dest" ] && cmp -s "$tmp" "$dest"; then
        chmod "$mode" "$dest"
        rm -f "$tmp"
        printf '[unchanged] %s (mode %s)\n' "$dest" "$mode"
    else
        mv -f "$tmp" "$dest"
        printf '[staged] %s (mode %s)\n' "$dest" "$mode"
    fi
}

printf 'validated: %s\n' "$KEY_REPORT"
printf 'socket_dir: %s (%s)\n' "$KES_SOCKET_DIR" "$SOCKET_DIR_STATUS"
printf 'socket: %s (%s)\n' "$KES_AGENT_SOCKET" "$SOCKET_STATUS"

write_staged_file "$KES_ENV_FILE" "0640" "$KES_ENV_CONTENT"
write_staged_file "$PRODUCER_ENV_FILE" "0640" "$PRODUCER_ENV_CONTENT"
write_staged_file "$PRODUCER_ARGS_FILE" "0640" "${PRODUCER_ARGS_LINE}
"
write_staged_file "$PRODUCER_DROPIN_FILE" "0640" "$PRODUCER_DROPIN_CONTENT"

if [ "$DRY_RUN" -eq 1 ]; then
    printf '\n[dry-run] producer launch command:\n  %s\n' "$PRODUCER_ARGS_LINE"
fi

cat <<EOF

Verification commands:
  sudo install -m 0644 deploy/aorta-kes-agent.service /etc/systemd/system/aorta-kes-agent.service
  sudo install -m 0640 "$KES_ENV_FILE" /etc/aorta/kes-agent.env
  sudo systemctl daemon-reload
  sudo systemctl enable --now aorta-kes-agent.service
  sudo systemctl status aorta-kes-agent.service --no-pager
  sudo journalctl -u aorta-kes-agent.service -n 50 --no-pager
  stat -c '%a %U:%G %n' "$KES_SOCKET_DIR" "$KES_AGENT_SOCKET"
  $AORTA_BIN query --socket-path "$NODE_SOCKET" tip
  $AORTA_BIN query --socket-path "$NODE_SOCKET" epoch
EOF
