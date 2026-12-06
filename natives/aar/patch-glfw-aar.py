#!/usr/bin/env python3
"""Rewrites the GLFW classes in the merged-modules jar of a prebuilt LWJGL AAR with natives/lwjgl/patches/glfw-3.4.1.patch.

Usage: natives/aar/patch-glfw-aar.py <aar name> <version>   e.g. lwjgl-3.4.3-natives-release 3.4.3
For when natives/out (the container build of the LWJGL modules) isn't at hand: the shims come from the same 3.4.1 sources
merge-jars.sh compiles, so the patched classes are the ones it would produce. Rewrites natives/aar/<name>.aar in place with
every other entry byte for byte as it was, and the `version` file rehashed the way lwjgl/patch-glfw.sh does. Needs JAVA_HOME
or javac, jar, unzip and patch on PATH.
"""
import hashlib, pathlib, subprocess, sys, tempfile, urllib.request, zipfile

NATIVES = pathlib.Path(__file__).resolve().parent.parent
name, version = sys.argv[1], sys.argv[2]
aar = NATIVES / "aar" / f"{name}.aar"
prefix = f"assets/components/lwjgl3/{version}/"
jar_name = f"lwjgl-{version}-merged-modules.jar"
src = NATIVES.parent / "third_party/amethyst/jre_lwjgl3glfw/lwjgl-3.4.1/src/main/java/org/lwjgl/glfw/GLFW.java"
patch = NATIVES / "lwjgl/patches/glfw-3.4.1.patch"

JSPECIFY_URL = "https://repo1.maven.org/maven2/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar"
jspecify = NATIVES / ".work/jspecify-1.0.0.jar"
if not jspecify.is_file():
    jspecify.parent.mkdir(exist_ok=True)
    jar_bytes = urllib.request.urlopen(JSPECIFY_URL).read()
    expected = urllib.request.urlopen(JSPECIFY_URL + ".sha1").read().decode().strip()
    if hashlib.sha1(jar_bytes).hexdigest() != expected:
        sys.exit("jspecify checksum mismatch")
    jspecify.write_bytes(jar_bytes)

with zipfile.ZipFile(aar) as src_zip, tempfile.TemporaryDirectory() as tmp:
    entries = [(i, src_zip.read(i)) for i in src_zip.infolist()]
    dirp = pathlib.Path(tmp)
    for info, data in entries:
        if info.filename.startswith(prefix) and not info.is_dir():
            (dirp / info.filename[len(prefix):]).write_bytes(data)
    subprocess.run(["bash", str(NATIVES / "lwjgl/patch-glfw.sh"), str(src), str(patch), str(dirp / jar_name), str(jspecify)], check=True)
    replaced = {prefix + p.name: p.read_bytes() for p in dirp.iterdir() if p.name in (jar_name, "version")}
tmp_out = aar.with_suffix(".aar.tmp")
with zipfile.ZipFile(tmp_out, "w") as out:
    for info, data in entries:
        out.writestr(info, replaced.get(info.filename, data), compress_type=info.compress_type)
tmp_out.replace(aar)
print("patched", aar.name, sorted(replaced))
