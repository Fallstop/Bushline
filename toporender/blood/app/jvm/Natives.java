package nz.bushline.app.topo;

// What the app's Kotlin declares, in Java, for there is no Kotlin compiler where the tests run. AppTest compares the two.

interface TopoSink {
    byte[] block(int source, int level, int tx, int ty, long offset, int length);
    void reject(int source, int level, int tx, int ty, byte[] bytes);
    void repaint();
    void detail(int value);
}

final class TopoNative {
    static native long create(TopoSink sink, long tileBytes, long cellBytes, float density, int sdk, String cacheDir);
    static native long newHost(long handle);
    static native long checkBlocks(byte[] head, byte[][] blocks);
    static native void setOffline(long handle, boolean offline);
    static native boolean setPack(long handle, int slot, int source, byte[] head, double maxUpp);
    static native void setMoving(long handle, boolean moving);
    static native void retry(long handle);
    static native double[] stats(long handle);
    static native void destroy(long handle);
    static native long[] tilesIn(byte[] head, double west, double south, double east, double north);
    static native long[] tilesUnder(byte[] head, double[] coordinates);
    static native double[] tripOutline(double[] coordinates);
    static native boolean logging();
}

final class NetNative {
    static native long open(byte[] head);
    static native void begin(long handle, double fromLat, double fromLon, double toLat, double toLon);
    static native boolean insert(long handle, int tile, byte[] block);
    static native byte[] step(long handle);
    static native byte[] snap(long handle, double lat, double lon, double within);
    static native void close(long handle);
}

final class ZstdNative {
    static native boolean unpack(byte[] frame, byte[] out);
}

final class WatchNative {
    static native long openKit(byte[] head);
    static native boolean begin(long kit, int level);
    static native int[] needs(long kit, int x, int y);
    static native int add(long kit, int tx, int ty, byte[] block);
    static native byte[] tile(long kit, int x, int y);
    static native void close(long kit);
}
