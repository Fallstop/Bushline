package nz.bushline.app.topo;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Makes every call that the app's Kotlin does on the library it loads, with files whose answers are known. */
public final class AppTest {
    private static int wrong = 0;

    private static synchronized void same(String what, Object got, Object wanted) {
        if (got.equals(wanted)) return;
        wrong++;
        System.err.println(what + ": got " + got + ", wanted " + wanted);
    }

    private static void near(String what, double got, double wanted, double by) {
        if (!(Math.abs(got - wanted) <= by)) same(what, got, wanted);
    }

    /** The library, the folder of the files, and that of the Kotlin. */
    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        Path files = Path.of(args[1]), kotlin = Path.of(args[2]);
        declarations(kotlin);
        Packs packs = new Packs(files.resolve("pack"));
        Ways ways = new Ways(files.resolve("network"));
        layer(packs);
        packs.lists();
        packs.blocks();
        packs.watch();
        ways.way();
        ways.odd();
        frames(Files.readAllBytes(files.resolve("plain")), Files.readAllBytes(files.resolve("frame")));
        together(packs, ways);
        if (wrong > 0) System.exit(1);
        System.out.println("The app's calls are answered.");
    }

    /** Natives.java has what the Kotlin does. A method that only one of them has would fail in the app alone. */
    private static void declarations(Path kotlin) throws IOException {
        for (Class<?> of : List.of(TopoNative.class, NetNative.class, WatchNative.class, ZstdNative.class, TopoSink.class)) {
            boolean sink = of == TopoSink.class;
            String text = Files.readString(kotlin.resolve((sink ? "TopoNative" : of.getSimpleName()) + ".kt"));
            if (sink) text = text.substring(text.indexOf("interface TopoSink {"), text.indexOf("\n}", text.indexOf("interface TopoSink {")));
            TreeSet<String> theirs = new TreeSet<>(), ours = new TreeSet<>();
            Matcher m = Pattern.compile((sink ? "" : "external (?:override )?") + "fun (\\w+)\\(([^)]*)\\)(?:: ([\\w<>]+))?").matcher(text);
            while (m.find()) {
                List<String> types = new ArrayList<>();
                for (String p : m.group(2).split(", ")) if (!p.isEmpty()) types.add(java(p.split(": ")[1]));
                theirs.add(java(m.group(3)) + " " + m.group(1) + types);
            }
            for (Method f : of.getDeclaredMethods()) {
                if (!Modifier.isNative(f.getModifiers()) && !sink) continue;
                ours.add(f.getReturnType().getSimpleName() + " " + f.getName() + Arrays.stream(f.getParameterTypes()).map(Class::getSimpleName).toList());
            }
            same(of.getSimpleName(), ours, theirs);
        }
    }

    private static String java(String kotlin) {
        if (kotlin == null) return "void";
        String plain = kotlin.replace("?", "");
        Map<String, String> arrays = Map.of("ByteArray", "byte[]", "IntArray", "int[]", "LongArray", "long[]", "DoubleArray", "double[]", "Array<ByteArray>", "byte[][]");
        return List.of("String", "TopoSink").contains(plain) ? plain : arrays.getOrDefault(plain, plain.toLowerCase());
    }

    private static final class Quiet implements TopoSink {
        public byte[] block(int source, int level, int tx, int ty, long offset, int length) { return null; }
        public void reject(int source, int level, int tx, int ty, byte[] bytes) {}
        public void repaint() {}
        public void detail(int value) {}
    }

    /** All but the drawing, which wants a device and MapLibre. The sink goes with the layers. */
    private static void layer(Packs p) throws Exception {
        WeakReference<TopoSink> sink = layers(p);
        for (int i = 0; i < 200 && !sink.refersTo(null); i++) {
            System.gc();
            Thread.sleep(10);
        }
        same("the sink was let go of", sink.refersTo(null), true);
    }

    private static WeakReference<TopoSink> layers(Packs p) {
        same("a layer without a sink", TopoNative.create(null, 1, 1, 1, 34, null), 0L);
        TopoSink sink = new Quiet();
        long layer = TopoNative.create(sink, 1 << 20, 1 << 20, 2.5f, 34, "/nowhere"), spare = TopoNative.create(sink, -1, -1, 2.5f, 34, null);
        same("layers", layer != 0 && spare != 0 && layer != spare, true);
        TopoNative.destroy(spare);
        same("numbers", Arrays.toString(TopoNative.stats(layer)), Arrays.toString(new double[11]));
        same("a pack", TopoNative.setPack(layer, 0, 7, p.head, 0), true);
        same("an overview", TopoNative.setPack(layer, 1, 8, p.head, 120.5), true);
        same("no overview", TopoNative.setPack(layer, 1, 0, null, 0), true);
        same("another slot", TopoNative.setPack(layer, 2, 7, p.head, 0) || TopoNative.setPack(layer, -1, 7, null, 0), false);
        same("no pack", TopoNative.setPack(layer, 0, 7, new byte[] {1, 2, 3}, 0) || TopoNative.setPack(layer, 0, 7, new byte[0], 0), false);
        TopoNative.setMoving(layer, true);
        TopoNative.setOffline(layer, true);
        TopoNative.retry(layer);
        same("a host without MapLibre", TopoNative.newHost(layer), 0L);
        same("timings", TopoNative.logging(), false);
        for (long gone : new long[] {spare, 0, layer}) {
            TopoNative.destroy(gone);
            TopoNative.destroy(gone);
            same("gone: numbers", TopoNative.stats(gone) == null, true);
            same("gone: a pack", TopoNative.setPack(gone, 0, 7, p.head, 0) || TopoNative.setPack(gone, 0, 7, null, 0), false);
            same("gone: a host", TopoNative.newHost(gone), 0L);
            TopoNative.setMoving(gone, false);
            TopoNative.setOffline(gone, false);
            TopoNative.retry(gone);
        }
        return new WeakReference<>(sink);
    }

    /** A frame fills an array of just its length, and no other. */
    private static void frames(byte[] plain, byte[] frame) {
        byte[] out = new byte[plain.length];
        same("a frame", ZstdNative.unpack(frame, out) && Arrays.equals(out, plain), true);
        for (int size : new int[] {0, 1, plain.length - 1, plain.length + 1}) same("a frame of another length", ZstdNative.unpack(frame, new byte[size]), false);
        byte[] bad = frame.clone();
        bad[bad.length / 2] ^= 0x55;
        for (byte[] other : new byte[][] {null, {}, {1, 2, 3}, plain, Arrays.copyOf(frame, frame.length - 1), bad}) same("no frame", ZstdNative.unpack(other, out), false);
        same("no array", ZstdNative.unpack(frame, null), false);
        same("the frame again", ZstdNative.unpack(frame, out) && Arrays.equals(out, plain), true);
    }

    /** The pack of files.blood: tiles 0/200/675 and 0/201/675, 8 km wide from longitude 173 east, and 1/100/337 over them. */
    private static final class Packs {
        final byte[] head;
        final byte[] block;
        final String west, east, both;

        Packs(Path file) throws IOException {
            byte[] all = Files.readAllBytes(file);
            int length = ByteBuffer.wrap(all, 8, 4).order(ByteOrder.LITTLE_ENDIAN).getInt(), size = (all.length - length) / 3;
            head = Arrays.copyOf(all, length);
            block = Arrays.copyOfRange(all, length, length + size);
            west = "0, 200, 675, " + length + ", " + size;
            east = "0, 201, 675, " + (length + size) + ", " + size;
            both = "1, 100, 337, " + (length + 2 * size) + ", " + size;
        }

        void lists() {
            same("tiles in a box", Arrays.toString(TopoNative.tilesIn(head, 173.02, -41.55, 173.05, -41.53)), "[" + west + ", " + both + "]");
            same("tiles in the world", Arrays.toString(TopoNative.tilesIn(head, 170, -44, 176, -39)), "[" + west + ", " + east + ", " + both + "]");
            same("tiles elsewhere", TopoNative.tilesIn(head, 175, -41, 176, -40).length, 0);
            same("tiles of no pack", TopoNative.tilesIn(new byte[12], 170, -44, 176, -39) == null && TopoNative.tilesIn(null, 170, -44, 176, -39) == null, true);
            double[] corner = {173.12, -41.56, 173.15, -41.56, 173.15, -41.53};
            same("tiles under a triangle", Arrays.toString(TopoNative.tilesUnder(head, corner)), "[" + east + ", " + both + "]");
            for (double[] bad : new double[][] {null, {}, {173, -41, 174}, {173, -41, 174, -41}, {Double.NaN, 0, 1, 1, 2, 2}, new double[1026]}) {
                same("tiles under nothing", TopoNative.tilesUnder(head, bad) == null, true);
            }
            same("tiles of no pack under", TopoNative.tilesUnder(null, corner) == null && TopoNative.tilesUnder(new byte[12], corner) == null, true);
            // Two legs at a right angle, with a gap between them.
            double[] ring = TopoNative.tripOutline(new double[] {173, -41, 173, -42, Double.NaN, Double.NaN, 173, -42, 174, -42});
            same("an outline", ring != null && ring.length >= 10 && ring.length % 2 == 0, true);
            if (ring != null) for (int i = 0; i < ring.length; i += 2) same("the outline's corner", ring[i] > 172.9 && ring[i] < 174.1 && ring[i + 1] > -42.1 && ring[i + 1] < -40.9, true);
            for (double[] bad : new double[][] {null, {}, {173, -41}, {173, -41, 173}, {173, -41, 173.001, -41}, {10, 50, 11, 51}, new double[2400002]}) {
                same("no outline", TopoNative.tripOutline(bad) == null, true);
            }
        }

        void blocks() {
            byte[] bad = block.clone();
            bad[bad.length / 2] ^= 0x55;
            same("blocks", TopoNative.checkBlocks(head, new byte[][] {block, bad, block, {}, block}), 0b01010L);
            byte[][] many = new byte[32][];
            Arrays.fill(many, new byte[] {1, 2, 3});
            same("32 blocks", TopoNative.checkBlocks(head, many), 0xffffffffL);
            same("33 blocks", TopoNative.checkBlocks(head, new byte[33][0]), -1L);
            same("the head alone", TopoNative.checkBlocks(head, new byte[0][]), 0L);
            same("a null block", TopoNative.checkBlocks(head, new byte[][] {block, null}), -1L);
            same("no blocks", TopoNative.checkBlocks(head, null), -1L);
            same("no head", TopoNative.checkBlocks(null, new byte[][] {block}), -1L);
            same("a bad head", TopoNative.checkBlocks(Arrays.copyOf(head, head.length - 1), new byte[][] {block}), -1L);
        }

        void watch() {
            same("no kit", WatchNative.openKit(null) == 0 && WatchNative.openKit(new byte[] {1}) == 0, true);
            long kit = WatchNative.openKit(head);
            same("a kit", kit != 0, true);
            same("levels", WatchNative.begin(kit, 3) || WatchNative.begin(kit, -1), false);
            same("a level", WatchNative.begin(kit, 2), true);
            // 2 km in the midst of the western tile.
            int x = 783, y = 1361;
            same("needs", Arrays.toString(WatchNative.needs(kit, x, y)), "[200, 675]");
            same("too soon", WatchNative.tile(kit, x, y) == null, true);
            same("a block of no tile", WatchNative.add(kit, -201, 675, block), 8);
            same("a null block", WatchNative.add(kit, 200, 675, null), 0);
            same("a bad block", WatchNative.add(kit, 200, 675, new byte[] {1, 2, 3}), 6);
            same("a block", WatchNative.add(kit, 200, 675, block), 1);
            same("no needs", WatchNative.needs(kit, x, y).length, 0);
            same("plain paper", WatchNative.tile(kit, x, y).length, 0);
            same("open sea", WatchNative.tile(kit, 10, 10).length > 0, true);
            same("off the map", WatchNative.tile(kit, -1, 10) == null && WatchNative.tile(kit, 65536, 10) == null, true);
            WatchNative.close(kit);
            for (long gone : new long[] {kit, 0, 12345}) {
                WatchNative.close(gone);
                same("a closed kit", WatchNative.begin(gone, 0), false);
                same("a closed kit's needs", WatchNative.needs(gone, x, y).length, 0);
                same("a closed kit's block", WatchNative.add(gone, 200, 675, block), 0);
                same("a closed kit's tile", WatchNative.tile(gone, x, y) == null, true);
            }
        }
    }

    /** The network of files.blood: Ridge Track for 2 km east from longitude 173, then 500 m of road north. */
    private static final class Ways {
        static final double LAT = -41.5508, LON = 173.0012;
        final byte[] file;
        final byte[] head;

        Ways(Path path) throws IOException {
            file = Files.readAllBytes(path);
            head = Arrays.copyOf(file, ByteBuffer.wrap(file, 8, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        }

        /** Gives the network what it needs until it has an answer. */
        ByteBuffer talk(long network, boolean snap) {
            for (int round = 0; round < 10; round++) {
                ByteBuffer said = ByteBuffer.wrap(snap ? NetNative.snap(network, LAT, LON + 0.012, 400) : NetNative.step(network)).order(ByteOrder.LITTLE_ENDIAN);
                if (said.get(0) != 0) return said;
                said.get();
                for (int n = said.getInt(); n > 0; n--) {
                    int tile = said.getInt(), at = (int) said.getLong();
                    same("a tile", NetNative.insert(network, tile, Arrays.copyOfRange(file, at, at + said.getInt())), true);
                }
            }
            throw new IllegalStateException("the network always needs more");
        }

        void way() {
            long network = NetNative.open(head);
            same("a network", network != 0, true);
            same("no search", NetNative.step(network) == null, true);
            // From its western end to the road's northern one.
            NetNative.begin(network, LAT, LON, LAT + 0.0045, LON + 0.024);
            ByteBuffer way = talk(network, false);
            same("a way that follows the network", way.get() == 1 && way.get() == 1, true);
            near("its length", way.getDouble(), 2500, 10);
            List<String> runs = new ArrayList<>();
            for (int n = way.getInt(); n > 0; n--) {
                int kind = way.get(), flags = way.get();
                double metres = way.getDouble();
                byte[] name = new byte[way.getShort()];
                way.get(name);
                way.position(way.position() + 4 + 16 * way.getInt(way.position()));
                if (metres > 50) runs.add(kind + "/" + flags + " " + Math.round(metres / 50) * 50 + " " + new String(name, StandardCharsets.UTF_8));
            }
            same("its runs", runs.toString(), "[0/1 2000 Ridge Track, 6/1 500 ]");
            same("the end of the answer", way.remaining(), 0);
            same("asked again", NetNative.step(network) == null, true);

            ByteBuffer place = talk(network, true);
            same("a place", place.get() == 2 && place.get() == 1, true);
            near("its latitude", place.getDouble(), LAT, 0.0001);
            near("its longitude", place.getDouble(), LON + 0.012, 1e-6);
            byte[] none = NetNative.snap(network, LAT, LON + 0.012, 0);
            same("no place", none[0] == 2 && none[1] == 0, true);
            NetNative.close(network);
        }

        void odd() {
            same("no network", NetNative.open(null) == 0 && NetNative.open(new byte[0]) == 0 && NetNative.open(Arrays.copyOf(head, head.length - 1)) == 0, true);
            long network = NetNative.open(head);
            for (byte[] block : new byte[][] {null, {}, {1, 2, 3}, head}) {
                for (int tile : new int[] {0, -1, 1000, Integer.MIN_VALUE}) same("no block", NetNative.insert(network, tile, block), false);
            }
            NetNative.close(network);
            for (long gone : new long[] {network, 0, 12345}) {
                NetNative.close(gone);
                NetNative.begin(gone, LAT, LON, LAT, LON);
                same("a closed network", NetNative.step(gone) == null && NetNative.snap(gone, LAT, LON, 400) == null, true);
                same("a closed network's block", NetNative.insert(gone, 0, new byte[3]), false);
            }
        }
    }

    /** Everything at once from several threads: the same answers, and one network closed under those who use it. */
    private static void together(Packs p, Ways w) throws Exception {
        long shared = NetNative.open(w.head);
        byte[] wanted = w.talk(shared, true).array();
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 6; t++) {
            boolean closes = t == 0;
            Thread thread = new Thread(() -> {
                for (int i = 0; i < 60; i++) {
                    p.lists();
                    p.blocks();
                    p.watch();
                    w.way();
                    if (closes && i == 40) NetNative.close(shared);
                    byte[] got = NetNative.snap(shared, Ways.LAT, Ways.LON + 0.012, 400);
                    if (i < 5 || got != null) same("the same place", Arrays.equals(got, wanted), true);
                    if (closes && i >= 40) same("closed for all", got == null, true);
                }
            });
            thread.setUncaughtExceptionHandler((at, why) -> same("a thread", why.toString(), ""));
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) thread.join();
    }
}
