package com.apkbuilder.studio;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import java.io.File;

/**
 * 外部存储（/sdcard）访问。
 *
 * 为什么必须申请 MANAGE_EXTERNAL_STORAGE：
 *   Android 11 起分区存储，App 只能自由读写自己的 Android/data/&lt;pkg&gt; 目录。
 *   /sdcard 上别的位置连 listFiles() 都返回 null（不是空数组），更别说写。
 *   想「工程文件在文件管理器 / 数据线里能看到、也能直接改」只有两条路：
 *
 *   1. SAF（ACTION_OPEN_DOCUMENT_TREE）：官方推荐，但拿到的是 content:// URI，
 *      终端里的 bash、gradle、javac 完全用不了 —— 它们只会 open(2) 真实路径；
 *   2. MANAGE_EXTERNAL_STORAGE（所有文件访问权限）：Termux、MT 管理器走的路。
 *      授权后 /sdcard 就是一个普通目录，fork 出去的 bash 也继承同样的访问权。
 *
 *   这是自用工具，选 2。上架 Google Play 会被拒（需要专项申报），这里不涉及。
 *
 * 注意：这个权限没有运行时弹窗，只能跳到系统设置页让用户手动开，
 * 所以调用方要先用 {@link #hasAccess(Context)} 判断，再决定是否引导。
 */
public final class Storage {

    private Storage() {
    }

    /** startActivityForResult 的请求码 */
    public static final int REQ_MANAGE = 0x5101;
    public static final int REQ_LEGACY = 0x5102;

    /** 设备存储根目录，通常是 /storage/emulated/0 */
    public static File externalRoot() {
        try {
            File f = Environment.getExternalStorageDirectory();
            if (f != null) return f;
        } catch (Throwable ignored) {
        }
        return new File("/storage/emulated/0");
    }

    /** TermIDE 在设备存储上的工作区：/sdcard/TermIDE */
    public static File workspace() {
        return new File(externalRoot(), "TermIDE");
    }

    /**
     * 现在能不能自由读写 /sdcard。
     * Android 11+ 看「所有文件访问权限」；10 及以下看旧的外部存储读写权限。
     */
    public static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return Environment.isExternalStorageManager();
            } catch (Throwable t) {
                return false;
            }
        }
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 是否需要走运行时权限弹窗（只有 Android 10 及以下） */
    public static boolean needsRuntimeDialog(Context c) {
        return Build.VERSION.SDK_INT < 30
                && c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    /** 跳系统设置页申请「所有文件访问权限」，失败则逐级降级 */
    public static void request(Activity a) {
        if (Build.VERSION.SDK_INT >= 30) {
            Intent app = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + a.getPackageName()));
            if (start(a, app)) return;

            Intent all = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            if (start(a, all)) return;

            /* 有些 ROM 把上面两个都裁了，退到应用详情页让用户自己找 */
            Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.getPackageName()));
            start(a, details);
        } else {
            a.requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_LEGACY);
        }
    }

    private static boolean start(Activity a, Intent i) {
        try {
            a.startActivityForResult(i, REQ_MANAGE);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 目录能不能列出来。
     * 注意区分「空目录」（返回长度为 0 的数组）和「没权限」（返回 null）——
     * Android 11 上 /sdcard/Android/data 就是后者，UI 必须给出可读提示，
     * 否则用户看到的是一个莫名其妙的白板。
     */
    public static boolean listable(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        return dir.listFiles() != null;
    }

    /** 给 UI 用的一句话说明 */
    public static String deniedHint() {
        return "需要「所有文件访问权限」才能读写 /sdcard。\n"
                + "授权后工程会放在 /sdcard/TermIDE，数据线和文件管理器都能看到。";
    }
}
