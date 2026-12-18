package com.apkbuilder.studio.toolchain;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * 纯 Java 的 .deb 解包器：Termux 的 openjdk-17 / 21 / 25 都是 ar 容器 + data.tar.xz。
 *
 * 为什么不调系统命令：内置用户态里没有 ar / xz / tar；xz 用 app/libs/xz-1.9.jar。
 * 只做「取 JDK 目录并裁掉 jmods/demo/man/include」这一件事，跟 tools/fetch_assets.py
 * 的 build_jdk 保持同一套规则（前缀从 tar 里第一条 JDK 路径推出来，兼容
 * .../usr/lib/jvm/java-21-openjdk/ 和老的 usr/opt/openjdk/ 两种布局）。
 *
 * 软链优先用 android.system.Os.symlink（反射调用），宿主机测试时退到
 * java.nio.file.Files；都不行就退化成复制目标文件内容。
 */
public final class DebExtractor {

    public interface Listener {
        void status(String text);
    }

    private static final String[] STRIP = {"jmods/", "man/", "include/", "demo/", "sample/"};
    private static final String[] MARKERS = {
            "/bin/", "/lib/", "/conf/", "/legal/", "/jmods/", "/man/", "/include/",
            "/demo/", "/sample/", "/etc/", "/release"
    };
    /** openjdk 包里没带、必须从内置 JDK 借过来的 shim 库 */
    private static final String[] AUX_LIBS = {
            "libandroid-shmem.so", "libandroid-spawn.so", "libiconv.so",
            "libcharset.so", "libjpeg.so", "liblcms2.so"
    };

    private DebExtractor() {
    }

    /**
     * 解包 deb 里的 JDK 到 dest（会先解到 dest.tmp，验完再改名）。
     *
     * @param embeddedJre 内置 JDK（files/jre），用来借 aux 库和 cacerts
     */
    public static void extractJdk(File deb, File dest, File embeddedJre, Listener l) throws IOException {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new IOException("无法创建 " + tmp.getAbsolutePath());

        boolean ok = false;
        try {
            ArMember m = findArMember(deb, "data.tar");
            if (m == null) throw new IOException("deb 里没有 data.tar（文件不完整或不是 .deb）");
            if (l != null) l.status("解压 JDK 数据（" + (m.size / 1048576) + " MB）…");

            InputStream raw = new Slice(deb, m.offset, m.size);
            InputStream data;
            if (m.name.endsWith(".xz")) {
                data = new XZInputStream(new BufferedInputStream(raw, 64 * 1024));
            } else if (m.name.endsWith(".gz")) {
                data = new GZIPInputStream(new BufferedInputStream(raw, 64 * 1024));
            } else if (m.name.endsWith(".tar")) {
                data = new BufferedInputStream(raw, 64 * 1024);
            } else {
                throw new IOException("不认识的 deb 压缩格式：" + m.name);
            }

            extractTar(data, tmp, embeddedJre, l);
            data.close();

            if (!new File(tmp, "bin/java").isFile() || !new File(tmp, "bin/javac").isFile()
                    || !new File(tmp, "lib/modules").isFile()) {
                throw new IOException("JDK 目录不完整（缺 bin/java、bin/javac 或 lib/modules）");
            }
            if (findLibjvm(tmp) == null) throw new IOException("JDK 里找不到 libjvm.so");
            markExecutable(new File(tmp, "bin"));

            deleteTree(dest);
            if (!tmp.renameTo(dest)) throw new IOException("改名失败：" + dest.getAbsolutePath());
            ok = true;
        } finally {
            if (!ok) deleteTree(tmp);
        }
    }

    // ------------------------------------------------------------ ar 容器

    private static final class ArMember {
        String name;
        long offset;
        long size;
    }

    private static ArMember findArMember(File deb, String prefix) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(deb, "r")) {
            byte[] magic = new byte[8];
            raf.readFully(magic);
            if (!"!<arch>\n".equals(new String(magic, StandardCharsets.US_ASCII))) {
                throw new IOException("不是 deb / ar 文件");
            }
            long pos = 8;
            long len = raf.length();
            byte[] hdr = new byte[60];
            while (pos + 60 <= len) {
                raf.seek(pos);
                raf.readFully(hdr);
                String name = new String(hdr, 0, 16, StandardCharsets.US_ASCII).trim();
                if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                long size;
                try {
                    size = Long.parseLong(new String(hdr, 48, 10, StandardCharsets.US_ASCII).trim());
                } catch (NumberFormatException e) {
                    throw new IOException("deb 头损坏（size 不是数字）");
                }
                if (size < 0) throw new IOException("deb 头损坏（size 为负）");
                if (name.startsWith(prefix)) {
                    ArMember m = new ArMember();
                    m.name = name;
                    m.offset = pos + 60;
                    m.size = size;
                    return m;
                }
                pos += 60 + size + (size & 1);
            }
        }
        return null;
    }

    /** 只读 deb 文件里 [offset, offset+size) 这一段的流 */
    private static final class Slice extends InputStream {
        private final FileInputStream in;
        private long remaining;

        Slice(File f, long offset, long length) throws IOException {
            in = new FileInputStream(f);
            long left = offset;
            while (left > 0) {
                long n = in.skip(left);
                if (n <= 0) {
                    if (in.read() < 0) break;
                    n = 1;
                }
                left -= n;
            }
            remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b >= 0) remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    // ------------------------------------------------------------ tar 流

    private static final class Pending {
        String rel;
        String target;
        boolean hard;
    }

    private static void extractTar(InputStream in, File tmp, File embeddedJre, Listener l) throws IOException {
        byte[] hdr = new byte[512];
        String prefix = null;
        String longName = null;
        String longLink = null;
        String paxPath = null;
        String paxLink = null;
        final List<Pending> pending = new ArrayList<>();
        long extracted = 0;
        long lastReport = 0;
        int files = 0;

        while (true) {
            if (!readBlock(in, hdr)) break;
            if (isZero(hdr)) {
                /* 两个连续的零块表示归档结束；单个零块可能只是填充 */
                if (!readBlock(in, hdr)) break;
                if (isZero(hdr)) break;
            }

            char type = (char) (hdr[156] & 0xFF);
            long size = parseNumber(hdr, 124, 12);
            if (size < 0) throw new IOException("tar 头里的 size 不合法");

            if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {
                /* 扩展头：GNU 长文件名 / 长链接名，或 PAX 扩展属性 */
                if (size > 1024 * 1024) throw new IOException("tar 扩展头过大");
                byte[] buf = new byte[(int) size];
                readFully(in, buf, 0, buf.length);
                skipPadding(in, size);
                if (type == 'L') {
                    longName = cstr(buf, 0, buf.length);
                } else if (type == 'K') {
                    longLink = cstr(buf, 0, buf.length);
                } else if (type == 'x') {
                    String[] kv = parsePax(buf);
                    if (kv[0] != null) paxPath = kv[0];
                    if (kv[1] != null) paxLink = kv[1];
                }
                continue;
            }

            String name = cstr(hdr, 0, 100);
            String hPrefix = cstr(hdr, 345, 155);
            if (!hPrefix.isEmpty()) name = hPrefix + "/" + name;
            String link = cstr(hdr, 157, 100);
            if (longName != null) {
                name = longName;
                longName = null;
            }
            if (longLink != null) {
                link = longLink;
                longLink = null;
            }
            if (paxPath != null) {
                name = paxPath;
                paxPath = null;
            }
            if (paxLink != null) {
                link = paxLink;
                paxLink = null;
            }
            if (name.startsWith("./")) name = name.substring(2);

            if (prefix == null) {
                prefix = derivePrefix(name);
            }

            String rel = null;
            if (prefix != null && name.startsWith(prefix)) {
                rel = name.substring(prefix.length());
                if (rel.isEmpty() || startsWithAny(rel, STRIP)) rel = null;
            }

            if (rel == null || type == '5') {
                if (rel != null && type == '5') {
                    //noinspection ResultOfMethodCallIgnored
                    new File(tmp, rel).mkdirs();
                }
                skipFully(in, size);
                skipPadding(in, size);
                continue;
            }

            if (type == '0' || type == 0) {
                File out = new File(tmp, rel);
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                    throw new IOException("无法创建目录 " + parent.getAbsolutePath());
                }
                try (OutputStream os = new FileOutputStream(out)) {
                    copyExact(in, os, size);
                }
                extracted += size;
                files++;
                if (l != null && extracted - lastReport >= 8L * 1024 * 1024) {
                    lastReport = extracted;
                    l.status("解压 JDK … " + (extracted / 1048576) + " MB");
                }
            } else if (type == '2') {
                /* 软链：相对目标直接建；指向包外的（cacerts）等解完再从内置 JDK 借 */
                File out = new File(tmp, rel);
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory()) parent.mkdirs();
                if (link.startsWith("/")) {
                    Pending p = new Pending();
                    p.rel = rel;
                    p.target = link;
                    p.hard = false;
                    pending.add(p);
                } else if (!makeSymlink(link, out)) {
                    File resolved = resolveRelative(out.getParentFile(), link);
                    if (resolved != null && resolved.isFile()) copyFile(resolved, out);
                }
                skipFully(in, size);
            } else if (type == '1') {
                /* 硬链：tar 里 linkname 是归档内路径 */
                String t = link;
                if (t.startsWith("./")) t = t.substring(2);
                if (prefix != null && t.startsWith(prefix)) t = t.substring(prefix.length());
                Pending p = new Pending();
                p.rel = rel;
                p.target = t;
                p.hard = true;
                pending.add(p);
                skipFully(in, size);
            } else {
                skipFully(in, size);
            }
            skipPadding(in, size);
        }

        if (prefix == null) throw new IOException("deb 里找不到 JDK 目录（bin/java）");

        /* 处理硬链和指向包外的软链 */
        for (int pass = 0; pass < 3; pass++) {
            for (int i = pending.size() - 1; i >= 0; i--) {
                Pending p = pending.get(i);
                File out = new File(tmp, p.rel);
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory()) parent.mkdirs();
                if (p.hard) {
                    File src = new File(tmp, p.target);
                    if (src.isFile()) {
                        copyFile(src, out);
                        pending.remove(i);
                    }
                } else {
                    /* 指向包外的绝对软链：Termux 里只有 lib/security/cacerts 一个 */
                    if (p.rel.endsWith("cacerts")) {
                        File src = new File(embeddedJre, "lib/security/cacerts");
                        if (src.isFile()) copyFile(src, out);
                    }
                    pending.remove(i);
                }
            }
        }

        /* 补齐 Termux openjdk 没带的 shim 库（libandroid-shmem 等） */
        if (embeddedJre != null) {
            File embLib = new File(embeddedJre, "lib");
            File lib = new File(tmp, "lib");
            for (String libName : AUX_LIBS) {
                File dst = new File(lib, libName);
                if (dst.exists()) continue;
                File src = new File(embLib, libName);
                if (src.isFile()) copyFile(src, dst);
            }
        }
        if (l != null) l.status("JDK 解出 " + files + " 个文件");
    }

    private static String derivePrefix(String name) {
        String low = name.toLowerCase();
        for (String mk : MARKERS) {
            int i = name.indexOf(mk);
            if (i <= 0) continue;
            String cand = name.substring(0, i + 1);
            String cl = cand.toLowerCase();
            if (cl.contains("openjdk") || cl.contains("/jvm/") || cl.contains("java-") || cl.contains("/opt/")) {
                return cand;
            }
        }
        return null;
    }

    private static boolean startsWithAny(String s, String[] arr) {
        for (String a : arr) if (s.startsWith(a)) return true;
        return false;
    }

    /** PAX 扩展头：每条是 "长度 key=value\n" */
    private static String[] parsePax(byte[] buf) {
        String path = null, link = null;
        int i = 0;
        while (i < buf.length) {
            int sp = -1;
            for (int j = i; j < buf.length && j < i + 12; j++) {
                if (buf[j] == ' ') {
                    sp = j;
                    break;
                }
            }
            if (sp < 0) break;
            int len;
            try {
                len = Integer.parseInt(new String(buf, i, sp - i, StandardCharsets.US_ASCII).trim());
            } catch (NumberFormatException e) {
                break;
            }
            if (len <= 0 || i + len > buf.length) break;
            String rec = new String(buf, sp + 1, i + len - sp - 2, StandardCharsets.UTF_8);
            int eq = rec.indexOf('=');
            if (eq > 0) {
                String k = rec.substring(0, eq);
                String v = rec.substring(eq + 1);
                if ("path".equals(k)) path = v;
                else if ("linkpath".equals(k)) link = v;
            }
            i += len;
        }
        return new String[]{path, link};
    }

    // ------------------------------------------------------------ 小工具

    private static boolean readBlock(InputStream in, byte[] hdr) throws IOException {
        int off = 0;
        while (off < hdr.length) {
            int n = in.read(hdr, off, hdr.length - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

    private static boolean isZero(byte[] b) {
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        int max = Math.min(b.length, off + len);
        while (end < max && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseNumber(byte[] b, int off, int len) {
        if ((b[off] & 0x80) != 0) {
            /* GNU base-256 大数 */
            long v = 0;
            for (int i = off + 1; i < off + len; i++) v = (v << 8) | (b[i] & 0xFF);
            return v;
        }
        long v = 0;
        boolean any = false;
        for (int i = off; i < off + len; i++) {
            int c = b[i] & 0xFF;
            if (c == ' ' || c == 0) {
                if (any) break;
                continue;
            }
            if (c < '0' || c > '7') break;
            any = true;
            v = (v << 3) + (c - '0');
        }
        return v;
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        while (len > 0) {
            int n = in.read(buf, off, len);
            if (n < 0) throw new IOException("tar 数据意外结束");
            off += n;
            len -= n;
        }
    }

    private static void copyExact(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = size;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new IOException("tar 数据意外结束");
            out.write(buf, 0, n);
            left -= n;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = n;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) return;
            left -= r;
        }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long pad = (512 - (size % 512)) % 512;
        if (pad > 0) skipFully(in, pad);
    }

    private static boolean makeSymlink(String target, File link) {
        if (link.exists()) {
            //noinspection ResultOfMethodCallIgnored
            link.delete();
        }
        /* 反射调用 android.system.Os.symlink：宿主机 JVM 上没有这个类，直接走失败分支 */
        try {
            Class<?> os = Class.forName("android.system.Os");
            os.getMethod("symlink", String.class, String.class)
                    .invoke(null, target, link.getAbsolutePath());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File resolveRelative(File parent, String target) {
        try {
            File f = new File(parent, target);
            return f.getCanonicalFile();
        } catch (IOException e) {
            return null;
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建目录 " + parent.getAbsolutePath());
        }
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void markExecutable(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                f.setExecutable(true, false);
            }
        }
    }

    private static File findLibjvm(File root) {
        File direct = new File(root, "lib/server/libjvm.so");
        if (direct.isFile()) return direct;
        return findLibjvmRec(root, 0);
    }

    private static File findLibjvmRec(File dir, int depth) {
        if (depth > 4) return null;
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File k : kids) {
            if (k.isFile() && k.getName().equals("libjvm.so")) return k;
            if (k.isDirectory()) {
                File r = findLibjvmRec(k, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
