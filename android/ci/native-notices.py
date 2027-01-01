"""Bundle notices for the Go modules actually linked into each Android ABI."""

import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

ARCHES = {"armeabi-v7a": "arm", "arm64-v8a": "arm64", "x86_64": "amd64"}
# These modules are built from this repository, including the Android interface adapter.
LOCAL = {
    "github.com/wrestle-R/HyprTrack/android/connect",
    "github.com/wrestle-R/HyprTrack/android/connect/mesh",
    "github.com/wrestle-R/HyprTrack/android/connect/direct",
    "github.com/wlynxg/anet",
}
NOTICE = "assets/connect-LICENSE.txt"


def linked_modules(aar, scratch):
    modules = set()
    versions = set()
    for abi, arch in ARCHES.items():
        binary = scratch / "libgojni.so"
        with aar.open(f"jni/{abi}/libgojni.so") as src, binary.open("wb") as dst:
            shutil.copyfileobj(src, dst)
        info = json.loads(subprocess.check_output(["go", "version", "-m", "-json", binary]))
        settings = {entry["Key"]: entry.get("Value") for entry in info["Settings"]}
        if settings["GOOS"] != "android" or settings["GOARCH"] != arch:
            raise ValueError(f"Wrong architecture for {abi}")
        versions.add(info["GoVersion"])
        for dep in info["Deps"]:
            if "Replace" in dep:
                if dep["Path"] not in LOCAL or dep["Replace"].get("Version") != "(devel)":
                    raise ValueError(f"Review the notices for replacement {dep['Path']}")
                continue
            modules.add((dep["Path"], dep["Version"]))
    if len(versions) != 1 or not modules:
        raise ValueError("Missing or inconsistent Go build information")
    return versions.pop(), sorted(modules)


def notices(version, modules):
    env = json.loads(subprocess.check_output(["go", "env", "-json", "GOMODCACHE", "GOROOT"]))
    license_file = Path(env["GOROOT"]) / "LICENSE"
    if not license_file.is_file():
        license_file = Path("/usr/share/licenses/go/LICENSE")
    body = ["HyprTrack Connect for Android", "Go runtime " + version, license_file.read_text()]
    cache = Path(env["GOMODCACHE"]).resolve()
    for name, stamp in modules:
        # Go escapes capitals in the module cache, including version suffixes.
        path = re.sub("[A-Z]", lambda m: "!" + m[0].lower(), name + "@" + stamp)
        root = (cache / path).resolve()
        if cache not in root.parents:
            raise ValueError("Unexpected module path")
        files = sorted(item for item in root.iterdir() if item.is_file() and
                       re.fullmatch(r"(LICENSE|COPYING|NOTICE)([._-].*)?", item.name, re.I))
        if not any(item.name.upper().startswith(("LICENSE", "COPYING")) for item in files):
            raise ValueError(f"Missing license for {name} {stamp}")
        body.append("\n" + name + " " + stamp)
        for item in files:
            body.extend((item.name, item.read_text(encoding="utf-8")))
    return "\n".join(body).strip() + "\n"


def bundle(path):
    with ZipFile(path, "r") as aar, tempfile.TemporaryDirectory() as folder:
        version, modules = linked_modules(aar, Path(folder))
        text = notices(version, modules).encode()
        if NOTICE in aar.namelist():
            if aar.namelist().count(NOTICE) != 1 or aar.read(NOTICE) != text:
                raise ValueError("Rebuild the native library to replace stale notices")
            return
    with ZipFile(path, "a", compression=ZIP_DEFLATED) as aar:
        aar.writestr(NOTICE, text)
    print(f"Bundled notices for Go and {len(modules)} linked modules")


if __name__ == "__main__":
    bundle(sys.argv[1])
