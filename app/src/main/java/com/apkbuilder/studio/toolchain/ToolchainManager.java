package com.apkbuilder.studio.toolchain;

import android.content.Context;
import android.content.SharedPreferences;

import com.apkbuilder.studio.Bootstrap;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 工具链（JDK / Gradle）版本管理：默认用 APK 里自带的 JDK 17 + Gradle 8.11.1，
 * 也允许在「工具链设置」里下载并切换别的版本。
 *
 * 目录约定：
 *   files/jre                       内置 JDK 17（Bootstrap 从 jdk.zip 解出来的）
 *   files/gradle/gradle-8.11.1      内置 Gradle 8.11.1
 *   files/toolchains/jdk-<ver>/     下载的 JDK（Termux openjdk deb 或自定义 zip）
 *   files/toolchains/gradle-<ver>/  下载的 Gradle 发行版（zip 解开、去掉顶层目录）
 *
 * 选择结果存在 SharedPreferences("toolchain")，Bootstrap 每次启动按它决定
 * JAVA_HOME / GRADLE_HOME；切换后 gen 加一，编辑器看到 gen 变了会自动重启会话。
 */
public final class ToolchainManager {

    private ToolchainManager() {
    }

    /** 默认的 Termux 镜像源（清华 TUNA 的 Termux 镜像，国内快；可改成官方或别的镜像） */
    public static final String DEFAULT_TERMUX_MIRROR =
            "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main";
    /** 官方 Termux 源，设置页里作为备选提示 */
    public static final String OFFICIAL_TERMUX_MIRROR =
            "https://packages-cf.termux.dev/apt/termux-main";
    /** Gradle 发行版默认地址（腾讯云镜像；官方是 https://services.gradle.org/distributions/gradle-<ver>-bin.zip） */
    public static final String DEFAULT_GRADLE_URL = "https://mirrors.cloud.tencent.com/gradle/gradle-%s-bin.zip";
    public static final String OFFICIAL_GRADLE_URL = "https://services.gradle.org/distributions/gradle-%s-bin.zip";

    public interface Progress {
        /** done/total 为字节数；total<=0 表示长度未知（转圈） */
        void progress(long done, long total, String label);
    }

    private static final String PREFS = "toolchain";

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ 当前生效的路径

    public static File embeddedJdk(Context c) {
        return new File(c.getFilesDir(), "jre");
    }

    public static File embeddedGradle(Context c) {
        return new File(new File(c.getFilesDir(), "gradle"), "gradle-8.11.1");
    }

    public static File toolchainsDir(Context c) {
        return new File(c.getFilesDir(), "toolchains");
    }

    public static File downloadsDir(Context c) {
        File d = new File(c.getFilesDir(), "downloads");
        if (!d.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    public static File jdkDir(Context c) {
        String p = prefs(c).getString("jdk", "");
        if (p != null && !p.isEmpty()) {
            File f = new File(p);
            /*
             * 只认 lib/modules，别去跟 bin/java：bin/java 是指向 nativeLibraryDir 的软链，
             * 覆盖安装 App 后 nativeLibraryDir 变了、旧软链会悬空，isFile() 跟着软链走会返回 false，
             * 于是自定义 JDK 被静默当成失效、退回内置 JDK 17。Bootstrap.stepLinks() 每次启动
             * 都会重新建链，所以这里只要目录本身还在就算数。
             */
            if (new File(f, "lib/modules").isFile()) return f;
        }
        return embeddedJdk(c);
    }

    public static File gradleHome(Context c) {
        String p = prefs(c).getString("gradle", "");
        if (p != null && !p.isEmpty()) {
            File f = new File(p);
            if (new File(f, "bin/gradle").isFile()) return f;
        }
        return embeddedGradle(c);
    }

    public static String jdkLabel(Context c) {
        String s = prefs(c).getString("jdk_label", "");
        return s == null || s.isEmpty() ? "JDK 17（内置）" : s;
    }

    public static String gradleLabel(Context c) {
        String s = prefs(c).getString("gradle_label", "");
        return s == null || s.isEmpty() ? "Gradle 8.11.1（内置）" : s;
    }

    public static int generation(Context c) {
        return prefs(c).getInt("gen", 0);
    }

    public static void useEmbeddedJdk(Context c) {
        prefs(c).edit().remove("jdk").remove("jdk_label").putInt("gen", generation(c) + 1).apply();
    }

    public static void useEmbeddedGradle(Context c) {
        prefs(c).edit().remove("gradle").remove("gradle_label").putInt("gen", generation(c) + 1).apply();
    }

    public static void setJdk(Context c, File dir, String label) {
        prefs(c).edit().putString("jdk", dir.getAbsolutePath())
                .putString("jdk_label", label).putInt("gen", generation(c) + 1).apply();
    }

    public static void setGradle(Context c, File dir, String label) {
        prefs(c).edit().putString("gradle", dir.getAbsolutePath())
                .putString("gradle_label", label).putInt("gen", generation(c) + 1).apply();
    }

    public static List<File> installedJdks(Context c) {
        List<File> out = new ArrayList<>();
        File[] kids = toolchainsDir(c).listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.isDirectory() && k.getName().startsWith("jdk-")
                    && new File(k, "bin/java").isFile() && new File(k, "lib/modules").isFile()) {
                out.add(k);
            }
        }
        return out;
    }

    public static List<File> installedGradles(Context c) {
        List<File> out = new ArrayList<>();
        File[] kids = toolchainsDir(c).listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.isDirectory() && k.getName().startsWith("gradle-") && new File(k, "bin/gradle").isFile()) {
                out.add(k);
            }
        }
        return out;
    }

    // ------------------------------------------------------------ 安装 Gradle

    public static File installGradle(Context c, String version, String customUrl, Progress p) throws IOException {
        String ver = version == null ? "" : version.trim();
        if (!ver.matches("[0-9][0-9A-Za-z._-]{0,19}")) {
            throw new IOException("Gradle 版本号不合法（例：8.14.3）");
        }
        String url = customUrl == null ? "" : customUrl.trim();
        if (url.isEmpty()) url = String.format(Locale.US, DEFAULT_GRADLE_URL, ver);

        requireSpace(c, 480, "Gradle " + ver);
        File zip = new File(downloadsDir(c), "gradle-" + ver + "-bin.zip");
        download(url, zip, p, "下载 Gradle " + ver);

        File dest = new File(toolchainsDir(c), "gradle-" + ver);
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new IOException("无法创建 " + tmp.getAbsolutePath());
        boolean ok = false;
        try {
            if (p != null) p.progress(0, 0, "解压 Gradle " + ver);
            try (ZipFile zf = new ZipFile(zip)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName().replace('\\', '/');
                    int slash = n.indexOf('/');
                    if (slash < 0) continue;
                    String rel = n.substring(slash + 1);   // 去掉顶层 gradle-<ver>/
                    if (rel.isEmpty() || rel.contains("..")) continue;
                    File out = new File(tmp, rel);
                    if (e.isDirectory()) {
                        //noinspection ResultOfMethodCallIgnored
                        out.mkdirs();
                        continue;
                    }
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                        throw new IOException("无法创建目录 " + parent.getAbsolutePath());
                    }
                    try (InputStream in = zf.getInputStream(e); OutputStream os = new FileOutputStream(out)) {
                        copy(in, os);
                    }
                }
            }
            if (!new File(tmp, "bin/gradle").isFile()) {
                throw new IOException("压缩包里没找到 bin/gradle —— 确认是 gradle-<版本>-bin.zip");
            }
            markExecutable(new File(tmp, "bin"));
            Bootstrap.patchGradleScript(tmp);
            deleteTree(dest);
            if (!tmp.renameTo(dest)) throw new IOException("改名失败：" + dest.getAbsolutePath());
            ok = true;
        } finally {
            if (!ok) deleteTree(tmp);
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }
        setGradle(c, dest, "Gradle " + ver);
        return dest;
    }

    // ------------------------------------------------------------ 安装 JDK

    public static File installJdk(Context c, String version, String mirrorBase, String customUrl, Progress p) throws IOException {
        String ver = version == null ? "" : version.trim();
        if (!ver.matches("[0-9]{1,3}")) throw new IOException("JDK 版本号写主版本号即可（例：17 / 21）");

        requireSpace(c, 520, "JDK " + ver);

        String url = customUrl == null ? "" : customUrl.trim();
        String fileName;
        if (url.isEmpty()) {
            String base = mirrorBase == null ? "" : mirrorBase.trim();
            if (base.isEmpty()) base = DEFAULT_TERMUX_MIRROR;
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            if (p != null) p.progress(0, 0, "读取 Termux 镜像源的包索引…");
            String rel = resolveTermuxPackage(c, base, "openjdk-" + ver, p);
            if (rel == null) {
                throw new IOException("镜像源里没有 openjdk-" + ver + "（Termux 源提供 17 / 21 / 25）");
            }
            url = base + "/" + rel;
            int slash = rel.lastIndexOf('/');
            fileName = slash >= 0 ? rel.substring(slash + 1) : rel;
        } else {
            int slash = url.lastIndexOf('/');
            fileName = slash >= 0 ? url.substring(slash + 1) : url;
            int q = fileName.indexOf('?');
            if (q >= 0) fileName = fileName.substring(0, q);
            if (fileName.isEmpty()) fileName = "jdk-" + ver + ".bin";
        }

        File dl = new File(downloadsDir(c), fileName);
        download(url, dl, p, "下载 JDK " + ver);

        File dest = new File(toolchainsDir(c), "jdk-" + ver);
        try {
            String lower = fileName.toLowerCase(Locale.US);
            if (lower.endsWith(".zip")) {
                if (p != null) p.progress(0, 0, "解压 JDK " + ver);
                extractJdkZip(dl, dest, p);
            } else {
                DebExtractor.extractJdk(dl, dest, embeddedJdk(c), text -> {
                    if (p != null) p.progress(0, 0, text);
                });
            }
            if (!new File(dest, "bin/java").isFile() || !new File(dest, "lib/modules").isFile()) {
                throw new IOException("解出来的 JDK 不完整（缺 bin/java 或 lib/modules）");
            }
        } finally {
            /* 解压失败只清下载文件；旧的那份 jdk-<ver> 不动（解包器是先解到 .tmp 再改名的） */
            //noinspection ResultOfMethodCallIgnored
            dl.delete();
        }
        setJdk(c, dest, "JDK " + ver + "（Termux）");
        return dest;
    }

    /** 读 Termux 的 Packages 索引，找某个包对应的 Filename（相对仓库根的路径） */
    private static String resolveTermuxPackage(Context c, String base, String pkg, Progress p) throws IOException {
        String indexUrl = base + "/dists/stable/main/binary-aarch64/Packages";
        File idx = new File(downloadsDir(c), "Packages.idx");
        download(indexUrl, idx, null, "Termux 索引");
        String text;
        try {
            text = new String(readAll(idx), StandardCharsets.UTF_8);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            idx.delete();
        }
        String found = null;
        for (String block : text.split("\n\n")) {
            String name = null;
            String filename = null;
            for (String line : block.split("\n")) {
                if (line.startsWith("Package: ")) name = line.substring(9).trim();
                else if (line.startsWith("Filename: ")) filename = line.substring(10).trim();
            }
            if (pkg.equals(name) && filename != null && !filename.isEmpty()) {
                found = filename;
                break;
            }
        }
        return found;
    }

    /** 自定义 URL 给的如果是 JDK zip（不是 deb），也支持 */
    private static void extractJdkZip(File zip, File dest, Progress p) throws IOException {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new IOException("无法创建 " + tmp.getAbsolutePath());
        boolean ok = false;
        try {
            try (ZipFile zf = new ZipFile(zip)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName().replace('\\', '/');
                    if (n.contains("..")) continue;
                    File out = new File(tmp, n);
                    if (e.isDirectory()) {
                        //noinspection ResultOfMethodCallIgnored
                        out.mkdirs();
                        continue;
                    }
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                        throw new IOException("无法创建目录 " + parent.getAbsolutePath());
                    }
                    try (InputStream in = zf.getInputStream(e); OutputStream os = new FileOutputStream(out)) {
                        copy(in, os);
                    }
                }
            }
            /* 解出来可能带一层顶层目录（jdk-21/…），把真正的 JDK 根找出来搬上去 */
            File root = tmp;
            if (!new File(tmp, "bin/java").isFile()) {
                File[] kids = tmp.listFiles();
                if (kids != null) {
                    for (File k : kids) {
                        if (k.isDirectory() && new File(k, "bin/java").isFile()) {
                            root = k;
                            break;
                        }
                    }
                }
            }
            if (!new File(root, "lib/modules").isFile()) {
                throw new IOException("zip 里没找到 JDK（缺 bin/java 或 lib/modules）");
            }
            if (root != tmp) {
                /* 把 root 里的内容挪到 tmp 根，再删掉 root 目录 */
                File[] kids = root.listFiles();
                if (kids != null) {
                    for (File k : kids) {
                        File to = new File(tmp, k.getName());
                        deleteTree(to);
                        if (!k.renameTo(to)) throw new IOException("移动失败：" + k.getName());
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                root.delete();
            }
            markExecutable(new File(tmp, "bin"));
            deleteTree(dest);
            if (!tmp.renameTo(dest)) throw new IOException("改名失败：" + dest.getAbsolutePath());
            ok = true;
        } finally {
            if (!ok) deleteTree(tmp);
        }
    }

    // ------------------------------------------------------------ 下载

    /**
     * 带重定向跟随的下载（HTTPS/HTTP 都行），先写 .part 再改名；
     * 网络断了不会留下一个看着完整的半截文件。
     */
    public static void download(String url, File dest, Progress p, String label) throws IOException {
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(cur).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "APKBuilderStudio/1.0");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null) throw new IOException("HTTP " + code + " 没有 Location");
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new IOException("HTTP " + code + "：" + cur);
            }
            long total = conn.getContentLengthLong();
            File parent = dest.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            File part = new File(dest.getAbsolutePath() + ".part");
            long done = 0;
            long last = 0;
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 64 * 1024);
                 OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (done - last >= 512 * 1024) {
                        last = done;
                        if (p != null) p.progress(done, total, label);
                    }
                }
            } finally {
                conn.disconnect();
            }
            if (total > 0 && done != total) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                throw new IOException("下载不完整：" + done + " / " + total + " 字节");
            }
            if (p != null) p.progress(done, total > 0 ? total : done, label);
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            if (!part.renameTo(dest)) throw new IOException("无法写入 " + dest.getAbsolutePath());
            return;
        }
        throw new IOException("重定向次数过多");
    }

    // ------------------------------------------------------------ 小工具

    private static void requireSpace(Context c, int mb, String what) throws IOException {
        long free = c.getFilesDir().getUsableSpace();
        if (free > 0 && free < (long) mb * 1024 * 1024) {
            throw new IOException("存储空间不足：" + what + " 需要约 " + mb + " MB，当前可用 "
                    + (free / 1024 / 1024) + " MB");
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            copy(in, bos);
            return bos.toByteArray();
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

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
