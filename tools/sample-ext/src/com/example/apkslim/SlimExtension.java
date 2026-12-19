package com.example.apkslim;

import android.os.Build;

import com.apkbuilder.studio.ext.ExtensionHost;
import com.apkbuilder.studio.ext.IExtension;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * APK Slim：构建后自动给 APK 瘦身（演示 v2.1 的 APK 优化器扩展点）。
 *
 * 注册了两个优化器：
 *   1. 清冗余条目：META-INF 根下的旧签名与库元数据（*.SF / *.RSA / *.DSA / *.EC /
 *      MANIFEST.MF / *.version / *.kotlin_module）、kotlin-tooling-metadata.json、
 *      DebugProbesKt.bin —— 运行时用不到，改完宿主会重新签名，照样能装；
 *      META-INF/services 之类运行时要读的子目录不动。
 *   2. 去掉本机用不到的 ABI：只保留 android.os.Build.SUPPORTED_ABIS 里的 ABI 的 lib/<abi>/…
 *      （自用只装本机时很省体积；要分享给别的机型就把这个优化器的扩展停用/卸载）。
 *
 * 编译打包：bash tools/sample-ext/build.sh apkslim
 */
public final class SlimExtension implements IExtension {

    private ExtensionHost host;

    @Override
    public String getId() {
        return "apkslim";
    }

    @Override
    public String getName() {
        return "APK Slim";
    }

    @Override
    public String getVersion() {
        return "1.0";
    }

    @Override
    public void onLoad(final ExtensionHost h) {
        this.host = h;

        h.registerApkOptimizer("清冗余条目", ctx -> {
            String[] names = ctx.entryNames();
            if (names == null || names.length == 0) return null;
            int removed = 0;
            long freed = 0;
            StringBuilder shown = new StringBuilder();
            for (String n : names) {
                if (n == null || n.endsWith("/") || !isRedundant(n)) continue;
                long size = ctx.entrySize(n);
                if (!ctx.removeEntry(n)) continue;
                removed++;
                if (size > 0) freed += size;
                ctx.log("删除 " + n + "（" + size + " B）");
                if (removed <= 4) {
                    if (shown.length() > 0) shown.append("、");
                    shown.append(n);
                }
            }
            if (removed == 0) return null;
            return "删掉 " + removed + " 个冗余条目（未压缩约 " + fmt(freed) + "）："
                    + shown + (removed > 4 ? " 等" : "");
        });

        /* 本机支持的 ABI 列表；拿不到就当 arm64-v8a（这 App 本身只带 arm64） */
        final Set<String> abis = new HashSet<>();
        try {
            if (Build.SUPPORTED_ABIS != null) {
                for (String s : Build.SUPPORTED_ABIS) if (s != null && !s.isEmpty()) abis.add(s);
            }
        } catch (Throwable ignored) {
        }
        if (abis.isEmpty()) abis.add("arm64-v8a");

        h.registerApkOptimizer("去掉本机用不到的 ABI", ctx -> {
            String[] names = ctx.entryNames();
            if (names == null || names.length == 0) return null;
            int removed = 0;
            long freed = 0;
            Set<String> dropped = new TreeSet<>();
            for (String n : names) {
                if (n == null || !n.startsWith("lib/")) continue;
                int slash = n.indexOf('/', 4);
                if (slash < 0) continue;
                String abi = n.substring(4, slash);
                if (abis.contains(abi)) continue;
                long size = ctx.entrySize(n);
                if (ctx.removeEntry(n)) {
                    dropped.add(abi);
                    if (!n.endsWith("/")) {
                        removed++;
                        if (size > 0) freed += size;
                    }
                }
            }
            if (dropped.isEmpty()) return null;
            ctx.log("本机 ABI：" + abis);
            ctx.log("删掉的 ABI 目录：" + dropped);
            return "去掉本机用不到的多余 ABI " + dropped + "（约 " + fmt(freed) + "）";
        });
        h.log("loaded");
    }

    @Override
    public void onUnload() {
        if (host != null) host.log("unloaded");
    }

    /** 判断条目是不是「运行时用不到、删了不心疼」的冗余文件 */
    static boolean isRedundant(String name) {
        if (name.equals("kotlin-tooling-metadata.json")) return true;
        if (name.equals("DebugProbesKt.bin")) return true;
        if (name.startsWith("META-INF/")) {
            String f = name.substring("META-INF/".length());
            /* 只清 META-INF 根下的文件；services/ 等子目录运行时要读，不动 */
            if (f.isEmpty() || f.indexOf('/') >= 0) return false;
            String u = f.toUpperCase(Locale.ROOT);
            if (u.equals("MANIFEST.MF")) return true;
            if (u.endsWith(".SF") || u.endsWith(".RSA") || u.endsWith(".DSA") || u.endsWith(".EC")) return true;
            if (u.endsWith(".VERSION")) return true;
            return u.endsWith(".KOTLIN_MODULE");
        }
        return false;
    }

    private static String fmt(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
    }
}
