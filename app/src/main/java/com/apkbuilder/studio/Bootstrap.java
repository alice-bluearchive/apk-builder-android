package com.apkbuilder.studio;

import android.content.Context;
import android.system.ErrnoException;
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
import java.util.regex.Matcher;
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
 *   gradle.part*.zip  Gradle 8.11.1 发行版（按目录切两卷，避开单文件上限）
 *   m2*.zip     离线 Maven 仓库：AGP 8.7.2 + 它依赖的构建工具链 + androidx
 */
public final class Bootstrap {

    private static final String TAG = "TermIde";

    /** 用户态版本号：termux.zip 内容变了就加一，触发重新解压 */
    private static final String USR_VERSION = "1";
    /** SDK 骨架版本号：2 = 补 core-for-system-modules.jar；3 = build-tools 里带上 lib/apksigner.jar（构建后优化重签名用） */
    private static final String SDK_VERSION = "3";

    /** Gradle 发行版目录名，跟 zip 里的顶层一致 */
    private static final String GRADLE_DIR = "gradle-8.11.1";
    /** 137 MB 的发行版切成两卷；解到同一个目录，条目互不重叠 */
    private static final String[] GRADLE_PARTS = {"gradle.part1.zip", "gradle.part2.zip"};
    /** 离线仓库：AGP 本体 + 构建工具 + androidx 依赖，三卷的目录也是互不重叠 */
    private static final String[] M2_PARTS = {"m2agp.part1.zip", "m2agp.part2.zip", "m2.zip"};
    /**
     * 离线仓库版本号：
     *   2 = 改成「解压完才写标记 + 三个分卷各查哨兵」
     *   3 = 资产里补了 kotlin-reflect 1.9.20（纯 Java 工程 / 示例 hello 构建必需）。
     *       1.10 只换了 APK 里的资产，没动这个号，结果从 1.9 升上来的安装因为旧目录哨兵齐全
     *       直接跳过了重解，缺的 jar 永远补不上 —— 换 m2 资产时必须同时加号或加哨兵。
     *   4 = 加了 Kotlin Gradle 插件 2.0.21（新建向导的 Kotlin 工程用）
     */
    private static final String M2_VERSION = "4";
    /**
     * 每个分卷各挑几个「最后才会被解出来」的文件当哨兵。缺任何一个就说明这棵树是半成品。
     * <p>
     * 老版本只查 com/android/tools/build/gradle —— 那是 part1 里的东西，part1 一解完就为真，
     * 于是「part2 解到一半被划掉」会永久留下一个缺 org/io/net 的仓库，gradle 解析 AGP 的
     * 传递依赖时满屏 "Could not find org.sonatype.oss:oss-parent"，而且再也修不好。
     */
    private static final String[] M2_SENTINELS = {
            "com/android/tools/build/gradle/8.7.2/gradle-8.7.2.jar",      // part1
            "com/android/tools/build/builder/8.7.2/builder-8.7.2.pom",    // part1
            "org/sonatype/oss/oss-parent/9/oss-parent-9.pom",             // part2
            "org/codehaus/mojo/mojo-parent/74/mojo-parent-74.pom",        // part2
            "io/grpc/grpc-core/1.57.0/grpc-core-1.57.0.jar",              // part2
            "org/jetbrains/kotlin/kotlin-reflect/1.9.20/kotlin-reflect-1.9.20.jar", // part2
            "org/jetbrains/kotlin/kotlin-gradle-plugin/2.0.21/kotlin-gradle-plugin-2.0.21-gradle85.jar", // part2
            "androidx/appcompat/appcompat/1.7.0/appcompat-1.7.0.pom",     // m2.zip
    };
    /** 写进 gradle 启动脚本的幂等标记 */
    private static final String PATCH_MARK = "# TermIDE: 内置用户态没有 tr，改写成等价的 bash 单行";

    public interface Progress {
        void line(String text);

        /**
         * 0..100 的总进度，给项目列表页的进度条用。label 是当前正在做的事（中文）。
         * 默认空实现：只关心日志的调用方（终端）不用管它。
         */
        default void progress(int percent, String label) {
        }
    }

    private static void report(Progress p, int percent, String label) {
        if (p == null) return;
        p.progress(Math.max(0, Math.min(100, percent)), label);
    }

    /** 工具链是不是已经全部解压好了 —— 项目列表页用它决定「直接进列表」还是「先显示解压进度」 */
    public static boolean isReady(Context context) {
        File files = context.getFilesDir();
        File prefix = new File(files, "usr");
        File jre = new File(files, "jre");
        File sdk = new File(files, "sdk");
        File gradle = new File(new File(files, "gradle"), GRADLE_DIR);
        File m2 = new File(files, "m2");
        return USR_VERSION.equals(readText(new File(files, ".usr-ver")).trim())
                && new File(prefix, "bin/bash").exists()
                && new File(jre, "lib/modules").isFile()
                && SDK_VERSION.equals(readText(new File(files, ".sdk-ver")).trim())
                && new File(sdk, "platforms/android-35/android.jar").isFile()
                && new File(sdk, "platforms/android-35/core-for-system-modules.jar").isFile()
                && new File(gradle, "bin/gradle").isFile()
                && new File(gradle, "lib/gradle-launcher-8.11.1.jar").isFile()
                && M2_VERSION.equals(readText(new File(files, ".m2-ver")).trim())
                && firstMissing(m2, M2_SENTINELS) == null;
    }

    private final Context ctx;
    private final File files;
    private final File prefix;     // files/usr
    private final File jre;        // files/jre（内置 JDK 17，永远保留）
    private final File sdk;        // files/sdk
    private final File gradleHome; // files/gradle/gradle-8.11.1（内置）
    private final File activeJdk;  // 当前生效的 JDK（内置或用户下载的）
    private final File activeGradle; // 当前生效的 Gradle
    private final File m2;         // files/m2
    private final File home;       // files/home
    private final File gradleUser; // files/home/.gradle
    private final File tmp;        // files/tmp
    private final File workspace;  // /sdcard/TermIDE（没有存储权限时不可写）
    private final File nativeDir;

    private final LinkedHashMap<String, String> env = new LinkedHashMap<>();

    public Bootstrap(Context context) {
        this.ctx = context.getApplicationContext();
        this.files = ctx.getFilesDir();
        this.prefix = new File(files, "usr");
        this.jre = new File(files, "jre");
        this.sdk = new File(files, "sdk");
        this.gradleHome = new File(new File(files, "gradle"), GRADLE_DIR);
        this.activeJdk = com.apkbuilder.studio.toolchain.ToolchainManager.jdkDir(ctx);
        this.activeGradle = com.apkbuilder.studio.toolchain.ToolchainManager.gradleHome(ctx);
        this.m2 = new File(files, "m2");
        this.home = new File(files, "home");
        this.gradleUser = new File(home, ".gradle");
        this.tmp = new File(files, "tmp");
        this.workspace = Storage.workspace();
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
        return activeJdk;
    }

    public File getSdk() {
        return sdk;
    }

    /** Gradle 的 bin/gradle 所在（$GRADLE_HOME） */
    public File getGradleHome() {
        return activeGradle;
    }

    /** 离线 Maven 仓库根（files/m2）；构建后优化流水线从这里找 apksig jar 做重签名 */
    public File getM2() {
        return m2;
    }

    /** 给 AGP 用的 aapt2：build-tools 里的软链，指向 nativeLibraryDir 的真二进制 */
    public File aapt2() {
        return new File(sdk, "build-tools/34.0.0/aapt2");
    }

    /** /sdcard/TermIDE；没有存储权限时这个目录不可读写 */
    public File getWorkspace() {
        return workspace;
    }

    /** 成功返回 null，失败返回可读原因 */
    public String run(Progress p) {
        try {
            ensureDirs();
            report(p, 1, "检查工具链");
            stepUserland(p);
            stepJre(p);
            stepSdk(p);
            stepGradle(p);
            stepRepos(p);
            report(p, 89, "链接可执行文件");
            stepLinks(p);
            report(p, 93, "写入 Gradle 配置");
            stepGradleConfig(p);
            stepSample(p);
            stepExternal(p);
            stepEnv();
            stepBashrc();
            report(p, 100, "环境就绪");
            p.line("");
            p.line("\u001b[38;5;114m✓\u001b[0m 就绪：bash · git · java · javac · gradle · aapt2");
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
            report(p, 2, "解压 Termux 用户态");
            Fs.deleteTree(prefix);
            final int[] lastPct = {-1};
            int n = Fs.unzip(ctx.getAssets().open("termux.zip"), files, (name, count, bytes) -> {
                int pct = Math.min(100, count * 100 / 42);
                report(p, 2 + pct * 3 / 100, "解压 Termux 用户态");
                if (pct / 20 != lastPct[0] / 20) {
                    lastPct[0] = pct;
                    p.line("   " + count + "/42");
                }
            });
            writeText(verFile, USR_VERSION);
            Log.i(TAG, "userland extracted: " + n + " entries");
        }
        report(p, 5, "Termux 用户态就绪");
    }

    // ---------------- JDK ----------------

    private void stepJre(Progress p) throws Exception {
        File modules = new File(jre, "lib/modules");
        if (!modules.isFile()) {
            p.line("› 解压 JDK 17（约 57 MB，首次稍慢）…");
            report(p, 5, "解压 JDK 17");
            Fs.deleteTree(jre);
            //noinspection ResultOfMethodCallIgnored
            jre.mkdirs();
            final long[] lastReport = {0};
            Fs.unzip(ctx.getAssets().open("jdk.zip"), jre, (name, count, bytes) -> {
                if (bytes - lastReport[0] > 8L * 1024 * 1024) {
                    lastReport[0] = bytes;
                    p.line("   " + (bytes / 1024 / 1024) + " MB");
                }
                int add = (int) Math.min(13, bytes * 13 / (149L * 1024 * 1024));
                report(p, 5 + add, "解压 JDK 17");
            });
        }
        chmodExec(new File(jre, "bin"));
        copyAsset("aptools.jar", new File(jre, "lib/aptools.jar"));
        /*
         * 用户下载的 JDK（jdk-21 等）也得有这份 javac 入口 jar：shim 的 javac 分支按
         * $JAVA_HOME/lib/aptools.jar 找 javacMain，缺了会报 ClassNotFoundException: javacMain
         * （真机上用 JDK 21 构建时踩过）。
         */
        if (!activeJdk.equals(jre)) {
            copyAsset("aptools.jar", new File(activeJdk, "lib/aptools.jar"));
        }
        report(p, 18, "JDK 17 就绪");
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
        File core = new File(sdk, "platforms/android-35/core-for-system-modules.jar");
        File verFile = new File(files, ".sdk-ver");

        /*
         * core-for-system-modules.jar 不能少：source/target >= 9 时 AGP 会跑
         * JdkImageTransform，拿它拼出 Android 的 system modules 镜像，缺了直接
         * "Execution failed for JdkImageTransform"。它不在最开始的骨架里，所以
         * 老安装（.sdk-ver 还是 1）必须重解一次。
         */
        boolean ok = jar.isFile() && core.isFile() && SDK_VERSION.equals(readText(verFile).trim());
        if (!ok) {
            p.line("› 解压 Android SDK 骨架…");
            report(p, 18, "解压 Android SDK");
            Fs.deleteTree(sdk);
            //noinspection ResultOfMethodCallIgnored
            sdk.mkdirs();
            Fs.unzip(ctx.getAssets().open("sdk.zip"), sdk, null);
            writeText(verFile, SDK_VERSION);
        }
        report(p, 22, "Android SDK 就绪");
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

    // ---------------- Gradle + 离线仓库 ----------------

    /**
     * Gradle 8.11.1 发行版。整套东西（bin/gradle 脚本 + lib 下上百个 jar）必须原样落地：
     * Gradle 自己用相对路径推算 lib，不能像 coreutils 那样平铺到 nativeLibraryDir。
     *
     * 脚本本身不用可执行位 —— 它是被 bash 读进去执行的（$PREFIX/bin/gradle 那个软链
     * 指向 shim，shim 再 exec bash），所以 data 目录不允许 exec 这条限制绕得过去。
     */
    private void stepGradle(Progress p) throws Exception {
        /*
         * 两个文件都齐才算解压完整：bin/gradle 是脚本，lib 里的 launcher jar 是那上百个
         * jar 的代表。只看 bin/gradle 的话，上次解压中途被杀（比如用户划掉 App）
         * 会留下半棵树，后面 gradle 报 "Could not find gradle-launcher" 很难定位。
         */
        if (new File(gradleHome, "bin/gradle").isFile()
                && new File(gradleHome, "lib/gradle-launcher-8.11.1.jar").isFile()) {
            report(p, 48, "Gradle 8.11.1 就绪");
            return;
        }

        requireSpace(320, "Gradle");
        p.line("› 解压 Gradle 8.11.1（约 146 MB，首次稍慢）…");
        report(p, 22, "解压 Gradle 8.11.1");
        File root = new File(files, "gradle");
        Fs.deleteTree(root);
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        long[] total = {0};
        for (String part : GRADLE_PARTS) {
            unzipAsset(part, root, p, 22, 26, 144L * 1024 * 1024, total, "解压 Gradle 8.11.1");
        }
        report(p, 48, "Gradle 8.11.1 就绪");
    }

    /**
     * 离线 Maven 仓库。AGP 在构建时要解析 com.android.tools.build:gradle 和它那一大串
     * 工具链依赖（sdklib / builder / r8 / apksig…），再加上项目常引的 androidx。
     * 真机基本不可能稳定地连 maven.google.com，所以整套塞进 APK，构建前由 init.d
     * 脚本把仓库挂到所有仓库列表最前面。
     */
    private void stepRepos(Progress p) throws Exception {
        File verFile = new File(files, ".m2-ver");
        String have = readText(verFile).trim();

        if (M2_VERSION.equals(have)) {
            String gone = firstMissing(m2, M2_SENTINELS);
            if (gone == null) {
                report(p, 86, "离线仓库就绪");
                return;
            }
            Log.w(TAG, "m2 incomplete, missing " + gone);
        } else if (have.isEmpty()) {
            /*
             * 没有标记的老安装：如果哨兵齐全就补记一下，不要白重解 143 MB。
             * 真机上升级上来的时候，绝大多数人是完整的。
             */
            if (firstMissing(m2, M2_SENTINELS) == null) {
                writeText(verFile, M2_VERSION);
                report(p, 86, "离线仓库就绪");
                return;
            }
        }

        requireSpace(200, "离线仓库");
        p.line("› 解压离线 Maven 仓库（AGP + androidx，约 143 MB）…");
        report(p, 49, "解压离线 Maven 仓库");

        /*
         * 先解到 m2.tmp，验完再整体改名。直接往 m2 里解的话，中途被杀会留下
         * 「文件在、内容是断的」—— isFile() 看不出来，gradle 只会报 zip 损坏，
         * 而且下次启动照样跳过。改名是原子的，正式目录永远只有完整树。
         */
        File tmpDir = new File(files, "m2.tmp");
        Fs.deleteTree(tmpDir);
        Fs.deleteTree(m2);
        //noinspection ResultOfMethodCallIgnored
        tmpDir.mkdirs();
        long[] total = {0};
        for (String part : M2_PARTS) {
            unzipAsset(part, tmpDir, p, 49, 37, 125L * 1024 * 1024, total, "解压离线 Maven 仓库");
        }

        String missing = firstMissing(tmpDir, M2_SENTINELS);
        if (missing != null) {
            Fs.deleteTree(tmpDir);
            throw new IOException("离线仓库解压不完整（缺 " + missing
                    + "），可能是存储空间不足，清出空间后重启应用会重试");
        }
        //noinspection ResultOfMethodCallIgnored
        if (!tmpDir.renameTo(m2)) {
            Fs.deleteTree(tmpDir);
            throw new IOException("离线仓库改名失败：" + m2.getAbsolutePath());
        }
        writeText(verFile, M2_VERSION);
        report(p, 86, "离线仓库就绪");
    }

    /** 返回第一个缺失的哨兵（相对路径），全在就返回 null */
    private static String firstMissing(File base, String[] sentinels) {
        for (String s : sentinels) {
            if (!new File(base, s).isFile()) return s;
        }
        return null;
    }

    /**
     * 解压一个分卷，同时把「已解出字节数」换算成总进度。
     * total 是跨分卷累加的已解字节数；expectBytes 是整组资产解压后的大致体积。
     */
    private void unzipAsset(String asset, File dest, Progress p, int basePct, int spanPct,
                            long expectBytes, long[] total, String label) throws IOException {
        final long[] last = {0};
        final long start = total[0];
        Fs.unzip(ctx.getAssets().open(asset), dest, (name, files, bytes) -> {
            if (bytes - last[0] >= 24L * 1024 * 1024) {
                last[0] = bytes;
                p.line("   " + (bytes / 1024 / 1024) + " MB");
            }
            long sum = start + bytes;
            total[0] = sum;
            int add = (int) Math.min(spanPct, sum * spanPct / expectBytes);
            report(p, basePct + add, label);
        });
    }

    /**
     * 写 $GRADLE_USER_HOME 下的两份配置，并给启动脚本打补丁。每次启动都重写：
     * 里面的路径（jre / sdk / m2）跟着安装目录变，覆盖安装后旧值就失效了。
     */
    private void stepGradleConfig(Progress p) throws IOException {
        //noinspection ResultOfMethodCallIgnored
        gradleUser.mkdirs();

        StringBuilder g = new StringBuilder();
        g.append("# 由 TermIDE 生成，每次启动重写；自定义配置请写进工程的 gradle.properties\n");
        g.append("org.gradle.daemon=false\n");          // 沙箱里 fork daemon + localhost socket 不值得
        g.append("org.gradle.native=false\n");           // Gradle 自带的 native-platform 是 glibc 的，bionic 上 dlopen 会失败
        /*
         * 关掉 VFS 监视：Gradle 的 watch 服务在 Android 上要一路建出 FileWatchingFilter、
         * GlobalCacheLocations、FileAccessTimeJournal 那一串，任何一环失败都会把
         * VirtualFileSystem 一起带崩（真机上踩过）。增量构建少一点无所谓，稳更重要。
         */
        g.append("org.gradle.vfs.watch=false\n");
        /*
         * -Xmx 必须给足：daemon 关掉后构建就跑在这个 JVM 里，Gradle 脚本默认的
         * -Xmx64m 只够 launcher，AGP 解析 + dex 一定 OOM。
         */
        g.append("org.gradle.jvmargs=-Xmx1024m -Xms64m -Dorg.gradle.native=false -Dfile.encoding=UTF-8\n");
        g.append("android.useAndroidX=true\n");
        g.append("android.builder.sdkDownload=false\n");
        /*
         * AGP 默认从 Maven 拉 aapt2 的 linux-x86_64 包，aarch64 上跑不起来。
         * 指到 build-tools 里那条软链（→ nativeLibraryDir/libaapt2.so）后，
         * AGP 会完全跳过 Maven 解析。
         */
        g.append("android.aapt2FromMavenOverride=").append(aapt2().getAbsolutePath()).append('\n');
        g.append("android.javaCompile.suppressSourceTargetDeprecationWarning=true\n");
        /*
         * Kotlin 编译别起 KotlinCompileDaemon：内置环境里 fork 一个新的 java 进程
         * 又慢又容易踩内存/路径问题，直接在 Gradle 这个 JVM 里跑编译器最稳。
         */
        g.append("kotlin.compiler.execution.strategy=in-process\n");
        writeText(new File(gradleUser, "gradle.properties"), g.toString());

        writeOfflineInitScript();
        patchGradleScript(activeGradle);
        p.line("› Gradle 离线仓库已挂载：" + m2.getAbsolutePath());
        p.line("› 工具链：JDK " + activeJdk.getName() + " · Gradle " + activeGradle.getName());
    }

    /**
     * init.d 是 Gradle 的自动钩子：放进去的脚本每次构建前都会 apply，
     * 于是既不用改用户工程的 settings.gradle，也不用给命令加 --init-script ——
     * 终端里随手敲 gradle 就能命中内置仓库。
     *
     * metadataSources 要带 gradleMetadata()：Kotlin Gradle 插件 2.0.21 用 Gradle Module Metadata
     * 发布，真正的 jar 是变体名（kotlin-gradle-plugin-2.0.21-gradle85.jar），POM 指向的主 jar
     * 根本不存在；只读 mavenPom 会解析失败。gradleMetadata 的文件名都落在同一目录里，
     * 仓库里也拷了 .module 文件，所以能正常选中变体。另外固定版本号不受没有
     * maven-metadata.xml 的影响（只有动态版本才会退化成目录扫描）。
     */
    private void writeOfflineInitScript() throws IOException {
        String dir = m2.getAbsolutePath().replace("\\", "\\\\");
        String body =
                "// 由 TermIDE 生成：把内置离线仓库挂到所有仓库列表最前面\n"
                        + "def repoDir = new File('" + dir + "')\n"
                        + "settingsEvaluated { settings ->\n"
                        + "    settings.pluginManagement.repositories {\n"
                        + "        maven { url = repoDir.toURI(); metadataSources { mavenPom(); gradleMetadata(); artifact() } }\n"
                        + "    }\n"
                        + "}\n"
                        + "allprojects { proj ->\n"
                        + "    proj.buildscript.repositories {\n"
                        + "        maven { url = repoDir.toURI(); metadataSources { mavenPom(); gradleMetadata(); artifact() } }\n"
                        + "    }\n"
                        + "    proj.repositories {\n"
                        + "        maven { url = repoDir.toURI(); metadataSources { mavenPom(); gradleMetadata(); artifact() } }\n"
                        + "    }\n"
                        + "}\n";
        writeText(new File(gradleUser, "init.d/00-offline-repos.gradle"), body);
    }

    /**
     * 给 Gradle 启动脚本打补丁（幂等）。
     *
     * 脚本末尾用 `printf | xargs | sed | tr` 把 DEFAULT_JVM_OPTS / JAVA_OPTS / GRADLE_OPTS
     * 拆成参数列表。内置用户态没有 tr（GNU coreutils 那套被裁过），缺了它整条命令
     * 返回空，GRADLE_OPTS 里的 -Xmx 被静默丢掉 —— 构建退回 -Xmx64m，跑几十个任务就
     * OOM，报错还看着像内存泄漏。
     *
     * 那段的实质只是「按空白拆开、去掉引号、再拼给 java」，bash 的 eval 一步就够：
     *   eval "set -- $DEFAULT_JVM_OPTS $JAVA_OPTS $GRADLE_OPTS" '"$@"'
     * 双引号内变量先展开（引号字符留在串里），eval 再解析一次把它们去掉。
     */
    public static void patchGradleScript(File gradleHome) {
        File f = new File(gradleHome, "bin/gradle");
        if (!f.isFile()) return;
        try {
            String s = readAll(new FileInputStream(f));
            if (s.contains(PATCH_MARK)) return;

            String repl = Matcher.quoteReplacement(PATCH_MARK + "\n"
                    + "eval \"set -- $DEFAULT_JVM_OPTS $JAVA_OPTS $GRADLE_OPTS\" '\"$@\"'");
            String patched = s.replaceAll("(?s)eval \"set -- \\$\\(.*?\\)\" '\"\\$@\"'", repl);
            if (patched.equals(s)) {
                Log.w(TAG, "gradle 启动脚本没匹配到参数拼接段，保持原样");
                return;
            }
            // uname 在 /system/bin 里有，但脚本里那句 case 会把它当命令名打印，补个重定向
            patched = patched.replace("case \"$( uname )\" in", "case \"$( uname 2>/dev/null )\" in");
            // 脚本只被 bash 读，不会被 exec，重写后不用恢复可执行位
            writeText(f, patched);
            Log.i(TAG, "已修补 gradle 启动脚本");
        } catch (IOException e) {
            Log.w(TAG, "修补 gradle 启动脚本失败", e);
        }
    }

    /**
     * 内置示例工程 ~/hello，装完不用自己搭工程就能验证整条链路：
     *   cd ~/hello && gradle assembleDebug
     * 产物落在 app/build/outputs/apk/debug/app-debug.apk。
     *
     * 工程里不写任何仓库声明 —— AGP 和 androidx 全由 $GRADLE_USER_HOME/init.d 里
     * 那个脚本挂上去，这也是判断「离线仓库是否生效」最直接的信号。
     */
    private void stepSample(Progress p) throws IOException {
        if (ensureSample()) {
            p.line("› 示例工程已就位：~/hello（cd ~/hello && gradle assembleDebug）");
        }
    }

    private static boolean sampleComplete(File dir) {
        return new File(dir, "app/src/main/AndroidManifest.xml").isFile();
    }

    /**
     * 示例工程只留一份，直接在 /sdcard/TermIDE/hello 上（有存储权限时）：
     *   - ~/hello 改成指向它的软链，终端里 cd ~/hello 与文件管理器里 /sdcard/TermIDE/hello
     *     是同一个目录，不再「应用内一份 + 复制到 sdcard 一份」白占两倍空间；
     *   - 旧安装留在私有目录里的 ~/hello（连同 build/）在 sdcard 那份完整后直接删掉；
     *   - 还没授权存储权限时照旧放 ~/hello，等授权后由 {@link #ensureWorkspace()} 搬过去。
     * 返回 true 表示这次新建/搬迁了工程。
     */
    private boolean ensureSample() throws IOException {
        File priv = new File(home, "hello");
        boolean ext = Storage.hasAccess(ctx);
        boolean fresh = false;

        if (ext) {
            if (!workspace.isDirectory() && !workspace.mkdirs() && !workspace.isDirectory()) {
                throw new IOException("无法创建 " + workspace);
            }
            File target = new File(workspace, "hello");
            if (!sampleComplete(target)) {
                if (sampleComplete(priv) && !Fs.isSymlink(priv)) {
                    /* 老安装：私有目录里已经有一份（用户可能改过），搬到 sdcard；
                     * build/、.gradle/ 这些产物不跟着搬，到新位置重新编即可 */
                    Fs.copyProjectTree(priv, target);
                } else {
                    writeSample(target);
                }
                fresh = true;
            }
            /* 不管原来是真的私有目录还是旧软链，都换成指向 sdcard 那份的软链 */
            Fs.deleteTree(priv);
            try {
                Fs.forceLink(priv, target);
            } catch (ErrnoException e) {
                throw new IOException("建示例软链失败：" + e.getMessage());
            }
        } else {
            if (Fs.isSymlink(priv)) Fs.deleteTree(priv);   // 权限被收回后残留的悬空软链
            if (!sampleComplete(priv)) {
                writeSample(priv);
                fresh = true;
            }
        }
        return fresh;
    }

    /** 把示例工程写进 dir（目录不存在会先建好） */
    private void writeSample(File dir) throws IOException {
        writeText(new File(dir, "settings.gradle"),
                "rootProject.name = 'hello'\n"
                        + "include ':app'\n");

        writeText(new File(dir, "build.gradle"),
                "plugins {\n"
                        + "    id 'com.android.application' version '8.7.2' apply false\n"
                        + "}\n");

        writeText(new File(dir, "gradle.properties"),
                "# 仓库由 TermIDE 的 init.d 脚本注入，这里不需要写 repositories\n"
                        + "android.useAndroidX=true\n");

        writeText(new File(dir, "app/build.gradle"),
                "plugins { id 'com.android.application' }\n"
                        + "\n"
                        + "android {\n"
                        + "    namespace 'com.hello'\n"
                        + "    compileSdk 35\n"
                        + "    buildToolsVersion '34.0.0'\n"
                        + "\n"
                        + "    defaultConfig {\n"
                        + "        applicationId 'com.hello'\n"
                        + "        minSdk 24\n"
                        + "        targetSdk 35\n"
                        + "        versionCode 1\n"
                        + "        versionName '1.0'\n"
                        + "    }\n"
                        + "\n"
                        + "    compileOptions {\n"
                        + "        sourceCompatibility JavaVersion.VERSION_17\n"
                        + "        targetCompatibility JavaVersion.VERSION_17\n"
                        + "    }\n"
                        + "}\n");

        writeText(new File(dir, "app/src/main/AndroidManifest.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                        + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                        + "    <application android:label=\"@string/app_name\">\n"
                        + "        <activity android:name=\".MainActivity\" android:exported=\"true\">\n"
                        + "            <intent-filter>\n"
                        + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                        + "                <category android:name=\"android.intent.category.LAUNCHER\" />\n"
                        + "            </intent-filter>\n"
                        + "        </activity>\n"
                        + "    </application>\n"
                        + "</manifest>\n");

        writeText(new File(dir, "app/src/main/res/values/strings.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                        + "<resources>\n"
                        + "    <string name=\"app_name\">Hello</string>\n"
                        + "    <string name=\"hello\">hello from TermIDE</string>\n"
                        + "</resources>\n");

        writeText(new File(dir, "app/src/main/java/com/hello/MainActivity.java"),
                "package com.hello;\n"
                        + "\n"
                        + "import android.app.Activity;\n"
                        + "import android.os.Bundle;\n"
                        + "import android.widget.TextView;\n"
                        + "\n"
                        + "public class MainActivity extends Activity {\n"
                        + "    @Override\n"
                        + "    protected void onCreate(Bundle b) {\n"
                        + "        super.onCreate(b);\n"
                        + "        TextView tv = new TextView(this);\n"
                        + "        tv.setText(R.string.hello);\n"
                        + "        setContentView(tv);\n"
                        + "    }\n"
                        + "}\n");
    }

    /**
     * 设备存储工作区。
     *
     * HOME 仍然留在私有目录：JDK、Gradle 缓存、pty 都依赖它，搬出去会踩 noexec 和文件锁。
     * 但工程文件要能在文件管理器 / 数据线里看到，所以工程直接放在 /sdcard/TermIDE，
     * 并在 ~ 下放两条软链：~/sdcard → 设备存储根，~/workspace → 工作区。
     * 终端里 `cd ~/sdcard` 就能进，bash 是 fork 出来的，继承同样的访问权。
     */
    private void stepExternal(Progress p) {
        if (!Storage.hasAccess(ctx)) {
            p.line("\u001b[38;5;244m· 未授予存储权限，/sdcard 暂不可用（Project 面板里可开启）\u001b[0m");
            return;
        }
        try {
            ensureWorkspace();
            p.line("› 设备存储工作区：/sdcard/TermIDE（终端里 ~/sdcard 直达）");
        } catch (Exception e) {
            p.line("\u001b[38;5;214m!\u001b[0m 工作区初始化失败：" + e.getMessage());
        }
    }

    /**
     * 建工作区、把示例工程与私有目录里的工程搬进 /sdcard/TermIDE、在 ~ 下建软链。
     * 授权完成后可以随时再调一次，不用重启 App。
     */
    public void ensureWorkspace() throws IOException {
        if (!Storage.hasAccess(ctx)) throw new IOException("还没有存储权限");
        if (!workspace.isDirectory() && !workspace.mkdirs() && !workspace.isDirectory()) {
            throw new IOException("无法创建 " + workspace);
        }
        ensureSample();
        migratePrivateProjects();
        try {
            Fs.forceLink(new File(home, "sdcard"), Storage.externalRoot());
            Fs.forceLink(new File(home, "workspace"), workspace);
        } catch (ErrnoException e) {
            throw new IOException("建软链失败：" + e.getMessage());
        }
    }

    /**
     * 把「还没授权存储时」建在应用私有 projects/ 里的工程搬到 /sdcard/TermIDE。
     * 搬（复制后删源）而不是留副本；build/、.gradle/ 不跟着搬，到 sdcard 上重新编即可。
     * 目标位置已有同名工程时不覆盖，私有的那份原样留着。
     */
    private void migratePrivateProjects() {
        File privRoot = new File(files, "projects");
        File[] kids = privRoot.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (!k.isDirectory() || k.getName().startsWith(".")) continue;
            File dst = new File(workspace, k.getName());
            if (dst.exists()) continue;
            try {
                Fs.copyProjectTree(k, dst);
                Fs.deleteTree(k);
            } catch (IOException e) {
                Fs.deleteTree(dst);   // 半成品清掉，源目录原样保留
                Log.w(TAG, "迁移私有工程失败：" + k, e);
            }
        }
    }

    private void requireSpace(int mb, String what) throws IOException {
        long free = files.getUsableSpace();
        if (free > 0 && free < (long) mb * 1024 * 1024) {
            throw new IOException("存储空间不足：" + what + " 需要约 " + mb
                    + " MB，当前可用 " + (free / 1024 / 1024) + " MB");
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
            /* $PREFIX/bin 与 $JAVA_HOME/bin 都要，脚本和 gradle 检查的是后者。
             * 注意是「当前生效的 JDK」（内置 jre 或用户下载的 toolchains/jdk-*）。 */
            File jdkBin = new File(activeJdk, "bin");
            Fs.forceLink(new File(prefix, "bin/java"), shim);
            Fs.forceLink(new File(prefix, "bin/javac"), shim);
            Fs.forceLink(new File(jdkBin, "java"), shim);
            Fs.forceLink(new File(jdkBin, "javac"), shim);
            /* gradle 也是同一个 shim：它按 argv[0] 分流成「exec bash <GRADLE_HOME>/bin/gradle」 */
            Fs.forceLink(new File(prefix, "bin/gradle"), shim);

            /*
             * JDK 自带的工具同理：bin/jlink 之类都是 6 KB 的 launcher，靠 libjli 从
             * /proc/self/exe 反推 java.home，软链到 nativeLibraryDir 之后必然失败。
             * shim 里有一张表，按 argv[0] 找到「模块 + 主类」直接跑。
             * jlink / jmod 是 AGP 的 JdkImageTransform 用的（source ≥ 9 必走）。
             */
            String[] jdkTools = {"jlink", "jmod", "jar", "keytool"};
            for (String t : jdkTools) {
                Fs.forceLink(new File(jdkBin, t), shim);
            }
        }

        linked += linkTool("aapt2", "libaapt2.so");
        linked += linkTool("zipalign", "libzipalign.so");

        /*
         * AGP 不看 PATH，它按 SDK 布局去 build-tools/<ver>/ 找工具。
         *
         * 而且 BuildToolInfo.isValid() 会把该版本「应当存在」的工具逐个
         * File.exists() 一遍，缺一个就报 "Build-tool 34.0.0 is missing XXX"，
         * 在算任务依赖的阶段就整条构建失败 —— 哪怕那个工具根本不会被调用。
         *
         * 34.0.0 在 Linux 上要求：aapt aapt2 aidl zipalign dexdump split-select
         * 再加 core-lambda-stubs.jar（sdk.zip 里已经带了真的）。
         * sdk.zip 是从 Windows SDK 目录抄的骨架，里面只有 xxx.exe，
         * 而 Linux 侧要的是不带后缀的名字 —— 所以这里逐个补上。
         *
         * 其中只有 aapt2 / zipalign 是真二进制（nativeLibraryDir 里的），
         * 另外四个指向 libtoolstub.so，只为过存在性检查，真被调用会打印说明。
         */
        linked += linkInBuildTools("aapt2", "libaapt2.so");
        linked += linkInBuildTools("zipalign", "libzipalign.so");
        linked += linkInBuildTools("aapt", "libtoolstub.so");
        linked += linkInBuildTools("aidl", "libtoolstub.so");
        linked += linkInBuildTools("dexdump", "libtoolstub.so");
        linked += linkInBuildTools("split-select", "libtoolstub.so");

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

    /** 在 sdk/build-tools/34.0.0/ 下建链：AGP 按 SDK 布局找工具，不看 PATH */
    private int linkInBuildTools(String name, String lib) throws Exception {
        File target = new File(nativeDir, lib);
        if (!target.isFile()) return 0;
        File dir = new File(sdk, "build-tools/34.0.0");
        if (!dir.isDirectory()) return 0;
        Fs.forceLink(new File(dir, name), target);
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
        String sj = activeJdk.getAbsolutePath();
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

        /* Gradle：$GRADLE_HOME 给启动脚本定位 lib，$GRADLE_USER_HOME 放配置/缓存/init.d */
        env.put("GRADLE_HOME", activeGradle.getAbsolutePath());
        env.put("GRADLE_USER_HOME", gradleUser.getAbsolutePath());
        /*
         * GRADLE_OPTS 会被启动脚本拼进 JVM 参数（补丁后的 eval 那行），排在
         * DEFAULT_JVM_OPTS 后面，JVM 以最后一个 -Xmx 为准，所以这里能盖掉默认的 64m。
         *
         * -Dorg.gradle.native=false 必须走 -D 而不是只写 gradle.properties：
         * launcher JVM 在解析 gradle.properties 之前就已经初始化了 NativeServices，
         * 只有真正的 system property 才拦得住它去 dlopen native-platform（glibc 的
         * .so 在 bionic 上必然失败）。
         */
        env.put("GRADLE_OPTS", "-Xmx1536m -Xms64m"
                + " -XX:MaxMetaspaceSize=512m"
                + " -XX:-UsePerfData"
                + " -Dorg.gradle.native=false"
                + " -Dorg.gradle.vfs.watch=false"
                + " -Djdk.lang.Process.launchMechanism=FORK"
                + " -Djava.net.preferIPv4Stack=true"
                + " -Djava.io.tmpdir=" + tmp.getAbsolutePath()
                + " -Duser.home=" + homePath()
                + " -Dfile.encoding=UTF-8");
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("EXTERNAL_STORAGE", Storage.externalRoot().getAbsolutePath());

        /*
         * git 是 Termux 官方的包（含 git-remote-http + libcurl + openssl 4），
         * 它把 exec 路径编译死成了 Termux 的 /data/data/com.termux/...，
         * 在这里对不上，必须用 GIT_EXEC_PATH 指到我们软链出来的 libexec/git-core，
         * 否则 git clone https:// 找不到 git-remote-https，只会报
         * "git: 'remote-https' is not a git command"。
         */
        env.put("GIT_EXEC_PATH", sp + "/libexec/git-core");
        env.put("TERMIDE_WORKSPACE", workspace.getAbsolutePath());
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
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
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
