#!/usr/bin/env bash
set -euo pipefail

: "${NNUE_NET_NAME:?NNUE_NET_NAME is required}"
: "${NNUE_SHA256:?NNUE_SHA256 must be the full 64-character SHA-256 digest}"
[[ "${#NNUE_SHA256}" -eq 64 && "$NNUE_SHA256" =~ ^[[:xdigit:]]{64}$ ]] || {
  echo "NNUE_SHA256 must contain exactly 64 hexadecimal characters." >&2
  exit 2
}

cache_dir=${NNUE_CACHE_DIR:-/tmp/nnue-cache}
required=${NNUE_REQUIRED:-false}
mkdir -p "$cache_dir"
target="$cache_dir/$NNUE_NET_NAME"
tmp="$target.part"
verify_nnue() {
  [[ -s "$1" ]] || return 1
  local actual_sha256
  actual_sha256=$(sha256sum "$1" | cut -d' ' -f1)
  [[ "$actual_sha256" == "$NNUE_SHA256" ]]
}

if [[ -e "$target" ]] && ! verify_nnue "$target"; then
  echo "::warning::Cached NNUE failed full SHA-256 verification; discarding it."
  rm -f "$target"
fi

if ! verify_nnue "$target"; then
  rm -f "$tmp"
  for url in \
    "https://tests.stockfishchess.org/api/nn/${NNUE_NET_NAME}" \
    "https://github.com/official-stockfish/networks/raw/master/${NNUE_NET_NAME}"; do
    if curl -fsSL --retry 2 --connect-timeout 15 --max-time 180 "$url" -o "$tmp"; then
      if verify_nnue "$tmp"; then
        mv "$tmp" "$target"
        break
      fi
      echo "::warning::Downloaded NNUE failed full SHA-256 verification from $url."
      rm -f "$tmp"
    fi
  done
fi

if verify_nnue "$target"; then
  echo "NNUE full SHA-256 verified: $target ($(stat -c%s "$target") bytes)"
elif [[ "$required" == "true" ]]; then
  rm -f "$tmp"
  echo "::error::A verified NNUE is required for this test run, but no valid copy could be obtained." >&2
  exit 1
else
  rm -f "$tmp"
  echo "::warning::Could not pre-cache a valid NNUE; device tests may use the app's in-app download fallback."
fi
