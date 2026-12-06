#!/usr/bin/env bash
set -euo pipefail
umask 077
repo=TheOsmanYILDIRIM/floating-browser
dir="$HOME/.local/share/floating-browser-signing"
mkdir -p "$dir"
if [[ ! -f "$dir/release.jks" ]]; then
  if [[ -e "$dir/password" ]]; then echo "Existing password without keystore; restore backup first." >&2; exit 1; fi
  openssl rand -hex 24 > "$dir/password"
  pw=$(cat "$dir/password")
  keytool -genkeypair -keystore "$dir/release.jks" -storetype PKCS12 -storepass "$pw" -keypass "$pw" -alias floating-browser -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Floating Browser"
fi
[[ -s "$dir/password" ]] || { echo "Restore original signing password." >&2; exit 1; }
keytool -list -keystore "$dir/release.jks" -storepass "$(cat "$dir/password")" -alias floating-browser >/dev/null
base64 -w0 "$dir/release.jks" | gh secret set SIGNING_KEY_B64 --repo "$repo"
gh secret set SIGNING_PASSWORD --repo "$repo" < "$dir/password"
gh workflow run release.yml --repo "$repo"
echo "Signing configured. Securely back up $dir (never upload it to the repository)."
