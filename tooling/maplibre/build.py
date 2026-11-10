#!/usr/bin/env python3
"""Build pinned MapLibre with direct AVIF decoding; dependencies and outputs remain outside git."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
PINS = json.loads((HERE / "pins.json").read_text())
SUBMODULES = ["args", "boost", "earcut.hpp", "eternal", "rapidjson", "polylabel", "protozero",
              "unique_resource", "unordered_dense", "vector-tile", "wagyu", "maplibre-tile-spec",
              "supercluster", "expected-lite", "kdbush.hpp", "PMTiles", "metal-cpp", "freetype", "harfbuzz", "googletest", "benchmark",
              "Vulkan-Headers", "VulkanMemoryAllocator", "glslang"]
SUBMODULES += ["maplibre-native-base/deps/" + name for name in
               ["cheap-ruler-cpp", "geojson-vt-cpp", "geometry.hpp", "jni.hpp", "pixelmatch-cpp",
                "shelf-pack-cpp", "variant", "geojson.hpp"]]
ABIS = {"arm64-v8a": ("aarch64", "aarch64-linux-android"), "x86_64": ("x86_64", "x86_64-linux-android")}
SOURCES = ("maplibre", "libavif", "dav1d", "libyuv")


def run(*args, **kwargs):
    subprocess.run([str(a) for a in args], check=True, **kwargs)


def fetch_source(root, name):
    pin = PINS[name]
    source = root / "src" / name
    if not (source / ".git").exists():
        source.parent.mkdir(parents=True, exist_ok=True)
        if "tag" in pin:
            run("git", "clone", "--depth", "1", "--branch", pin["tag"], pin["url"], source)
        else:
            run("git", "init", source)
            run("git", "-C", source, "remote", "add", "origin", pin["url"])
            run("git", "-C", source, "fetch", "--depth", "1", "origin", pin["revision"])
            run("git", "-C", source, "checkout", "--detach", "FETCH_HEAD")
    verify_clean_source(source, name)
    return source


def verify_clean_source(source, name):
    if name == "libavif" and (source / "ext/libyuv").exists():
        raise RuntimeError("Remove cached libavif/ext/libyuv; it overrides the pinned libyuv source")
    actual = subprocess.check_output(["git", "-C", str(source), "rev-parse", "HEAD"], text=True).strip()
    if actual != PINS[name]["revision"]:
        raise RuntimeError(f"Wrong {name} revision: {actual}")
    allowed = {"platform/android/src/image.cpp"} if name == "maplibre" else set()
    changed = subprocess.check_output(
        ["git", "-C", str(source), "diff", "--name-only", "HEAD"], text=True).splitlines()
    untracked = subprocess.check_output(
        ["git", "-C", str(source), "ls-files", "--others", "--exclude-standard"], text=True).splitlines()
    unexpected = (set(changed) | set(untracked)) - allowed
    if unexpected:
        raise RuntimeError(f"Modified cached {name} source: {sorted(unexpected)}; restore the pinned tree")


def dav1d_build(root, source, ndk, abi, jobs):
    arch, triple = ABIS[abi]
    toolchain = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    build = root / "dav1d" / abi
    prefix = root / "dav1d-install" / abi
    cross = root / f"{abi}.meson"
    cross.write_text(f"""[binaries]
c = '{toolchain}/{triple}33-clang'
cpp = '{toolchain}/{triple}33-clang++'
ar = '{toolchain}/llvm-ar'
strip = '{toolchain}/llvm-strip'
[properties]
needs_exe_wrapper = true
[built-in options]
c_args = ['-fPIC']
[host_machine]
system = 'android'
cpu_family = '{arch}'
cpu = '{arch}'
endian = 'little'
""")
    if not (build / "build.ninja").exists():
        run("meson", "setup", build, source, "--cross-file", cross, "--buildtype=release",
            "--default-library=static", f"--prefix={prefix}", "--libdir=lib", "-Denable_tools=false",
            "-Denable_examples=false", "-Denable_tests=false", "-Denable_asm=true")
    run("ninja", "-C", build, f"-j{jobs}")
    run("meson", "install", "-C", build, "--no-rebuild")
    return prefix


def recipe_hash():
    return hashlib.sha256(b"".join((HERE / name).read_bytes() for name in
        ("pins.json", "CMakeLists.txt", "image.cpp", "build.py"))).hexdigest()


def native_build(root, ndk, abi, dav1d, jobs):
    build = root / "maplibre-build" / abi
    run("cmake", "-G", "Ninja", "-S", HERE, "-B", build,
        f"-DCMAKE_TOOLCHAIN_FILE={ndk}/build/cmake/android.toolchain.cmake",
        f"-DANDROID_ABI={abi}", "-DANDROID_PLATFORM=android-33", "-DANDROID_STL=c++_static",
        "-DCMAKE_BUILD_TYPE=Release", f"-DBUSHLINE_SOURCES={root}/src",
        f"-DDAV1D_INCLUDE_DIR={dav1d}/include", f"-DDAV1D_LIBRARY={dav1d}/lib/libdav1d.a",
        "-DCMAKE_POLICY_VERSION_MINIMUM=3.5")
    run("cmake", "--build", build, "--target", "maplibre", "--parallel", jobs)
    (build / "recipe.sha256").write_text(recipe_hash())
    return build / "maplibre/libmaplibre.so"


def upstream_file(root, suffix):
    path = root / f"android-sdk-13.7.1.{suffix}"
    if not path.exists():
        url = f"https://repo.maven.apache.org/maven2/org/maplibre/gl/android-sdk/13.7.1/{path.name}"
        with urllib.request.urlopen(url) as response, path.open("wb") as out:
            shutil.copyfileobj(response, out)
    expected = PINS["upstream"][suffix]
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise RuntimeError(f"Upstream {suffix} checksum mismatch")
    return path


def verify_renderer(aar, native, ndk):
    # The upstream Java renderer creates a Vulkan surface, never an OpenGL context.
    with zipfile.ZipFile(aar) as archive:
        with zipfile.ZipFile(io.BytesIO(archive.read("classes.jar"))) as classes:
            strategy = classes.read("org/maplibre/android/maps/renderer/RendererStrategy.class")
            if b"VulkanRendererStrategy" not in strategy or b"OpenGLRendererStrategy" in strategy:
                raise RuntimeError("Upstream Java renderer is not the expected Vulkan backend")
    nm = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm"
    for abi, library in native.items():
        symbols = subprocess.check_output([nm, "--defined-only", "--demangle", library], text=True)
        if "mln::android::AndroidVulkanRendererBackend::" not in symbols or "mln::gl::Context::" in symbols:
            raise RuntimeError(f"Native {abi} renderer does not match upstream Java Vulkan backend")


def package(root, native, ndk):
    for name in SOURCES:
        verify_clean_source(root / "src" / name, name)
    overlay = root / "src/maplibre/platform/android/src/image.cpp"
    if overlay.read_bytes() != (HERE / "image.cpp").read_bytes():
        raise RuntimeError("Cached MapLibre decoder differs from the build recipe overlay")
    upstream_aar = upstream_file(root, "aar")
    verify_renderer(upstream_aar, native, ndk)
    version = PINS["artifactVersion"]
    output = REPO / "build/native-maven/nz/bushline/native/maplibre-android" / version
    output.mkdir(parents=True, exist_ok=True)
    base = f"maplibre-android-{version}"
    aar = output / f"{base}.aar"
    with zipfile.ZipFile(upstream_aar) as old, zipfile.ZipFile(aar, "w", zipfile.ZIP_DEFLATED) as new:
        for item in old.infolist():
            if item.filename.startswith("jni/"):
                continue
            new.writestr(item, old.read(item))
        for abi, library in native.items():
            new.write(library, f"jni/{abi}/libmaplibre.so")
    ns = "{http://maven.apache.org/POM/4.0.0}"
    ET.register_namespace("", ns[1:-1])
    pom = ET.parse(upstream_file(root, "pom"))
    project = pom.getroot()
    for key, value in {"groupId": "nz.bushline.native", "artifactId": "maplibre-android", "version": version}.items():
        project.find(ns + key).text = value
    project.find(ns + "name").text = "Bushline MapLibre Native with libavif, dav1d and libyuv"
    pom.write(output / f"{base}.pom", encoding="utf-8", xml_declaration=True)
    (output / "sources.json").write_text(json.dumps(PINS, indent=2) + "\n")
    print(f"Built {aar}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=Path.home() / ".cache/bushline-native-avif")
    parser.add_argument("--sdk", type=Path, default=Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Android/Sdk"))))
    parser.add_argument("--jobs", type=int, default=4)
    parser.add_argument("--abi", choices=ABIS, action="append", help="Build one ABI for iteration; packaging requires both")
    args = parser.parse_args()
    if not 1 <= args.jobs <= 4:
        parser.error("--jobs must be 1..4")
    root = args.cache.resolve()
    ndk = args.sdk.resolve() / "ndk" / PINS["ndk"]
    if not (ndk / "build/cmake/android.toolchain.cmake").is_file():
        parser.error(f"Install NDK {PINS['ndk']} using sdkmanager")
    for executable in ("git", "meson", "ninja", "cmake", "nasm"):
        if not shutil.which(executable):
            parser.error(f"Missing build tool: {executable}")
    sources = {name: fetch_source(root, name) for name in SOURCES}
    run("git", "-C", sources["maplibre"], "submodule", "update", "--init", "--recursive", "--force", "--depth", "1",
        "--jobs", args.jobs, "--", *["vendor/" + name for name in SUBMODULES])
    shutil.copy2(HERE / "image.cpp", sources["maplibre"] / "platform/android/src/image.cpp")
    for abi in args.abi or ABIS:
        dav1d = dav1d_build(root, sources["dav1d"], ndk, abi, args.jobs)
        native_build(root, ndk, abi, dav1d, args.jobs)
    native = {abi: root / "maplibre-build" / abi / "maplibre/libmaplibre.so" for abi in ABIS}
    complete = all(path.is_file() and (path.parent.parent / "recipe.sha256").is_file()
                   and (path.parent.parent / "recipe.sha256").read_text() == recipe_hash()
                   for path in native.values())
    if complete:
        package(root, native, ndk)
    else:
        print("ABI build complete; run both ABIs before packaging the app dependency")


if __name__ == "__main__":
    main()
