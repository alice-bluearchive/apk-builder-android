package com.apkbuilder.studio.ext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.EditText;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import dalvik.system.DexClassLoader;

/**
 * 扩展的扫描、加载、安装。
 *
 * 扩展 = 一个目录：manifest.json + classes.dex（可选 assets/）。
 * 用 DexClassLoader 把 classes.dex 挂到主 App 的 ClassLoader 下面，
 * 反射出 entryClass 并 cast 成 {@link IExtension}。
 *
 * 和旧工程的区别：这里不再有「侧边栏面板」这种重 UI 扩展点 —— 手机屏幕放不下，
 * 扩展目前只注册命令（出现在 ⋯ 菜单里），需要交互就用 host 提供的几个对话框。
 */
public final class ExtensionManager {

    private static final String TAG = "TermIDE-ext";
    private static ExtensionManager inst;

    public static synchronized ExtensionManager get(Context c) {
        if (inst == null) inst = new ExtensionManager(c.getApplicationContext());
        return inst;
    }

    public interface Bridge {
        File projectRoot();

        File currentFile();

        String editorText();

        void insertText(String text);

        void toast(String msg);
    }

    public interface ImportCallback {
        void onSuccess(ExtensionInfo info);

        void onError(String msg);
    }

    public static final class MenuItem {
        public final String title;
        public final Runnable action;
        public final String extId;

        MenuItem(String title, Runnable action, String extId) {
            this.title = title;
            this.action = action;
            this.extId = extId;
        }
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<ExtensionInfo> installed = new ArrayList<>();
    private final List<IExtension> loaded = new ArrayList<>();
    private final List<MenuItem> menuItems = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();

    private WeakReference<Activity> activity = new WeakReference<>(null);
    private Bridge bridge;
    private boolean initialized;

    private ExtensionManager(Context c) {
        this.ctx = c;
    }

    public void setBridge(Bridge b) {
        this.bridge = b;
    }

    public void setActivity(Activity a) {
        this.activity = new WeakReference<>(a);
    }

    public File extRoot() {
        File f = new File(ctx.getFilesDir(), "extensions");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public synchronized void ensureInit() {
        if (initialized) return;
        initialized = true;
        reloadInternal();
    }

    public synchronized void reload() {
        initialized = true;
        reloadInternal();
    }

    public List<ExtensionInfo> installed() {
        ensureInit();
        return new ArrayList<>(installed);
    }

    public List<MenuItem> menuItems() {
        ensureInit();
        return new ArrayList<>(menuItems);
    }

    public List<String> errors() {
        return new ArrayList<>(errors);
    }

    /* ============================ 加载 ============================ */

    private void reloadInternal() {
        for (IExtension e : loaded) {
            try {
                e.onUnload();
            } catch (Throwable ignored) {
            }
        }
        loaded.clear();
        menuItems.clear();
        installed.clear();
        errors.clear();

        File[] kids = extRoot().listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (!k.isDirectory()) continue;
            try {
                ExtensionInfo info = ExtensionInfo.fromManifest(k);
                File dex = new File(k, "classes.dex");
                if (!dex.isFile() || !isDex(dex)) throw new Exception("classes.dex 缺失或格式不对");
                installed.add(info);
                loadOne(info);
            } catch (Throwable t) {
                errors.add(k.getName() + ": " + t.getMessage());
                Log.w(TAG, "load " + k.getName() + " failed", t);
            }
        }
    }

    private void loadOne(ExtensionInfo info) throws Exception {
        File dex = new File(info.dir, "classes.dex");
        File opt = new File(ctx.getCacheDir(), "ext_opt/" + info.id);
        if (!opt.exists() && !opt.mkdirs()) throw new IOException("建不了优化目录");

        DexClassLoader loader = new DexClassLoader(dex.getAbsolutePath(),
                opt.getAbsolutePath(), null, ctx.getClassLoader());
        Object obj = loader.loadClass(info.entryClass).newInstance();
        if (!(obj instanceof IExtension)) throw new Exception("entryClass 没有实现 IExtension");
        IExtension ext = (IExtension) obj;
        ext.onLoad(new HostImpl(info));
        loaded.add(ext);
        Log.i(TAG, "loaded " + info.id + " v" + info.version);
    }

    private static boolean isDex(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] magic = new byte[4];
            if (in.read(magic) != 4) return false;
            return magic[0] == 'd' && magic[1] == 'e' && magic[2] == 'x' && magic[3] == '\n';
        } catch (IOException e) {
            return false;
        }
    }

    /* ============================ 安装 / 卸载 ============================ */

    public void importZip(final File zip, final ImportCallback cb) {
        new Thread(() -> {
            File tmp = new File(ctx.getCacheDir(), "ext_import_" + System.currentTimeMillis());
            try {
                deleteTree(tmp);
                if (!tmp.mkdirs()) throw new IOException("建不了临时目录");
                unzip(zip, tmp);

                ExtensionInfo info = ExtensionInfo.fromManifest(tmp);
                File dex = new File(tmp, "classes.dex");
                if (!dex.isFile() || !isDex(dex)) throw new IOException("classes.dex 缺失或格式不对");

                File dst = new File(extRoot(), info.id);
                if (dst.exists()) deleteTree(dst);
                if (!tmp.renameTo(dst)) {
                    copyTree(tmp, dst);
                    deleteTree(tmp);
                }

                main.post(() -> {
                    reload();
                    cb.onSuccess(info);
                });
            } catch (Exception e) {
                deleteTree(tmp);
                main.post(() -> cb.onError(e.getMessage()));
            }
        }, "ext-import").start();
    }

    public void uninstall(String id) {
        File dir = new File(extRoot(), id);
        deleteTree(dir);
        reload();
    }

    private static void unzip(File zip, File out) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            byte[] buf = new byte[8192];
            while ((e = zis.getNextEntry()) != null) {
                File target = new File(out, e.getName());
                String base = out.getCanonicalPath();
                if (!target.getCanonicalPath().startsWith(base + File.separator)
                        && !target.getCanonicalPath().equals(base)) {
                    throw new IOException("压缩包里有非法路径：" + e.getName());
                }
                if (e.isDirectory()) {
                    target.mkdirs();
                } else {
                    File p = target.getParentFile();
                    if (p != null) p.mkdirs();
                    try (OutputStream os = new FileOutputStream(target)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) os.write(buf, 0, n);
                    }
                }
                zis.closeEntry();
            }
        }
    }

    private static void copyTree(File from, File to) throws IOException {
        if (from.isDirectory()) {
            if (!to.exists() && !to.mkdirs()) throw new IOException("mkdirs " + to);
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(to, k.getName()));
        } else {
            File p = to.getParentFile();
            if (p != null) p.mkdirs();
            try (InputStream in = new FileInputStream(from);
                 OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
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

    /* ============================ 宿主实现 ============================ */

    private final class HostImpl implements ExtensionHost {
        private final ExtensionInfo info;

        HostImpl(ExtensionInfo info) {
            this.info = info;
        }

        @Override
        public Context getAppContext() {
            return ctx;
        }

        @Override
        public File getProjectRoot() {
            return bridge == null ? null : bridge.projectRoot();
        }

        @Override
        public File getCurrentFile() {
            return bridge == null ? null : bridge.currentFile();
        }

        @Override
        public String getEditorText() {
            return bridge == null ? "" : bridge.editorText();
        }

        @Override
        public void insertText(String text) {
            if (bridge == null || text == null) return;
            main.post(() -> bridge.insertText(text));
        }

        @Override
        public void registerMenuItem(String title, Runnable action) {
            if (title == null || action == null) return;
            menuItems.add(new MenuItem(title, action, info.id));
        }

        @Override
        public void log(String msg) {
            Log.d(TAG, "[" + info.id + "] " + msg);
        }

        @Override
        public void toast(String msg) {
            main.post(() -> {
                Activity a = activity.get();
                if (a != null) android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_SHORT).show();
                else if (bridge != null) bridge.toast(msg);
            });
        }

        @Override
        public void showMessage(String title, String message) {
            main.post(() -> {
                Activity a = activity.get();
                if (a == null || a.isFinishing()) return;
                new AlertDialog.Builder(a).setTitle(title).setMessage(message)
                        .setPositiveButton("知道了", null).show();
            });
        }

        @Override
        public void showInput(String title, String hint, String def, OnInput cb) {
            main.post(() -> {
                Activity a = activity.get();
                if (a == null || a.isFinishing()) return;
                EditText et = new EditText(a);
                et.setHint(hint);
                et.setText(def == null ? "" : def);
                et.setSelection(et.getText().length());
                new AlertDialog.Builder(a).setTitle(title).setView(et)
                        .setPositiveButton("确定", (d, w) -> {
                            if (cb != null) cb.onInput(et.getText().toString());
                        })
                        .setNegativeButton("取消", null).show();
            });
        }

        @Override
        public File getExtensionDir() {
            return info.dir;
        }
    }

    /** 给扩展管理页用：读一个 zip 的 manifest 做预览 */
    public static JSONObject peekManifest(File zip) throws Exception {
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if ("manifest.json".equals(e.getName())) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = zis.read(buf)) > 0) bo.write(buf, 0, n);
                    return new JSONObject(bo.toString("UTF-8"));
                }
                zis.closeEntry();
            }
        }
        throw new Exception("压缩包里没有 manifest.json");
    }
}
