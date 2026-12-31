"""Validate a decoded Apple distribution profile, then the packaged iOS app."""
import datetime
import hashlib
import plistlib
import re
import os
import sys
from pathlib import Path


def require(ok, message):
    if not ok:
        raise ValueError(message)


BETA = 'app.shizhen.lan.beta'


def profile(info, fingerprints, bundle, team):
    require(bundle == BETA, 'Commercial signing is locked')
    require(re.fullmatch('[A-Z0-9]{10}', team) and info['TeamIdentifier'] == [team], 'Unexpected team')
    uid = info['UUID']
    require(re.fullmatch(r'[0-9a-fA-F-]{36}', uid), 'Invalid profile UUID')
    require(info['ExpirationDate'] > datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None),
            'Expired provisioning profile')
    require('iOS' in info['Platform'] and 'ProvisionedDevices' not in info and not info.get('ProvisionsAllDevices'),
            'Use an iOS App Store Connect profile')
    ent = info['Entitlements']
    require(not ent.get('get-task-allow') and ent.get('beta-reports-active'), 'Not a TestFlight distribution profile')
    require(ent['application-identifier'] == info['ApplicationIdentifierPrefix'][0] + '.' + bundle,
            'App ID does not match this project')
    require(ent['com.apple.developer.team-identifier'] == info['TeamIdentifier'][0], 'Wrong team')
    # security find-identity uses SHA-1 as a keychain lookup identifier.
    matches = [hashlib.sha1(der).hexdigest().upper() for der in info['DeveloperCertificates']]
    for line in fingerprints.splitlines():
        match = re.search(r'\b([A-F0-9]{40})\s+"(Apple Distribution: [^"\r\n]+)"', line)
        if match and match.group(1) in matches:
            return uid, match.group(2)
    raise ValueError('No valid Apple Distribution identity matching this profile')


def app_info(info, bundle, build):
    require(bundle == BETA and info['CFBundleDisplayName'] == '拾帧 Beta', 'Wrong release channel')
    require(info['CFBundleShortVersionString'] == '0.9.4', 'Wrong app version')
    require(info['CFBundleIdentifier'] == bundle and info['CFBundleVersion'] == build, 'Wrong IPA version or ID')
    require(info['CFBundleSupportedPlatforms'] == ['iPhoneOS'], 'Expected a physical device IPA')
    require(info['CFBundleIcons']['CFBundlePrimaryIcon']['CFBundleIconName'] == 'BetaIcon', 'Missing app icon')


if __name__ == '__main__':
    folder = Path(sys.argv[1])
    uid, name = profile(plistlib.loads((folder/'profile.plist').read_bytes()),
                        (folder/'identities').read_text(), sys.argv[2], os.environ['BETA_TEAM_ID'])
    if len(sys.argv) == 3:
        (folder/'uuid').write_text(uid)
        (folder/'name').write_text(name)
    else:
        signed = plistlib.loads((folder/'signed.plist').read_bytes())
        permitted = plistlib.loads((folder/'profile.plist').read_bytes())['Entitlements']
        require(signed.get('application-identifier') == permitted['application-identifier'] and
                signed.get('com.apple.developer.team-identifier') == os.environ['BETA_TEAM_ID'] and
                not signed.get('get-task-allow'), 'Signed application is not the expected Beta')
        require(not signed.get('com.apple.security.application-groups') and
                not signed.get('com.apple.developer.icloud-container-identifiers') and
                all(k == signed['application-identifier'] for k in signed.get('keychain-access-groups', [])),
                'Sharing app containers or keychain groups is disabled')
        app = Path(sys.argv[3])
        app_info(plistlib.loads((app/'Info.plist').read_bytes()), sys.argv[2], sys.argv[4])
        require((app/'PrivacyInfo.xcprivacy').is_file() and (app/'Assets.car').is_file(), 'Missing resources')
        require((app/'embedded.mobileprovision').read_bytes() == (folder/'profile').read_bytes(),
                'IPA contains an unexpected provisioning profile')
