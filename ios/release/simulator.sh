#!/usr/bin/env bash
# Builds both channels on the same machine, using separate obj/bin directories.
set -euo pipefail
case "$(uname -m)" in
  arm64) rid=iossimulator-arm64 ;;
  x86_64) rid=iossimulator-x64 ;;
  *) exit 1 ;;
esac
for channel in Beta Store; do
  dotnet build Shizhen.csproj -f net10.0-ios -r "$rid" -c Debug -p:ShizhenChannel="$channel"
  app="bin/$channel/Debug/net10.0-ios/$rid/Shizhen.app"
  test -x "$app/Shizhen"
  python3 - "$app" "$channel" <<'PY'
import plistlib, sys
from pathlib import Path
app = Path(sys.argv[1])
beta = sys.argv[2] == 'Beta'
info = plistlib.loads((app/'Info.plist').read_bytes())
assert info['CFBundleIdentifier'] == ('app.shizhen.lan.beta' if beta else 'app.shizhen.lan.ios')
assert info['CFBundleDisplayName'] == ('拾帧 Beta' if beta else '拾帧')
assert info['CFBundleShortVersionString'] == '0.9.4'
assert info['CFBundleIcons']['CFBundlePrimaryIcon']['CFBundleIconName'] == ('BetaIcon' if beta else 'AppIcon')
assert (app/'PrivacyInfo.xcprivacy').is_file()
print('PASS |', info['CFBundleIdentifier'], info['CFBundleDisplayName'])
PY
done

# Prefer a preinstalled phone runtime. No account, credentials or device signing.
phone=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
phones=[p["udid"] for r,ds in json.load(sys.stdin)["devices"].items() if "iOS-" in r
        for p in ds if p["name"].startswith("iPhone") and p["isAvailable"]]
print(phones[-1] if phones else "")')
if [[ -n "$phone" ]]; then
  xcrun simctl bootstatus "$phone" -b
  for channel in Beta Store; do
    xcrun simctl install "$phone" "bin/$channel/Debug/net10.0-ios/$rid/Shizhen.app"
  done
  beta=$(xcrun simctl get_app_container "$phone" app.shizhen.lan.beta data)
  store=$(xcrun simctl get_app_container "$phone" app.shizhen.lan.ios data)
  [[ -n "$beta" && -n "$store" && "$beta" != "$store" ]]
  for id in app.shizhen.lan.beta app.shizhen.lan.ios; do
    launch=$(xcrun simctl launch "$phone" "$id")
    sleep 6
    kill -0 "${launch##*: }"
    xcrun simctl io "$phone" screenshot "$RUNNER_TEMP/$id.png"
  done
  echo "PASS | side by side install, separate data containers and both launches"
else
  echo "::warning::No preinstalled iPhone runtime. Bundles verified only."
fi
ditto -c -k --keepParent "bin/Beta/Debug/net10.0-ios/$rid/Shizhen.app" "$RUNNER_TEMP/Shizhen-Simulator.zip"
