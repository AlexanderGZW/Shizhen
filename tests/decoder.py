"""Run real Windows decoder regressions without copying originals into git.

python tests/decoder.py <path/to/Decoder.exe> <WorkBuddy test-materials> [additional fixtures]
The optional folder can contain Canon-40D.CR2, Nikon.NEF and 7317.dng.
Corruption tests use memory or isolated temporary copies.
"""
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]


def require(value, label):
    if not value:
        raise AssertionError(label)


def decode(exe, name, raw, data, valid, dimensions=None):
    frame = struct.pack("<i??", len(data), raw, True) + data
    run = subprocess.run([str(exe)], input=frame, cwd=exe.parent,
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=90)
    if run.returncode == 1 and not valid and not run.stdout:
        print("PASS |", name, "rejected")
        return
    require(run.returncode == 0 and len(run.stdout) >= 8,
            (name, run.returncode, run.stderr[:128]))
    length, = struct.unpack_from("<i", run.stdout)
    require(0 < length <= 4096, name)
    meta = json.loads(run.stdout[4:4 + length])
    jpeg_length, = struct.unpack_from("<i", run.stdout, length + 4)
    jpeg = run.stdout[length + 8:]
    require(len(jpeg) == jpeg_length and jpeg.startswith(b"\xff\xd8") and jpeg.endswith(b"\xff\xd9"), name)
    require(meta["preview"] is (not valid), (name, "unexpected preview state"))
    require(meta["integrity"] == ("checked" if valid else "preview"), name)
    if dimensions:
        require((meta["width"], meta["height"]) == dimensions, name)
    print("PASS |", name, meta["integrity"], meta["width"], meta["height"])


def jpeg_tests():
    # Compile only the same host-side check used by Originals.Read. The JPEG
    # fixtures in the repository do not require a native worker or a network.
    csc = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
    with tempfile.TemporaryDirectory() as tmp:
        program = Path(tmp) / "Check.cs"
        exe = program.with_suffix(".exe")
        program.write_text("""
using System;
using System.IO;
class Check {
  static void Main(string[] args) {
    foreach(var name in args) {
      var b=File.ReadAllBytes(name);
      if(!ContainerIntegrity.Jpeg(b))throw new Exception(name);
      Array.Resize(ref b,b.Length/2);
      if(ContainerIntegrity.Jpeg(b))throw new Exception("truncated "+name);
    }
    // APP1 contains a thumbnail EOI, the primary frame has no scan.
    if(ContainerIntegrity.Jpeg(new byte[]{255,216,255,225,0,6,255,216,255,217,255,192,0,11,8,0,8,0,8,1,1,17,0}))
      throw new Exception("nested EOI");
    if(ContainerIntegrity.Jpeg(new byte[]{255,216,255,225,255,255,0,0,0,0,0,0,0,0,255,217}))
      throw new Exception("out-of-range APP1");
  }
}
""", encoding="utf8")
        subprocess.run([str(csc), "/nologo", "/out:" + str(exe),
                        str(ROOT / "windows/ContainerIntegrity.cs"), str(program)], check=True)
        samples = [str(p) for p in (ROOT / "web/sample").glob("*.jpg")]
        require(samples, "missing JPEG fixtures")
        subprocess.run([str(exe)] + samples, check=True, timeout=30)
        print("PASS |", len(samples), "JPEG originals, truncated copies and invalid markers")


def host_tests(decoder, fixtures):
    csc = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
    with tempfile.TemporaryDirectory() as tmp:
        shutil.copy2(decoder, Path(tmp) / "Decoder.exe")
        for dll in decoder.parent.glob("Magick*.dll"):
            shutil.copy2(dll, tmp)
        host = Path(tmp) / "Host.exe"
        subprocess.run([str(csc), "/nologo", "/platform:x64", "/r:System.Web.Extensions.dll", "/out:" + str(host),
                        str(ROOT / "windows/Originals.cs"), str(ROOT / "windows/ContainerIntegrity.cs"),
                        str(ROOT / "tests/OriginalsTest.cs")], check=True)
        subprocess.run([str(host), str(fixtures / "IMG_5195.HEIC"),
                        str(fixtures / "a0001-jmac_DSC1459.dng"), str(next((ROOT / "web/sample").glob("*.jpg")))],
                       check=True, timeout=120)


def main():
    jpeg_tests()
    if sys.argv[1:] == ["--jpeg-only"]:
        return
    if len(sys.argv) not in (3, 4):
        raise SystemExit(__doc__)
    exe, fixtures = (Path(arg).resolve(strict=True) for arg in sys.argv[1:3])
    heic = (fixtures / "IMG_5195.HEIC").read_bytes()
    dng = (fixtures / "a0001-jmac_DSC1459.dng").read_bytes()
    require(len(heic) == 833284 and len(dng) == 5248022, "unexpected regression fixtures")
    host_tests(exe, fixtures)
    decode(exe, "HEIC original", False, heic, True, (2566, 3313))
    decode(exe, "HEIC 400000", False, heic[:400000], False)
    decode(exe, "HEIC missing final byte", False, heic[:-1], False)
    # Pretend mdat extends to EOF. iloc must still catch the lost extents.
    masked = bytearray(heic[:400000])
    mdat = masked.index(b"mdat")
    masked[mdat-4:mdat] = bytes(4)
    decode(exe, "HEIC short mdat with size zero", False, masked, False)
    erased = bytearray(heic)
    # Keep the original file length and item offsets, erase one HEVC tile.
    erased[0x1f6a:0x1f6e] = bytes(4)
    decode(exe, "HEIC missing NAL", False, erased, False)
    decode(exe, "DNG original", True, dng, True, (3040, 2014))
    decode(exe, "DNG 3632241", True, dng[:3632241], False)
    erased = bytearray(dng)
    erased[189278:189278+31692] = bytes(31692)
    decode(exe, "DNG missing first sensor tile", True, erased, False)
    offsets = dng.index(struct.pack("<II", 189278, 220970))
    overlap = bytearray(dng)
    struct.pack_into("<I", overlap, offsets+4, 189278)
    decode(exe, "DNG overlapping sensor tiles", True, overlap, False)
    kdc = (fixtures / "RAW_KODAK_DC50.KDC").read_bytes()
    decode(exe, "KDC original", True, kdc, True)
    decode(exe, "KDC missing final byte", True, kdc[:-1], False)
    if len(sys.argv) == 4:
        for name in ("Canon-40D.CR2", "Nikon.NEF", "7317.dng"):
            data = (Path(sys.argv[3]) / name).read_bytes()
            decode(exe, name, True, data, True)
            decode(exe, name + " truncated", True, data[:len(data)*3//4], False)


if __name__ == "__main__":
    main()
