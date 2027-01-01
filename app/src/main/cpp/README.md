# Native libraries in this module

Four native libraries end up in the APK. Only one of them is built by this
project's own CMake root (`CMakeLists.txt`, referenced from
`app/build.gradle`'s `externalNativeBuild`):

| Library | How it gets into the APK | Source in this repo? |
| --- | --- | --- |
| `libmp_capstone_jni.so` | Built here, every build, from `capstone-jni/` and the vendored `capstone/` tree. | Yes |
| `libmpio.so` | Built by the Gradle `buildMpioNative` task (see `tools/build-mpio.py`), not by this CMake root. | Yes (`mpio/mpio.c`) |
| `libmp_zstd.so` | **Prebuilt only.** One `.so` per ABI under `src/main/jniLibs/<abi>/`; AGP packages it automatically because it lives under `jniLibs`. | No |
| `libmp_aapt2_jni.so` | **Prebuilt only.** Same mechanism as `libmp_zstd.so`. | No |

## Updating `libmp_zstd.so` or `libmp_aapt2_jni.so`

CAUTION: Editing a `.so` file directly is not possible. These two libraries
have no buildable source in this repo, so there is nothing in this project's
own build to change. If you need a different build (a security fix, a new
zstd version, a different AAPT2 wrapper), you must produce a new `.so` for
each of the four ABIs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) outside
this repo, then replace the matching files under
`src/main/jniLibs/<abi>/libmp_zstd.so` or
`src/main/jniLibs/<abi>/libmp_aapt2_jni.so`.

- `libmp_zstd.so` wraps [zstd](https://github.com/facebook/zstd) (see that
  project's own build instructions for an Android NDK cross-build).
- `libmp_aapt2_jni.so` is a small JNI wrapper that `dlopen()`s the AAPT2 PIE
  binary downloaded at runtime and calls its `main()` in a forked child; it
  does not itself contain AAPT2's code.

An earlier version of this repo vendored buildable C source for both
(`zstd_bridge.c`, the `zstd/` tree, and `aapt2_jni.c`), built only for ABIs
missing a prebuilt `.so`. That source was removed because it was never
actually exercised in any build here (a prebuilt already existed for all
four ABIs, so the "build from source" branch was permanently dead code) and
its presence implied, misleadingly, that editing it would change the
shipped library. Do not re-add vendored source for these two libraries
without also removing the prebuilt `.so` it is meant to replace, or the new
source will again be silently unused.
