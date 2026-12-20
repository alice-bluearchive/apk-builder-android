package com.apkbuilder.studio.build;

import android.content.Context;
import android.util.Log;

import com.apkbuilder.studio.Bootstrap;
import com.apkbuilder.studio.ext.ExtensionManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 构建后 APK 优化流水线（宿主侧，后台线程调用）：
 *
 * <pre>
 *   扩展优化器改条目（ApkEdit）→ 写出新 APK → zipalign → apksigner 用 debug key 重新签名 → 原子替换原 APK
 * </pre>
 *
 * 为什么必须重新签名：APK 是带签名的 zip，优化器删/改/加了任何条目，原来的 v1/v2 签名都作废，
 * 不重签装上会提示「安装包未签名 / 签名校验失败」。重签用 build-tools 里的 apksigner.jar
 * （纯 Java CLI，随 sdk.zip 一起带到设备上），通过用户态 JDK 跑 ApkSignerTool；
 * 签名证书用 AGP 生成的 ~/.android/debug.keystore（store/key 密码都是 android）。
 */
public final class ApkPipeline {

    private static final String TAG = "TermIDE-apkopt";
    /** build-tools 里带的 apksigner CLI jar（含 ApkSignerTool + apksig 库，纯 Java） */
    private static final String APKSIGNER_REL = "build-tools/34.0.0/lib/apksigner.jar";
    private static final String KEYSTORE_REL = ".android/debug.keystore";
    private static final long CMD_TIMEOUT_MS = 180_000L;

    public static final class Result {
        public String apkName = "";
        public long bytesBefore;
        public long bytesAfter;
        public boolean changed;
        public boolean ok = true;
        public String error;
        public final List<String> lines = new ArrayList<>();
        public long millis;
    }

    private ApkPipeline() {
    }

    /** 当前环境能不能做重签名：zipalign、apksig jar、debug keystore 缺一不可；返回 null 表示齐了 */
    public static String missingTool(Context c, Bootstrap bs) {
        if (bs == null) return "工具链还没准备好";
        File zipAlign = new File(bs.getSdk(), "build-tools/34.0.0/zipalign");
        if (!zipAlign.exists()) return "缺少 zipalign（" + zipAlign.getAbsolutePath() + "）";
        File apksig = new File(bs.getSdk(), APKSIGNER_REL);
        if (!apksig.isFile()) return "缺少 apksigner（" + apksig.getAbsolutePath() + "）";
        File ks = new File(bs.getHome(), KEYSTORE_REL);
        if (!ks.isFile()) return "缺少 debug 签名证书（" + ks.getAbsolutePath() + "），先构建一次";
        return null;
    }

    /** 优化一个 APK：先跑扩展优化器，改了就 zipalign + 重签 + 替换。任何一步失败都保留原 APK */
    public static Result process(Context c, Bootstrap bs, ExtensionManager ext, File apk, File projectRoot) {
        Result r = new Result();
        r.apkName = apk.getName();
        r.bytesBefore = apk.length();
        r.bytesAfter = r.bytesBefore;
        long t0 = System.currentTimeMillis();
        File work = new File(c.getCacheDir(), "apkopt");
        try {
            String miss = missingTool(c, bs);
            if (miss != null) {
                r.ok = false;
                r.error = miss;
                return r;
            }
            deleteTree(work);
            if (!work.mkdirs() && !work.isDirectory()) throw new IOException("建不了临时目录 " + work);

            /* 1) 扩展优化器：纯条目级改写，结果写到 opt.apk */
            File optOut = new File(work, "opt.apk");
            ExtensionManager.OptResult or = ext.optimizeApk(apk, projectRoot, optOut);
            r.lines.addAll(or.lines);
            for (String e : or.errors) r.lines.add("\u2717 " + e);
            if (!or.changed) {
                r.lines.add("优化器都执行了，没有条目被改动");
                r.ok = or.errors.isEmpty();
                if (!r.ok) r.error = "有优化器执行失败";
                return r;
            }

            /* 2) zipalign：重写 zip 之后未压缩条目（resources.arsc / .so 等）的偏移要重新对齐 */
            File aligned = new File(work, "aligned.apk");
            String zipalign = new File(bs.getSdk(), "build-tools/34.0.0/zipalign").getAbsolutePath();
            CmdOut zr = run(bs, work, zipalign, "-f", "-p", "4",
                    optOut.getAbsolutePath(), aligned.getAbsolutePath());
            if (zr.code != 0 || !aligned.isFile()) {
                r.ok = false;
                r.error = "zipalign 失败（退出码 " + zr.code + "）：" + tail(zr.text, 400);
                return r;
            }

            /* 3) 重新签名：apksigner CLI 是纯 Java，用用户态 JDK 跑 ApkSignerTool */
            File signed = new File(work, "signed.apk");
            File java = new File(bs.getJre(), "bin/java");
            File apksigner = new File(bs.getSdk(), APKSIGNER_REL);
            File ks = new File(bs.getHome(), KEYSTORE_REL);
            CmdOut sr = run(bs, work,
                    java.getAbsolutePath(),
                    "-cp", apksigner.getAbsolutePath(),
                    "com.android.apksigner.ApkSignerTool", "sign",
                    "--ks", ks.getAbsolutePath(),
                    "--ks-key-alias", "androiddebugkey",
                    "--ks-pass", "pass:android",
                    "--key-pass", "pass:android",
                    "--min-sdk-version", "24",
                    "--out", signed.getAbsolutePath(),
                    aligned.getAbsolutePath());
            if (sr.code != 0 || !signed.isFile()) {
                r.ok = false;
                r.error = "apksigner 重新签名失败（退出码 " + sr.code + "）：" + tail(sr.text, 600);
                return r;
            }

            /* 3.5) 自检：签完再 verify 一遍，确认新签名能过校验；不通过就保留原 APK 不动 */
            CmdOut vr = run(bs, work,
                    java.getAbsolutePath(),
                    "-cp", apksigner.getAbsolutePath(),
                    "com.android.apksigner.ApkSignerTool", "verify",
                    "--min-sdk-version", "24",
                    signed.getAbsolutePath());
            if (vr.code != 0) {
                r.ok = false;
                r.error = "重新签名后自检不通过（退出码 " + vr.code + "）：" + tail(vr.text, 400);
                return r;
            }

            /* 4) 备份 + 原子替换：第一次优化前留一份 *.apk.orig（重新构建后会被新原件替换），
               再拷成同目录 .optnew、删旧改名，避免替换中途留下半截 APK */
            File backup = new File(apk.getParentFile(), apk.getName() + ".orig");
            if (!backup.exists()) {
                try {
                    copy(apk, backup);
                    r.lines.add("原 APK 已备份为 " + backup.getName() + "（可在 ⋯ 菜单恢复）");
                } catch (IOException ignored) {
                }
            }
            File staging = new File(apk.getParentFile(), apk.getName() + ".optnew");
            copy(signed, staging);
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            if (!staging.renameTo(apk)) {
                copy(staging, apk);
                //noinspection ResultOfMethodCallIgnored
                staging.delete();
            }
            r.changed = true;
            r.bytesAfter = apk.length();
            return r;
        } catch (Throwable t) {
            Log.w(TAG, "optimize " + apk + " failed", t);
            r.ok = false;
            r.error = String.valueOf(t.getMessage() == null ? t : t.getMessage());
            return r;
        } finally {
            r.millis = System.currentTimeMillis() - t0;
            deleteTree(work);
        }
    }

    /* ==================== 子进程 ==================== */

    private static final class CmdOut {
        int code = -1;
        String text = "";
    }

    /**
     * 用用户态环境跑一个命令（zipalign / java）。环境变量整套来自 Bootstrap.envArray()，
     * 因为 java shim 要靠 JAVA_HOME / LD_LIBRARY_PATH 找 libjvm。
     */
    private static CmdOut run(Bootstrap bs, File cwd, String... cmd) throws IOException {
        CmdOut out = new CmdOut();
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(cwd);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.clear();
        for (String kv : bs.envArray()) {
            int i = kv.indexOf('=');
            if (i > 0) env.put(kv.substring(0, i), kv.substring(i + 1));
        }
        final Process p = pb.start();
        final ByteArrayOutputStream bo = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            } catch (IOException ignored) {
            }
        }, "apkopt-io");
        reader.setDaemon(true);
        reader.start();
        long deadline = System.currentTimeMillis() + CMD_TIMEOUT_MS;
        while (true) {
            try {
                out.code = p.exitValue();
                break;
            } catch (IllegalThreadStateException running) {
                if (System.currentTimeMillis() > deadline) {
                    p.destroy();
                    out.code = -1;
                    out.text = "命令超时（" + (CMD_TIMEOUT_MS / 1000) + "s）";
                    return out;
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    p.destroy();
                    out.code = -1;
                    return out;
                }
            }
        }
        try {
            reader.join(2000);
        } catch (InterruptedException ignored) {
        }
        out.text = bo.toString("UTF-8");
        return out;
    }

    /* ==================== 小工具 ==================== */

    private static String tail(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : "…" + s.substring(s.length() - max);
    }

    private static void copy(File from, File to) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(from));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(to))) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
