# OkHttp, kotlinx.serialization and coroutines ship their own R8 rules inside their jars.

# MapLibre Native's C++ side (jni.hpp) finds Java classes, fields, constructors and callbacks by name.
# The AAR's consumer rules cover only a few of them, so keep the SDK's Java surface whole rather than
# discover a stripped callback in the field (measured: 0.57 MB more dex; docs/release.md).
-keep class org.maplibre.android.** { *; }
-keep interface org.maplibre.android.** { *; }

# Crash traces stay readable with the mapping file kept beside each release.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# The vector Topo renderer finds these by name over JNI.
-keepclasseswithmembernames class nz.bushline.app.topo.TopoNative { native <methods>; }
-keep interface nz.bushline.app.topo.TopoSink { *; }
-keepclassmembers class * implements nz.bushline.app.topo.TopoSink { byte[] block(int, int, int, int, long, int); void reject(int, int, int, int, byte[]); void repaint(); void detail(int); }
