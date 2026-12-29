# OkHttp, kotlinx.serialization and coroutines ship their own R8 rules inside their jars.

# The rules for MapLibre Native are made from the library itself: mapLibreKeepRules in build.gradle.kts.

# Crash traces stay readable with the mapping file kept beside each release.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# The vector Topo renderer finds these by name over JNI.
-keepclasseswithmembernames class nz.bushline.app.topo.TopoNative { native <methods>; }
-keep interface nz.bushline.app.topo.TopoSink { *; }
-keepclassmembers class * implements nz.bushline.app.topo.TopoSink { byte[] block(int, int, int, int, long, int); void reject(int, int, int, int, byte[]); void repaint(); void detail(int); }
