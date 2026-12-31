#!/usr/bin/env bash
# Run only on a fresh, GitHub-hosted macOS runner.
set -euo pipefail
umask 077
[[ "$GITHUB_REF" == refs/heads/ios/iphone-preview && "$BETA_TEAM_ID" =~ ^[A-Z0-9]{10}$ ]] || exit 1
: "${IOS_P12_B64:?Missing IOS_P12_B64}" "${IOS_P12_PASSWORD:?Missing IOS_P12_PASSWORD}" "${IOS_PROFILE_B64:?Missing IOS_PROFILE_B64}"
dir=$(mktemp -d "$RUNNER_TEMP/shizhen.XXXXXX")
chain="$dir/signing.keychain-db"
profiles="$HOME/Library/Developer/Xcode/UserData/Provisioning Profiles"
legacy="$HOME/Library/MobileDevice/Provisioning Profiles"
cleanup() {
  if [[ -f "$dir/installed" ]]; then
    rm -f "$profiles/$uuid.mobileprovision" "$legacy/$uuid.mobileprovision"
  fi
  security delete-keychain "$chain" >/dev/null 2>&1 || true
  rm -rf "$dir"
}
trap cleanup EXIT
bundle=app.shizhen.lan.beta
printf %s "$IOS_P12_B64" | base64 -D > "$dir/distribution.p12"
printf %s "$IOS_PROFILE_B64" | base64 -D > "$dir/profile"
unset IOS_P12_B64 IOS_PROFILE_B64
password=$(openssl rand -hex 32)
security create-keychain -p "$password" "$chain"
security set-keychain-settings -lut 3600 "$chain"
security unlock-keychain -p "$password" "$chain"
security import "$dir/distribution.p12" -k "$chain" -P "$IOS_P12_PASSWORD" -T /usr/bin/codesign -T /usr/bin/security >/dev/null
unset IOS_P12_PASSWORD
security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$password" "$chain" >/dev/null
unset password
security list-keychains -d user -s "$chain" "$HOME/Library/Keychains/login.keychain-db"
security find-identity -v -p codesigning "$chain" > "$dir/identities"
security cms -D -i "$dir/profile" > "$dir/profile.plist"
python3 release/verify.py "$dir" "$bundle"
uuid=$(cat "$dir/uuid")
identity=$(cat "$dir/name")
echo "::add-mask::$identity"
echo "::add-mask::$uuid"
mkdir -p "$profiles" "$legacy"
[[ ! -e "$profiles/$uuid.mobileprovision" && ! -e "$legacy/$uuid.mobileprovision" ]]
touch "$dir/installed"
cp "$dir/profile" "$profiles/$uuid.mobileprovision"
cp "$dir/profile" "$legacy/$uuid.mobileprovision"

# Numeric components are monotonically increasing even after a failed-run retry.
build="$((1 + GITHUB_RUN_NUMBER / 100)).$((GITHUB_RUN_NUMBER % 100)).$GITHUB_RUN_ATTEMPT"
dotnet publish Shizhen.csproj -f net10.0-ios -r ios-arm64 -c Release --no-restore \
  -p:ShizhenChannel=Beta -p:ApplicationVersion="$build" -p:ArchiveOnBuild=true -p:BuildIpa=true \
  -p:CodesignKey="$identity" -p:CodesignProvision="$uuid" -p:CodesignKeychain="$chain"
ipa=("$PWD"/bin/Beta/Release/net10.0-ios/ios-arm64/publish/*.ipa)
[[ ${#ipa[@]} == 1 && -f "${ipa[0]}" ]]
ditto -x -k "${ipa[0]}" "$dir/package"
app="$dir/package/Payload/Shizhen.app"
codesign --verify --deep --strict "$app"
codesign -d --entitlements - --xml "$app" > "$dir/signed.plist"
python3 release/verify.py "$dir" "$bundle" "$app" "$build"
cp "${ipa[0]}" "$RUNNER_TEMP/Shizhen-Beta.ipa"
shasum -a 256 "$RUNNER_TEMP/Shizhen-Beta.ipa" > "$RUNNER_TEMP/beta.sha256"
echo "Signed iPhone build $build verified locally. No IPA is published as a workflow artifact." >> "$GITHUB_STEP_SUMMARY"
