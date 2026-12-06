package com.termide;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 首次启动的准备工作：把 APK 里的三份资产铺到私有目录，再把「可执行文件」连成软链。
 *
 * 为什么可执行文件必须是软链：
 *   targetSdk >= 29 之后，data 目录里的文件一律不能 exec（EACCES / 退出码 126），
 *   唯一允许执行的是 ApplicationInfo.nativeLibraryDir。所以真正的 ELF 都住在
 *   nativeLibraryDir（作为 lib*.so），data 目录里只放指过去的软链 —— 既过
 *   `test -x`，又能真的跑起来。
 *
 * 三份资产：
 *   termux.zip  Termux 用户态（bash + 少量 coreutils），42 个条目
 *   jdk.zip     JDK 17（HotSpot + libjvm.so），解压到 files/jre
 *   sdk.zip     Android SDK 骨架（platforms/android-35 + build-tools 占位）
 */
public final class Bootstrap {

    private static final String TAG = "TermIde";

    /** 用户态版本号：termux.zip 内容变了就加一，触发重新解压 */
    private static final String USR_VERSION = "1";

    public interface Progress {
        void line(String text);
    }

    private final Context ctx;
    private final File files;
    private final File prefix;     // files/usr
    private final File jre;        // files/jre
    private final File sdk;        // files/sdk
    private final File home;       // files/home
    private final File tmp;        // files/tmp
    private final File nativeDir;

    private final LinkedHashMap<String, String> env = new LinkedHashMap<>();

    public Bootstrap(Context context) {
        this.ctx = context.getApplicationContext();
        this.files = ctx.getFilesDir();
        this.prefix = new File(files, "usr");
        this.jre = new File(files, "jre");
        this.sdk = new File(files, "sdk");
        this.home = new File(files, "home");
        this.tmp = new File(files, "tmp");
        this.nativeDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
    }

    public File getHome() {
        return home;
    }

    /**
     * HOME 与 chdir 用同一个写法。getcwd() 会把 /data/user/0/... 规范化成 /data/data/...，
     * 而 bash 的 \w 靠字符串前缀把 $HOME 缩成 ~ —— 两边写法不一致就永远显示全路径。
     */
    public String homePath() {
        try {
            return home.getCanonicalPath();
        } catch (IOException e) {
            return home.getAbsolutePath();
        }
    }

    public File getPrefix() {
        return prefix;
    }

    public File getJre() {
        return jre;
    }

    public File getSdk() {
        return sdk;
    }

    /** 成功返回 null，失败返回可读原因 */
    public String run(Progress p) {
        try {
            ensureDirs();
            stepUserland(p);
            stepJre(p);
            stepSdk(p);
            stepLinks(p);
            stepEnv();
            stepBashrc();
            p.line("");
            p.line("\u001b[38;5;114m✓\u001b[0m 就绪：bash · git · java · javac · aapt2");
            return null;
        } catch (Exception e) {
            Log.e(TAG, "bootstrap failed", e);
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    public String[] envArray() {
        String[] out = new String[env.size()];
        int i = 0;
        for (Map.Entry<String, String> e : env.entrySet()) {
            out[i++] = e.getKey() + "=" + e.getValue();
        }
        return out;
    }

    private void ensureDirs() {
        for (File d : new File[]{files, prefix, home, tmp}) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
    }

    // ---------------- 用户态 ----------------

    private void stepUserland(Progress p) throws Exception {
        File verFile = new File(files, ".usr-ver");
        String have = readText(verFile);
        File bashLink = new File(prefix, "bin/bash");

        /* bashLink.exists() 对悬空软链返回 false —— 正好用来判断「上次的链已经失效」 */
        boolean needExtract = !USR_VERSION.equals(have.trim()) || !bashLink.exists();

        if (needExtract) {
            p.line("› 解压 Termux 用户态…");
            Fs.deleteTree(prefix);
            final int[] lastPct = {-1};
            int n = Fs.unzip(ctx.getAssets().open("termux.zip"), files, (name, count, bytes) -> {
                int pct = count * 100 / 42;
                if (pct / 20 != lastPct[0] / 20) {
                    lastPct[0] = pct;
                    p.line("   " + count + "/42");
                }
            });
            writeText(verFile, USR_VERSION);
            Log.i(TAG, "userland extracted: " + n + " entries");
        }
    }

    // ---------------- JDK ----------------

    private void stepJre(Progress p) throws Exception {
        File modules = new File(jre, "lib/modules");
        if (!modules.isFile()) {
            p.line("› 解压 JDK 17（约 57 MB，首次稍慢）…");
            Fs.deleteTree(jre);
            //noinspection ResultOfMethodCallIgnored
            jre.mkdirs();
            final long[] lastReport = {0};
            Fs.unzip(ctx.getAssets().open("jdk.zip"), jre, (name, count, bytes) -> {
                if (bytes - lastReport[0] > 8L * 1024 * 1024) {
                    lastReport[0] = bytes;
                    p.line("   " + (bytes / 1024 / 1024) + " MB");
                }
            });
        }
        chmodExec(new File(jre, "bin"));
        copyAsset("aptools.jar", new File(jre, "lib/aptools.jar"));
    }

    /** javac 的入口（JavacMain）：jdk.compiler 的编译器不导出给 unnamed module，只能靠 ToolProvider 拉 */
    private void copyAsset(String name, File dest) throws IOException {
        if (dest.isFile()) return;
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (InputStream in = ctx.getAssets().open(name)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(dest)) {
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
    }

    // ---------------- Android SDK ----------------

    private void stepSdk(Progress p) throws Exception {
        File jar = new File(sdk, "platforms/android-35/android.jar");
        if (!jar.isFile()) {
            p.line("› 解压 Android SDK 骨架…");
            Fs.deleteTree(sdk);
            //noinspection ResultOfMethodCallIgnored
            sdk.mkdirs();
            Fs.unzip(ctx.getAssets().open("sdk.zip"), sdk, null);
        }
    }

    private void chmodExec(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                f.setExecutable(true, false);
            }
        }
    }

    // ---------------- 软链 ----------------

    private void stepLinks(Progress p) throws Exception {
        String json = readExecMap();
        if (json == null) throw new IOException("找不到 exec-map.json");

        JSONObject map = new JSONObject(json);
        JSONObject exec = map.getJSONObject("exec");

        int linked = 0;
        StringBuilder missing = new StringBuilder();
        for (Iterator<String> it = exec.keys(); it.hasNext(); ) {
            String rel = it.next();
            String lib = exec.getString(rel);
            File target = new File(nativeDir, lib);
            if (!target.isFile()) {
                missing.append(' ').append(lib);
                continue;
            }
            Fs.forceLink(new File(prefix, rel), target);
            linked++;
        }

        File shim = new File(nativeDir, "libjava_shim.so");
        if (shim.isFile()) {
            /* $PREFIX/bin 与 $JAVA_HOME/bin 都要，脚本和 gradle 检查的是后者 */
            Fs.forceLink(new File(prefix, "bin/java"), shim);
            Fs.forceLink(new File(prefix, "bin/javac"), shim);
            Fs.forceLink(new File(jre, "bin/java"), shim);
            Fs.forceLink(new File(jre, "bin/javac"), shim);
        }

        linked += linkTool("aapt2", "libaapt2.so");
        linked += linkTool("zipalign", "libzipalign.so");

        Log.i(TAG, "links: " + linked + (missing.length() > 0 ? " 缺少:" + missing : ""));
        if (missing.length() > 0) {
            p.line("\u001b[38;5;214m⚠\u001b[0m 缺少原生库:" + missing);
        }
    }

    private int linkTool(String name, String lib) throws Exception {
        File target = new File(nativeDir, lib);
        if (!target.isFile()) return 0;
        Fs.forceLink(new File(prefix, "bin/" + name), target);
        return 1;
    }

    private String readExecMap() {
        File f = new File(files, "exec-map.json");
        if (f.isFile()) {
            try (InputStream in = new FileInputStream(f)) {
                return readAll(in);
            } catch (IOException ignored) {
            }
        }
        /* 兜底：直接从资产 zip 里取这个条目 */
        try (ZipInputStream zis = new ZipInputStream(ctx.getAssets().open("termux.zip"))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if ("exec-map.json".equals(e.getName())) return readAll(zis);
                zis.closeEntry();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    // ---------------- 环境变量 ----------------

    private void stepEnv() {
        String sp = prefix.getAbsolutePath();
        String sj = jre.getAbsolutePath();
        String ss = sdk.getAbsolutePath();
        String nat = nativeDir.getAbsolutePath();

        env.put("PREFIX", sp);
        env.put("HOME", homePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("JAVA_IO_TMPDIR", tmp.getAbsolutePath());

        /* /system/bin 兜底：toybox 提供 ls/cat/rm/cp/mv/head/tail/sort/tr 这些，
           我们用内嵌用户态补的只是 bash + 少数 GNU 工具 */
        env.put("PATH", sp + "/bin:" + nat + ":/system/bin:/system/xbin");

        /* JDK 的 libandroid-shmem / libandroid-spawn 没有 SONAME，只能靠搜索路径解析，
           所以 $JAVA_HOME/lib 必须在 LD_LIBRARY_PATH 里 */
        env.put("LD_LIBRARY_PATH", sp + "/lib:" + nat + ":" + sj + "/lib:" + sj + "/lib/server");

        env.put("JAVA_HOME", sj);
        env.put("ANDROID_HOME", ss);
        env.put("ANDROID_SDK_ROOT", ss);
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("TERMINFO_DIRS", sp + "/share/terminfo");
        env.put("SSL_CERT_FILE", sp + "/etc/cert.pem");
        env.put("CURL_CA_BUNDLE", sp + "/etc/cert.pem");
        env.put("LANG", "C.UTF-8");
        env.put("SHIM_BASH", sp + "/bin/bash");
        env.put("TERMIDE", "1");
    }

    private void stepBashrc() throws IOException {
        File rc = new File(home, ".bashrc");
        if (rc.isFile()) return;   /* 用户改过就别覆盖 */
        String s = "# TermIDE 交互配置\n"
                + "PS1='\\[\\e[38;5;39m\\]\\w\\[\\e[0m\\] \\[\\e[38;5;114m\\]$\\[\\e[0m\\] '\n"
                + "export CLICOLOR=1 CLICOLOR_FORCE=1\n"
                + "alias ll='ls -alF'\n"
                + "alias la='ls -A'\n"
                + "alias l='ls -CF'\n"
                + "alias cls='clear'\n";
        writeText(rc, s);
    }

    // ---------------- 小工具 ----------------

    private static void writeText(File f, String s) throws IOException {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static String readText(File f) {
        if (!f.isFile()) return "";
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        } catch (IOException e) {
            return "";
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
