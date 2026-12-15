#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BACKEND_DIR="$ROOT_DIR/backend-rs"

if ! command -v cargo >/dev/null 2>&1; then
    if [[ -x "$HOME/.cargo/bin/cargo" ]]; then
        export PATH="$HOME/.cargo/bin:$PATH"
    else
        echo "Error: cargo not found in PATH or \$HOME/.cargo/bin" >&2
        exit 1
    fi
fi

export HOST="${HOST:-0.0.0.0}"
export PORT="${PORT:-5001}"

echo "Starting EcoLens Rust backend from $BACKEND_DIR"
echo "Listening on http://${HOST}:${PORT}"

LAN_IPS=""
if command -v ip >/dev/null 2>&1; then
    LAN_IPS="$(ip -4 -o addr show up scope global 2>/dev/null \
        | awk '$2 !~ /^(lo|docker|br-|veth|cni|flannel)/ {split($4, a, "/"); print $2 "=" a[1]}' \
        | xargs || true)"
fi

if [[ -n "$LAN_IPS" ]]; then
    echo "Enter this in EcoLens phone app:"
    for entry in $LAN_IPS; do
        iface="${entry%%=*}"
        ip_addr="${entry#*=}"
        echo "  http://${ip_addr}:${PORT}   (${iface})"
    done
elif command -v hostname >/dev/null 2>&1; then
    IPS="$(hostname -I 2>/dev/null | xargs || true)"
    if [[ -n "$IPS" ]]; then
        echo "Reachable IP(s): $IPS (port $PORT)"
    fi
fi

if command -v ufw >/dev/null 2>&1; then
    UFW_OUT="$(ufw status 2>/dev/null || true)"
    if echo "$UFW_OUT" | grep -q "Status: active" && ! echo "$UFW_OUT" | grep -qE "(^|[[:space:]])${PORT}(/tcp)?[[:space:]]+ALLOW"; then
        echo "WARNING: ufw firewall is active and port ${PORT}/tcp is not allowed!"
        echo "Run: sudo ufw allow ${PORT}/tcp"
    fi
fi

cd "$BACKEND_DIR"
cargo build --release
exec ./target/release/ecolens-server
