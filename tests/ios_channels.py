"""Exercise the same MSBuild identity rules on Windows without loading the iOS SDK."""
import pathlib
import subprocess
import tempfile
import xml.etree.ElementTree as ET

root = pathlib.Path(__file__).resolve().parents[1]
ios = root / 'ios'
project = ET.parse(ios / 'Shizhen.csproj')
del project.getroot().attrib['Sdk']
project.getroot().insert(0, ET.fromstring('<Import Project="Directory.Build.props" />'))
with tempfile.TemporaryDirectory() as folder:
    target = pathlib.Path(folder) / 'test.proj'
    project.write(target, encoding='utf-8')
    (target.parent / 'Directory.Build.props').write_bytes((ios/'Directory.Build.props').read_bytes())
    def verify(allowed, channel='', rid='ios-arm64', **extra):
        args = ['dotnet','msbuild',str(target),'-nologo','-target:VerifyChannel',
                '-property:RuntimeIdentifier='+rid]
        if channel:
            args.append('-property:ShizhenChannel='+channel)
        args.extend('-property:'+k+'='+v for k,v in extra.items())
        result = subprocess.run(args,cwd=root,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
        if (result.returncode == 0) != allowed:
            raise RuntimeError(str(args) + repr(result.stdout))
    verify(True)
    verify(True, 'Beta')
    verify(True, 'Store', 'iossimulator-arm64')
    verify(True, 'Store', 'iossimulator-x64')
    verify(False, 'Store')
    verify(False, 'Other')
    verify(False, 'Beta', ApplicationId='app.shizhen.lan.ios')
    verify(False, 'Beta', AppIcon='AppIcon')
    verify(False, 'Store', 'iossimulator-arm64', ApplicationId='app.shizhen.lan.beta')
print("PASS | MSBuild default Beta, Store simulator only, unknown or mixed credentials rejected")
