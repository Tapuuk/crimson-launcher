#!/usr/bin/env python3
"""Rebuilds the renderer AARs from the Amethyst originals with the 16 KB natives from natives/out,
and writes new AARs for the rebuilt libraries Amethyst has no AAR for (NEW).

Usage: natives/aar/repack.py [name...]   (default: all). Writes natives/aar/<name>.aar.
Keeps arm64-v8a and armeabi-v7a only and fails if a rebuilt library is missing.
The LWJGL AARs carry their natives as assets; only arm64-v8a is rebuilt there, armeabi-v7a stays as shipped.
Entries get a fixed timestamp so the same inputs give the same bytes.
"""
import pathlib, sys, zipfile

NATIVES = pathlib.Path(__file__).resolve().parent.parent
SRC = NATIVES.parent / "third_party/amethyst/app_pojavlauncher/libs"
ABIS = ("arm64-v8a", "armeabi-v7a")
AARS = {
    "MobileGlues-release": "mobileglues",
    "SimpleFPEWrapper-release": "simplefpewrapper",
    "kopper-zink-release": "kopper-zink",
    "spirv-cross-natives": "spirv-cross",
    "SDL-release": "sdl",
    "lwjgl-3.3.3-natives-release": "lwjgl-3.3.3-natives",
    "lwjgl-3.4.1-natives-release": "lwjgl-3.4.1-natives",
}
REBUILT_ASSET_ABIS = ("arm64-v8a",)
# The engine builds its own libglxshim.so from Amethyst's glxshim.c, so the AAR's GLXShim copy would never be packaged.
DROP = {"kopper-zink-release": ("libglxshim.so",)}
# Engine jars (out/<dir>, from lwjgl/merge-jars-3.3.3.sh) that replace Amethyst's under assets/components/lwjgl3/<version>/.
JARS = {"lwjgl-3.3.3-natives-release": ("lwjgl3-3.3.3", "3.3.3")}
# License texts from natives/out/licenses/<dir> added under assets/licenses/ where the original AAR lacks them.
LICENSES = {
    "SimpleFPEWrapper-release": ("simplefpewrapper", ["LICENSE", "COPYING", "COPYING.LESSER"]),
    "kopper-zink-release": ("kopper-zink", ["libdrm-LICENSE"]),
}
# Libraries Amethyst ships no AAR for: written as new AARs, name -> (out/ dir, package, ABIs).
NEW = {
    "krypton-release": ("krypton", "com.phonelauncher.natives.krypton", ABIS),
    "turnip-release": ("turnip", "com.phonelauncher.natives.turnip", ("arm64-v8a",)),
}
LICENSES.update({
    "krypton-release": ("krypton", ["LICENSE", "glslang-LICENSE.txt", "SPIRV-Cross-LICENSE", "cJSON-LICENSE"]),
    "turnip-release": ("turnip", ["mesa-license.rst"]),
})
# LWJGL versions Amethyst has no AAR for: built from our own copy of another version's AAR, with every library (both
# ABIs) and the engine's jars (out/lwjgl3-<version>, from lwjgl/merge-jars.sh) under assets/components/lwjgl3/<version>/.
DERIVED = {
    "lwjgl-3.4.3-natives-release": ("lwjgl-3.4.1-natives-release", "3.4.1", "3.4.3", "com.phonelauncher.natives.lwjgl343"),
}
STAMP = (1980, 1, 1, 0, 0, 0)
EMPTY_JAR = b"PK\x05\x06" + b"\x00" * 18
AAR_METADATA = b"aarFormatVersion=1.0\naarMetadataVersion=1.0\nminCompileSdk=1\n"


def put(dst, path, data):
    entry = zipfile.ZipInfo(path, STAMP)
    if not path.endswith("/"):
        entry.external_attr = 0o644 << 16
        entry.compress_type = zipfile.ZIP_DEFLATED
    dst.writestr(entry, data)


def add_licenses(dst, name, has_dir):
    lic_dir, files = LICENSES.get(name, (None, []))
    if files and not has_dir:
        put(dst, "assets/licenses/", b"")
    for f in files:
        put(dst, f"assets/licenses/{lic_dir}-{f}", (NATIVES / "out/licenses" / lic_dir / f).read_bytes())


def add_jars(dst, out_dir, version):
    jars = sorted((NATIVES / "out" / out_dir).glob("*.jar"))
    if not jars:
        sys.exit(f"missing {NATIVES / 'out' / out_dir}/*.jar")
    put(dst, "assets/components/lwjgl3/", b"")
    put(dst, f"assets/components/lwjgl3/{version}/", b"")
    for jar in jars:
        put(dst, f"assets/components/lwjgl3/{version}/{jar.name}", jar.read_bytes())


def create(name):
    out_dir, package, abis = NEW[name]
    dest = NATIVES / "aar" / f"{name}.aar"
    with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as dst:
        put(dst, "AndroidManifest.xml", f'<?xml version="1.0" encoding="utf-8"?>\n<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">\n    <uses-sdk android:minSdkVersion="21" />\n</manifest>\n'.encode())
        put(dst, "R.txt", b"")
        put(dst, "classes.jar", EMPTY_JAR)
        put(dst, "META-INF/com/android/build/gradle/aar-metadata.properties", AAR_METADATA)
        for abi in abis:
            libs = sorted((NATIVES / "out" / out_dir / abi).glob("*.so"))
            if not libs:
                sys.exit(f"missing rebuilt {NATIVES / 'out' / out_dir / abi}/*.so")
            for so in libs:
                put(dst, f"jni/{abi}/{so.name}", so.read_bytes())
        add_licenses(dst, name, False)
    print(dest)


def repack(name):
    out_dir = NATIVES / "out" / AARS[name]
    dest = NATIVES / "aar" / f"{name}.aar"
    with zipfile.ZipFile(SRC / f"{name}.aar") as src, zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as dst:
        for info in sorted(src.infolist(), key=lambda i: i.filename):
            parts = info.filename.split("/")
            abi_at = 1 if parts[0] == "jni" else 3 if parts[:2] == ["assets", "components"] else None
            abi = parts[abi_at] if abi_at is not None and len(parts) > abi_at else ""
            if abi and abi not in ABIS or parts[-1] in DROP.get(name, ()):
                continue
            data = b"" if info.is_dir() else src.read(info)
            if info.filename.endswith(".so") and (parts[0] == "jni" or abi in REBUILT_ASSET_ABIS):
                rebuilt = out_dir / abi / parts[-1]
                if not rebuilt.is_file():
                    sys.exit(f"missing rebuilt {rebuilt}")
                data = rebuilt.read_bytes()
            entry = zipfile.ZipInfo(info.filename, STAMP)
            entry.external_attr = info.external_attr
            entry.compress_type = zipfile.ZIP_STORED if info.is_dir() else zipfile.ZIP_DEFLATED
            dst.writestr(entry, data)
        add_licenses(dst, name, "assets/licenses/" in src.namelist())
        if name in JARS:
            add_jars(dst, *JARS[name])
    print(dest)


def derive(name):
    template, old, new, package = DERIVED[name]
    natives = NATIVES / "out" / f"lwjgl-{new}-natives"
    jars = NATIVES / "out" / f"lwjgl3-{new}"
    if not (jars / "lwjgl.jar").is_file():
        sys.exit(f"missing {jars}/lwjgl.jar")
    dest = NATIVES / "aar" / f"{name}.aar"
    with zipfile.ZipFile(NATIVES / "aar" / f"{template}.aar") as src, zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as dst:
        for info in sorted(src.infolist(), key=lambda i: i.filename):
            path = info.filename.replace(f"lwjgl-{old}-natives", f"lwjgl-{new}-natives")
            if info.filename.endswith(".so"):
                continue
            data = b"" if info.is_dir() else src.read(info)
            if path == "AndroidManifest.xml":
                data = data.replace(b'package="org.angelauramc.lwjgl3x"', f'package="{package}"'.encode())
            put(dst, path, data)
        for abi in ABIS:
            libs = sorted((natives / abi).glob("*.so"))
            if not libs:
                sys.exit(f"missing rebuilt {natives / abi}/*.so")
            for so in libs:
                put(dst, f"assets/components/lwjgl-{new}-natives/{abi}/{so.name}", so.read_bytes())
        put(dst, "assets/components/lwjgl3/", b"")
        put(dst, f"assets/components/lwjgl3/{new}/", b"")
        for f in sorted(jars.iterdir()):
            put(dst, f"assets/components/lwjgl3/{new}/{f.name}", f.read_bytes())
    print(dest)


for n in sys.argv[1:] or [*AARS, *NEW, *DERIVED]:
    create(n) if n in NEW else derive(n) if n in DERIVED else repack(n)
