package com.apkbuilder.studio;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 文件系统小工具。
 *
 * 有一条教训值得写死在这里：Android 的 File.exists() 跟着软链走，
 * 指向已经不存在的目标的「悬空软链」会返回 false；getCanonicalFile() 同理。
 * 上一个大版本就栽在这上面 —— 覆盖安装后 nativeLibraryDir 换路径，旧软链全悬空，
 * deleteTree 认为目录不存在直接跳过，结果一个都没删，建链又撞 EEXIST。
 *
 * 所以这里：判断软链只用 Os.lstat，删除一律无条件 delete。
 */
public final class Fs {

    public interface Progress {
        void onEntry(String name, int files, long bytes);
    }

    private Fs() {
    }

    public static boolean isSymlink(File f) {
        try {
            StructStat st = Os.lstat(f.getAbsolutePath());
            return (st.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFLNK;
        } catch (ErrnoException e) {
            return false;
        }
    }

    /**
     * 无条件递归删除：对不存在的路径 delete 只返回 false，对悬空软链 unlink 的是链接本身。
     * 软链单独处理：对「指向目录的软链」listFiles() 会跟进去列出目标目录的内容，
     * 递归下去就把别人（比如 /sdcard 上那份）的文件删了。所以碰到软链只 unlink 链接本身。
     */
    public static void deleteTree(File f) {
        if (f == null) return;
        if (isSymlink(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteTree(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** 强制建链（先删旧的，撞 EEXIST 再删一次） */
    public static void forceLink(File link, File target) throws ErrnoException {
        File parent = link.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        //noinspection ResultOfMethodCallIgnored
        link.delete();
        String t = target.getAbsolutePath();
        String l = link.getAbsolutePath();
        try {
            Os.symlink(t, l);
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.EEXIST) {
                //noinspection ResultOfMethodCallIgnored
                link.delete();
                Os.symlink(t, l);
            } else {
                throw e;
            }
        }
    }

    /** 递归复制目录（不保留权限/时间戳，够用来把示例工程铺到 /sdcard） */
    public static void copyTree(File from, File to) throws IOException {
        if (from.isDirectory()) {
            if (!to.isDirectory() && !to.mkdirs() && !to.isDirectory()) {
                throw new IOException("无法创建目录 " + to);
            }
            File[] kids = from.listFiles();
            if (kids == null) return;
            for (File k : kids) copyTree(k, new File(to, k.getName()));
            return;
        }
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建目录 " + parent);
        }
        try (InputStream in = new java.io.FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /**
     * 复制工程目录，但跳过构建产物与缓存：顶层 build/、.gradle/、.kotlin/、.idea/，
     * 以及模块下的 app/build、app/.cxx。
     *
     * 用途：把应用私有目录里的工程「搬」到 /sdcard/TermIDE 时用。build/ 里的东西
     * 在新位置重新编一次就有，原样搬过去既慢又白占一份空间（几十上百 MB）。
     * 只跳过浅层目录：src 下面用户自己的 java 包里叫 build 的目录不受影响。
     */
    public static void copyProjectTree(File from, File to) throws IOException {
        copyProjectTree(from, to, 0);
    }

    private static final java.util.Set<String> PROJECT_SKIP = new java.util.HashSet<>(
            java.util.Arrays.asList("build", ".gradle", ".kotlin", ".idea", ".cxx"));

    private static void copyProjectTree(File from, File to, int depth) throws IOException {
        if (from.isDirectory()) {
            if (depth >= 1 && depth <= 2 && PROJECT_SKIP.contains(from.getName())) return;
            if (!to.isDirectory() && !to.mkdirs() && !to.isDirectory()) {
                throw new IOException("无法创建目录 " + to);
            }
            File[] kids = from.listFiles();
            if (kids == null) return;
            for (File k : kids) copyProjectTree(k, new File(to, k.getName()), depth + 1);
            return;
        }
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建目录 " + parent);
        }
        try (InputStream in = new java.io.FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /**
     * 解压 zip 流到目录，返回条目数。
     * 用流式解压而不是 ZipFile：APK 里的 assets 本身就在 zip 里，没法随机访问。
     */
    public static int unzip(InputStream in, File dest, Progress progress) throws IOException {
        int files = 0;
        long bytes = 0;
        byte[] buf = new byte[64 * 1024];
        try (ZipInputStream zis = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String name = e.getName();
                File out = new File(dest, name);
                if (e.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    parent.mkdirs();
                }
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        os.write(buf, 0, n);
                        bytes += n;
                    }
                }
                files++;
                if (progress != null && (files % 8 == 0)) {
                    progress.onEntry(name, files, bytes);
                }
                zis.closeEntry();
            }
        }
        if (progress != null) progress.onEntry("", files, bytes);
        return files;
    }
}
