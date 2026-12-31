"""Run distribution guards offline. No real keys, certificates or Apple calls."""
import datetime
import hashlib
import json
import pathlib
import plistlib
import struct
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path(__file__).resolve().parents[1]
ios = root / "ios"
sys.path.insert(0, str(ios / "release"))
from verify import profile, app_info

project = ET.parse(ios / 'Shizhen.csproj')
bundle = project.findtext('.//ApplicationId')
assert project.findtext('.//AppIcon') == 'AppIcon'
assets = ios / 'Assets.xcassets' / 'AppIcon.appiconset'
entry = json.loads((assets / 'Contents.json').read_text())['images'][0]
png = (assets / entry['filename']).read_bytes()
assert png[:8] == b'\x89PNG\r\n\x1a\n'
assert struct.unpack('>IIBB', png[16:26]) == (1024, 1024, 8, 2)
for file in ['Info.plist','PrivacyInfo.xcprivacy']:
    plistlib.loads((ios / file).read_bytes())

def reject(fn, *args):
    try:
        fn(*args)
    except ValueError:
        return
    raise AssertionError("unexpected success")

data = b'fake DER for matching only'
fp = hashlib.sha1(data).hexdigest().upper()
identity = f'1) {fp} "Apple Distribution: Test (TEST123456)"'
entitlements = {'application-identifier':'TEST123456.'+bundle, 'beta-reports-active':True,
                'com.apple.developer.team-identifier':'TEST123456'}
info = {'UUID':'11111111-1111-1111-1111-111111111111','TeamIdentifier':['TEST123456'],
        'ApplicationIdentifierPrefix':['TEST123456'], 'Platform':['iOS'],
        'ExpirationDate':datetime.datetime(2099,1,1), 'DeveloperCertificates':[data],
        'Entitlements':entitlements}
assert profile(info, identity, bundle)[0] == info['UUID']
reject(profile, info, identity, bundle+'.other')
reject(profile, info, identity.replace(fp, '0'*40), bundle)
for wrong in ({'ProvisionedDevices':['test']}, {'ProvisionsAllDevices':True},
              {'ExpirationDate':datetime.datetime(2000,1,1)},
              {'Entitlements':dict(entitlements, **{'get-task-allow':True})},
              {'Entitlements':dict(entitlements, **{'beta-reports-active':False})},
              {'TeamIdentifier':['wrong']}):
    reject(profile, dict(info, **wrong), identity, bundle)
ipa = {'CFBundleIdentifier':bundle, 'CFBundleVersion':'1.2.1', 'CFBundleSupportedPlatforms':['iPhoneOS'],
       'CFBundleIcons':{'CFBundlePrimaryIcon':{'CFBundleIconName':'AppIcon'}}}
app_info(ipa,bundle,'1.2.1')
reject(app_info,ipa,bundle,'1.2.2')
reject(app_info,dict(ipa,CFBundleSupportedPlatforms=['iPhoneSimulator']),bundle,'1.2.1')
print('PASS | project, privacy plist, RGB icon, profile guards and physical-device metadata')
