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
# Files of this recipe that replace MapLibre's own, by path in its tree.
OVERLAYS = {"image.cpp": "platform/android/src/image.cpp", "version-script.in": "platform/android/version-script.in"}
# Small edits to MapLibre's sources: path, the upstream text, its replacement. Neither text may contain
# the other, so a tree is in exactly one state or is refused.
EDITS = [
    # The vector Topo renderer (wgpu) shares MapLibre's Vulkan device and needs Vulkan 1.1, which
    # Android 13 guarantees.
    ("src/mln/vulkan/renderer_backend.cpp",
     '"maplibre-native", 1, "maplibre-native", 1, VK_API_VERSION_1_0)',
     '"maplibre-native", 1, "maplibre-native", 1, VK_API_VERSION_1_1)'),
    # 13.7.1 marks every fill and line layer's paint vertex data as changed on every frame, although
    # setting pattern parameters writes none of it, so each such buffer was made and compared again
    # per frame: over a third of the render thread while panning (docs/app-performance.md). Upstream
    # removed the same line after 13.7.1 (maplibre-native #4765).
    ("src/mln/renderer/paint_property_binder.hpp",
     "->setPatternParameters(posA, posB, crossfade), 0)...});\n"
     "        interleavedVertexBuffer.sharedVertexVector->updateModified(true);\n    }\n",
     "->setPatternParameters(posA, posB, crossfade), 0)...});\n    }\n"),
    # Mapbox Terrain-RGB uses alpha 0 for no-data. Android's premultiplied
    # transparent black would otherwise draw a 10 km cliff at each coastline.
    # Correct it as the renderer copies the interior, before border backfill.
    # RGBA8 is little-endian on both supported ABIs. 0 m = 100000 = 01 86 A0.
    ("src/mln/geometry/dem_data.cpp",
     "        memcpy(dest, source, dim * 4);",
     """        if (encoding == Tileset::RasterEncoding::Mapbox) {
            static_assert(__BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__);
            constexpr uint32_t sea = 0xffa08601u;
            for (int32_t x = 0; x < dim; ++x) {
                dest[x] = (source[x] >> 24) == 255 ? source[x] : sea;
            }
        } else {
            memcpy(dest, source, dim * sizeof(uint32_t));
        }"""),
    # A new custom source owns a new immutable loader. Reusing a pyramid when
    # only the zoom range matches leaves tiles bound to the previous provider.
    # RenderCustomVectorSource asks only when the impl actually changes.
    ("src/mln/style/sources/custom_vector_source_impl.cpp",
     "return zoomRange != other.zoomRange || bool(loaderRef) != bool(other.loaderRef);",
     "return this != &other;"),
]
RECIPE = ("pins.json", "CMakeLists.txt", "image.cpp", "version-script.in", "topo_host.cpp", "build.py")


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
    allowed = set(OVERLAYS.values()) | {path for path, _, _ in EDITS} if name == "maplibre" else set()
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
    return hashlib.sha256(b"".join((HERE / name).read_bytes() for name in RECIPE)).hexdigest()


def put(source, target):
    """Copy when the contents differ, with a new modification time: a copy that kept an older checkout's would not be rebuilt."""
    if not target.is_file() or target.read_bytes() != source.read_bytes():
        shutil.copyfile(source, target)


def apply_recipe(source):
    """Put the recipe's overlays and edits into the pinned MapLibre tree; safe to repeat."""
    for name, path in OVERLAYS.items():
        put(HERE / name, source / path)
    for path, upstream, ours in EDITS:
        text = (source / path).read_text()
        if ours not in text:
            if text.count(upstream) != 1:
                raise RuntimeError(f"{path} no longer has the line this recipe edits")
            (source / path).write_text(text.replace(upstream, ours))


def verify_recipe(source):
    for name, path in OVERLAYS.items():
        if (source / path).read_bytes() != (HERE / name).read_bytes():
            raise RuntimeError(f"Cached MapLibre {path} differs from the build recipe overlay")
    for path, upstream, ours in EDITS:
        text = (source / path).read_text()
        if ours not in text or upstream in text:
            raise RuntimeError(f"Cached MapLibre {path} lacks the build recipe edit")


def cmake_source(root):
    """
    The CMake project, copied into the cache: a build directory is tied to its source directory, so
    configuring from this checkout would stop every other worktree building in the same cache.
    """
    source = root / "recipe"
    source.mkdir(parents=True, exist_ok=True)
    for name in ("CMakeLists.txt", "topo_host.cpp"):
        put(HERE / name, source / name)
    return source


def native_build(root, ndk, abi, dav1d, jobs):
    build = root / "maplibre-build" / abi
    source = cmake_source(root)
    cache = build / "CMakeCache.txt"
    # A build directory configured from a checkout (as this recipe once did) is configured again from
    # the cache's copy; its objects are kept, since their commands do not change.
    if cache.is_file() and f"CMAKE_HOME_DIRECTORY:INTERNAL={source}\n" not in cache.read_text():
        cache.unlink()
        shutil.rmtree(build / "CMakeFiles", ignore_errors=True)
    run("cmake", "-G", "Ninja", "-S", source, "-B", build,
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
        exported = subprocess.check_output([nm, "--defined-only", "--dynamic", library], text=True)
        if " T bushline_topo_host_new" not in exported:
            raise RuntimeError(f"Native {abi} library does not export the vector Topo layer host")


def package(root, native, ndk):
    for name in SOURCES:
        verify_clean_source(root / "src" / name, name)
    verify_recipe(root / "src/maplibre")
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
    apply_recipe(sources["maplibre"])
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
