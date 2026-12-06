# Android WebRTC native library

The APK includes an Android build of OpenCollab's libdatachannel Java JNI
library for use by the Geyser plugin. It matches the JNI source shipped in
Geyser-Spigot 2.12.1 build 1318.

- [libdatachannel-java source](https://github.com/opencollab-incubator/libdatachannel-java/tree/fd6ffdd9c5a43453d035fef19810e41421df645e)
- [libdatachannel source and pinned dependencies](https://github.com/opencollab-incubator/libdatachannel/tree/1fe8a3886661d8a87036a1e90098dc765d201c7d)
- [Mbed TLS source](https://github.com/Mbed-TLS/mbedtls/tree/0bebf8b8c7f07abe3571ded48a11aa907a1ffb20)
- [Android NDK sources and notices](https://android.googlesource.com/platform/ndk/)

The native library was built using Android NDK 27.2.12479018 for Android API 26
with flexible page sizes, a static C++ runtime, and static Mbed TLS 3.6.6.
The Mbed TLS build enables `MBEDTLS_SSL_DTLS_SRTP` via `scripts/config.py`.
The JNI is generated with `tel.schich:jni-access-generator:1.2.3` and built
from `jni/CMakeLists.txt` with `USE_MBEDTLS=ON`.
