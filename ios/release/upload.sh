#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ "$GITHUB_REF" == refs/heads/ios/iphone-preview ]] || exit 1
: "${ASC_KEY_B64:?Missing ASC_KEY_B64}" "${ASC_KEY_ID:?Missing ASC_KEY_ID}" "${ASC_ISSUER_ID:?Missing ASC_ISSUER_ID}"
[[ "$ASC_KEY_ID" =~ ^[A-Z0-9]{10}$ && "$ASC_ISSUER_ID" =~ ^[a-fA-F0-9-]{36}$ ]]
ipa="$RUNNER_TEMP/Shizhen-Beta.ipa"
[[ -s "$ipa" ]]
shasum -a 256 -c "$RUNNER_TEMP/beta.sha256"
dir=$(mktemp -d "$RUNNER_TEMP/upload.XXXXXX")
trap 'rm -rf "$dir"; rm -f "$ipa"' EXIT
cd "$dir"
mkdir private_keys
key="private_keys/AuthKey_$ASC_KEY_ID.p8"
printf %s "$ASC_KEY_B64" | base64 -D > "$key"
unset ASC_KEY_B64
openssl pkey -in "$key" -noout
xcrun altool --upload-app --file "$ipa" --type ios --apiKey "$ASC_KEY_ID" --apiIssuer "$ASC_ISSUER_ID"
echo "Upload accepted. Check Apple processing and compliance in TestFlight." >> "$GITHUB_STEP_SUMMARY"
