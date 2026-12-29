import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Calls exports.blood with every kind of value the app passes, and lets it call a layer's sink from threads of its own. Then
 * writes the files that AppTest wants into a folder.
 */
public final class JniTest {
    static native byte[] bytes(byte[] from);
    static native double[] halves(double[] from);
    static native long[] longs(int count);
    static native int[] lengths(byte[][] arrays);
    static native byte[] utf8(String text);
    static native double mixed(long a, float b, int c, double d, boolean on);
    static native int pick(int at);
    static native int send(Object sink, int threads, int count);
    static native byte[] file(String name);

    private static int wrong = 0;

    private static void same(String what, Object got, Object wanted) {
        if (got.equals(wanted)) return;
        wrong++;
        System.err.println(what + ": got " + got + ", wanted " + wanted);
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        values();
        traps();
        threads();
        if (wrong > 0) System.exit(1);
        for (String name : new String[] {"pack", "network", "plain", "frame"}) Files.write(Path.of(args[1], name), file(name));
        System.out.println("The library and Java understand each other.");
    }

    private static void values() {
        same("bytes", Arrays.toString(bytes(new byte[] {0, 1, 127, -128, -1})), "[1, 2, -128, -127, 0]");
        same("no bytes", bytes(new byte[0]).length, 0);
        same("null bytes", bytes(null) == null, true);
        same("doubles", Arrays.toString(halves(new double[] {1.0, -0.5, 1e300})), "[0.5, -0.25, 5.0E299]");
        same("null doubles", halves(null) == null, true);
        same("too many doubles", halves(new double[4]) == null, true);
        same("longs", Arrays.toString(longs(3)), "[0, -5000000000, -10000000000]");
        same("no longs", longs(0).length, 0);
        same("arrays", Arrays.toString(lengths(new byte[][] {new byte[3], null, new byte[0]})), "[3, -1, 0]");
        for (String text : new String[] {"", "plain", "/data/k\u0101ka", "\ud83d\udc26 tui"}) {
            same("text", new String(utf8(text), StandardCharsets.UTF_8), text);
        }
        same("null text", utf8(null) == null, true);
        same("half a character", utf8("\ud83d") == null, true);
        same("arguments", mixed(1L << 40, 0.5f, -3, 0.25, true), (1L << 40) + 0.5 - 3 + 0.25 + 1000);
        same("arguments, off", mixed(-1, 0, 0, 0, false), -1.0);
    }

    /** A call that traps answers 0, and the library goes on. */
    private static void traps() {
        same("in range", pick(2), 30);
        for (int i = 0; i < 1000; i++) same("out of range", pick(4 + i), 0);
        same("after traps", pick(3), 40);
    }

    /** As the app's TopoSink. Each tile has the numbers that `send` makes, or a call has mixed them up. */
    static final class Sink {
        final AtomicLong good = new AtomicLong();
        final long[] statuses = new long[10];
        final AtomicLong mixed = new AtomicLong();
        final Set<String> callers = new ConcurrentSkipListSet<>();
        /** Arrays that a thread still held when it had done its last. */
        final AtomicLong held = new AtomicLong();
        final ThreadLocal<List<WeakReference<byte[]>>> given = ThreadLocal.withInitial(ArrayList::new);
        final ThreadLocal<Integer> next = ThreadLocal.withInitial(() -> 0);
        final int count;
        final CountDownLatch left;

        Sink(int threads, int count) {
            this.count = count;
            left = new CountDownLatch(threads * count);
        }

        private void check(int source, int level, int tx, int ty) {
            boolean mine = Thread.currentThread().getName().equals("test-" + source);
            if (!mine || level != next.get() || tx != -source || ty != Integer.MIN_VALUE + level) mixed.incrementAndGet();
        }

        byte[] block(int source, int level, int tx, int ty, long offset, int length) {
            callers.add(Thread.currentThread().getName() + (Thread.currentThread().isDaemon() ? " daemon" : ""));
            check(source, level, tx, ty);
            if (offset != 5_000_000_000L + level || length != 1000) mixed.incrementAndGet();
            if (level % 5 == 3) throw new IllegalStateException("cleared by the caller");
            if (level % 5 == 4) return null;
            byte[] block = new byte[level % 5 == 2 ? 999 : 1000];
            Arrays.fill(block, (byte) level);
            given.get().add(new WeakReference<>(block));
            return block;
        }

        void reject(int source, int level, int tx, int ty, byte[] bytes) {
            check(source, level, tx, ty);
            given.get().add(new WeakReference<>(bytes));
            byte[] whole = new byte[1000];
            Arrays.fill(whole, (byte) level);
            if (Arrays.equals(bytes, whole)) good.incrementAndGet();
            else if (bytes.length == 1) synchronized (statuses) { statuses[bytes[0]]++; }
            if (level % 7 == 0) throw new IllegalStateException("cleared by the caller too");
        }

        void detail(int value) {
            if (value != next.get()) mixed.incrementAndGet();
            if (value % 11 == 0) throw new IllegalStateException("and this");
        }

        void repaint() {
            int done = next.get() + 1;
            next.set(done);
            if (done == count) {
                System.gc();
                held.addAndGet(given.get().stream().filter(array -> array.get() != null).count());
            }
            left.countDown();
            if (done % 13 == 0) throw new IllegalStateException("and this");
        }
    }

    /** Threads that Java did not know call a sink, and never return to Java. The last lets go of it. */
    private static void threads() throws Exception {
        same("null for a sink", send(null, 1, 1), -1);
        same("an object that is no sink", send("no sink", 1, 1), -1);
        WeakReference<Sink> sink = called();
        for (int i = 0; i < 200 && !sink.refersTo(null); i++) {
            System.gc();
            Thread.sleep(10);
        }
        same("the sink was let go of", sink.refersTo(null), true);
    }

    private static WeakReference<Sink> called() throws Exception {
        int threads = 4, count = 5000;
        Sink sink = new Sink(threads, count);
        same("threads started", send(sink, threads, count), threads);
        same("all told", sink.left.await(60, TimeUnit.SECONDS), true);
        same("arguments mixed up", sink.mixed.get(), 0L);
        same("whole blocks", sink.good.get(), threads * count * 2 / 5L);
        // 0 for an exception, 8 for a wrong length, 9 for null.
        same("statuses", Arrays.toString(sink.statuses), "[4000, 0, 0, 0, 0, 0, 0, 0, 4000, 4000]");
        same("arrays held", sink.held.get(), 0L);
        same("names in Java", sink.callers.toString(), "[test-0 daemon, test-1 daemon, test-2 daemon, test-3 daemon]");
        for (int i = 0; i < 200 && !running().isEmpty(); i++) Thread.sleep(10);
        same("threads left", running().toString(), "[]");
        for (Thread t : Thread.getAllStackTraces().keySet()) same("known to Java", t.getName().startsWith("test-"), false);
        return new WeakReference<>(sink);
    }

    /** The system's names of the library's threads. */
    private static Set<String> running() {
        Set<String> names = new TreeSet<>();
        for (File thread : new File("/proc/self/task").listFiles()) {
            try {
                String name = Files.readString(new File(thread, "comm").toPath()).trim();
                if (name.startsWith("test-")) names.add(name);
            } catch (IOException gone) {
                // It ended in the meantime.
            }
        }
        return names;
    }
}
