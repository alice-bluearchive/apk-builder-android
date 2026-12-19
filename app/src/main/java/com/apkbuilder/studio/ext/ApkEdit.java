package com.apkbuilder.studio.ext;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * APK 条目的内存编辑模型（给扩展的 {@link ExtensionHost.ApkOptimizer} 用）。
 *
 * 打开原 APK 只记条目表（名字 → ZipEntry），优化器用 remove / put / rename 记录改动，
 * 最后 {@link #writeTo(File)} 按原顺序重写 zip：
 *   - 没动过的条目流式拷贝，保留原来的 STORED / DEFLATED；
 *   - STORED 条目（resources.arsc、.so 等）重写时重新算 CRC 和未压缩大小；
 *   - 新条目默认 deflate，putEntry(..., false) 可以强制 STORED。
 * 这里不碰签名 —— 条目一变签名就失效，由宿主流水线做 zipalign + 重新签名。
 *
 * 纯 java.util.zip 实现，不依赖 Android，可以在主机上直接单测。
 */
public final class ApkEdit implements ExtensionHost.ApkContext, Closeable {

    /** 单次 readEntry 的上限，防止优化器一把读爆内存 */
    private static final long MAX_READ = 16L * 1024 * 1024;

    private final File apk;
    private final File projectRoot;
    private final ZipFile zip;
    private final LinkedHashMap<String, ZipEntry> orig = new LinkedHashMap<>();
    private final LinkedHashMap<String, Put> puts = new LinkedHashMap<>();
    private final Set<String> removed = new HashSet<>();
    private final List<String> logs = new ArrayList<>();
    private int logCursor;

    private static final class Put {
        final byte[] data;
        final boolean store;

        Put(byte[] data, boolean store) {
            this.data = data;
            this.store = store;
        }
    }

    /** 一个优化器执行前的状态快照：抛异常时整份回滚，避免半截改动留在 APK 里 */
    public static final class Snapshot {
        final LinkedHashMap<String, Put> puts;
        final Set<String> removed;

        Snapshot(LinkedHashMap<String, Put> puts, Set<String> removed) {
            this.puts = puts;
            this.removed = removed;
        }
    }

    public ApkEdit(File apk, File projectRoot) throws IOException {
        this.apk = apk;
        this.projectRoot = projectRoot;
        this.zip = new ZipFile(apk);
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            orig.put(e.getName(), e);
        }
    }

    public Snapshot snapshot() {
        return new Snapshot(new LinkedHashMap<>(puts), new HashSet<>(removed));
    }

    public void restore(Snapshot s) {
        puts.clear();
        puts.putAll(s.puts);
        removed.clear();
        removed.addAll(s.removed);
    }

    /** 取走自上次调用以来 {@link #log(String)} 写入的日志 */
    public List<String> drainLogs() {
        List<String> out = new ArrayList<>(logs.subList(logCursor, logs.size()));
        logCursor = logs.size();
        return out;
    }

    public boolean isModified() {
        return !puts.isEmpty() || !removed.isEmpty();
    }

    /* ==================== ExtensionHost.ApkContext ==================== */

    @Override
    public File getProjectRoot() {
        return projectRoot;
    }

    @Override
    public String getApkName() {
        return apk.getName();
    }

    @Override
    public String[] entryNames() {
        TreeSet<String> names = new TreeSet<>();
        for (String n : orig.keySet()) if (!removed.contains(n)) names.add(n);
        names.addAll(puts.keySet());
        return names.toArray(new String[0]);
    }

    @Override
    public long entrySize(String name) {
        if (name == null) return -1;
        Put p = puts.get(name);
        if (p != null) return p.data.length;
        if (removed.contains(name)) return -1;
        ZipEntry e = orig.get(name);
        if (e == null) return -1;
        return e.getSize() >= 0 ? e.getSize() : e.getCompressedSize();
    }

    @Override
    public byte[] readEntry(String name) {
        if (name == null) return null;
        Put p = puts.get(name);
        if (p != null) return p.data.clone();
        if (removed.contains(name)) return null;
        ZipEntry e = orig.get(name);
        if (e == null || e.isDirectory()) return null;
        if (e.getSize() > MAX_READ) return null;
        try (InputStream in = zip.getInputStream(e)) {
            return readAll(in, (int) Math.min(Integer.MAX_VALUE, MAX_READ + 1));
        } catch (IOException ex) {
            return null;
        }
    }

    @Override
    public boolean removeEntry(String name) {
        if (name == null || name.isEmpty() || protectedEntry(name)) return false;
        boolean had = false;
        if (puts.remove(name) != null) had = true;
        if (orig.containsKey(name) && removed.add(name)) had = true;
        return had;
    }

    @Override
    public boolean putEntry(String name, byte[] data) {
        if (name == null || name.isEmpty() || data == null) return false;
        ZipEntry oe = orig.get(name);
        boolean store = oe != null && oe.getMethod() == ZipEntry.STORED && !name.endsWith("/");
        return putEntry(name, data, !store);
    }

    @Override
    public boolean putEntry(String name, byte[] data, boolean compress) {
        if (name == null || name.isEmpty() || data == null) return false;
        boolean store = !compress || name.endsWith("/");
        puts.put(name, new Put(data, store));
        removed.remove(name);
        return true;
    }

    @Override
    public boolean renameEntry(String from, String to) {
        if (from == null || to == null || from.isEmpty() || to.isEmpty() || from.equals(to)) return false;
        if (protectedEntry(from)) return false;
        byte[] data = readEntry(from);
        if (data == null) return false;
        Put pf = puts.get(from);
        ZipEntry oe = orig.get(from);
        boolean store = pf != null ? pf.store : (oe != null && oe.getMethod() == ZipEntry.STORED);
        putEntry(to, data, !store);
        puts.remove(from);
        if (orig.containsKey(from)) removed.add(from);
        return true;
    }

    @Override
    public void log(String msg) {
        if (msg != null) logs.add(msg);
    }

    /** 这些条目是 APK 的骨架，删/改名直接装不上，一律拒绝 */
    public static boolean protectedEntry(String name) {
        if (name == null) return false;
        if (name.equals("AndroidManifest.xml") || name.equals("resources.arsc")) return true;
        String low = name.toLowerCase(Locale.ROOT);
        return low.matches("classes\\d*\\.dex");
    }

    /* ==================== 写出 ==================== */

    /**
     * 把修改后的 APK 写到 out（先写 out.tmp 再改名，避免留下半成品）。
     * 保持原条目顺序；没改过的条目原样流式拷贝（保留 STORED / DEFLATED）。
     */
    public void writeTo(File out) throws IOException {
        File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
        File parent = tmp.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        byte[] buf = new byte[64 * 1024];
        try (ZipOutputStream zout = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            Set<String> written = new HashSet<>();
            for (Map.Entry<String, ZipEntry> me : orig.entrySet()) {
                String name = me.getKey();
                if (removed.contains(name)) continue;
                ZipEntry oe = me.getValue();
                if (puts.containsKey(name)) {
                    writePut(zout, name, puts.get(name));
                } else if (oe.isDirectory() || name.endsWith("/")) {
                    ZipEntry ne = new ZipEntry(name);
                    ne.setMethod(ZipEntry.STORED);
                    ne.setSize(0);
                    ne.setCompressedSize(0);
                    ne.setCrc(0);
                    zout.putNextEntry(ne);
                    zout.closeEntry();
                } else if (oe.getMethod() == ZipEntry.STORED) {
                    ZipEntry ne = new ZipEntry(name);
                    ne.setMethod(ZipEntry.STORED);
                    long size = oe.getSize() >= 0 ? oe.getSize() : 0;
                    long crc = oe.getCrc();
                    if (crc < 0 || size == 0) {
                        /* 个别 zip 条目头不带 size/crc，只能扫一遍再拷贝 */
                        crc = crcOf(zip.getInputStream(oe));
                    }
                    ne.setSize(size);
                    ne.setCompressedSize(size);
                    ne.setCrc(crc);
                    zout.putNextEntry(ne);
                    try (InputStream in = zip.getInputStream(oe)) {
                        int n;
                        while ((n = in.read(buf)) > 0) zout.write(buf, 0, n);
                    }
                    zout.closeEntry();
                } else {
                    ZipEntry ne = new ZipEntry(name);
                    ne.setMethod(ZipEntry.DEFLATED);
                    zout.putNextEntry(ne);
                    try (InputStream in = zip.getInputStream(oe)) {
                        int n;
                        while ((n = in.read(buf)) > 0) zout.write(buf, 0, n);
                    }
                    zout.closeEntry();
                }
                written.add(name);
            }
            /* 新加的 / 改名出来的条目按 put 顺序补在后面 */
            for (Map.Entry<String, Put> me : puts.entrySet()) {
                if (written.contains(me.getKey())) continue;
                writePut(zout, me.getKey(), me.getValue());
            }
        }
        //noinspection ResultOfMethodCallIgnored
        out.delete();
        if (!tmp.renameTo(out)) {
            copyFile(tmp, out);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static void writePut(ZipOutputStream zout, String name, Put p) throws IOException {
        ZipEntry ne = new ZipEntry(name);
        if (p.store) {
            ne.setMethod(ZipEntry.STORED);
            ne.setSize(p.data.length);
            ne.setCompressedSize(p.data.length);
            CRC32 crc = new CRC32();
            crc.update(p.data);
            ne.setCrc(crc.getValue());
        } else {
            ne.setMethod(ZipEntry.DEFLATED);
        }
        zout.putNextEntry(ne);
        zout.write(p.data);
        zout.closeEntry();
    }

    private static long crcOf(InputStream in) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buf = new byte[64 * 1024];
        int n;
        try (InputStream s = in) {
            while ((n = s.read(buf)) > 0) crc.update(buf, 0, n);
        }
        return crc.getValue();
    }

    private static void copyFile(File from, File to) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(from));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(to))) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static byte[] readAll(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bo.size() + n > cap) throw new IOException("entry too large");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    @Override
    public void close() {
        try {
            zip.close();
        } catch (IOException ignored) {
        }
    }
}
