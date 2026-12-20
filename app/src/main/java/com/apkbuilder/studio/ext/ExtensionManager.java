package com.apkbuilder.studio.ext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.EditText;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import dalvik.system.DexClassLoader;

/**
 * 扩展的扫描、加载、安装、事件分发。
 *
 * 扩展 = 一个目录：manifest.json + classes.dex（可选 assets/）。
 * 用 DexClassLoader 把 classes.dex 挂到主 App 的 ClassLoader 下面，
 * 反射出 entryClass 并 cast 成 {@link IExtension}。
 *
 * 扩展只能「注册命令」（出现在 ⋯ 菜单和命令面板里）+ 监听宿主事件，
 * 需要交互就用 host 提供的对话框 / Quick Pick。v2 起 host 能力覆盖编辑器选区、
 * 工程内文件读写、终端命令、扩展私有配置（见 {@link ExtensionHost}）。
 */
public final class ExtensionManager {

    private static final String TAG = "TermIDE-ext";
    private static final String STATE_PREFS = "ext_state";
    private static final String CFG_PREFIX = "ext_cfg_";
    /** readFile 的安全上限：4 MB，防止扩展一把读爆内存 */
    private static final long MAX_READ = 4L * 1024 * 1024;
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

        int[] selection();

        void replaceRange(int start, int end, String text);

        void setEditorText(String text);

        boolean saveCurrentFile();

        boolean openFile(File f);

        void runInTerminal(String command);
    }

    public interface ImportCallback {
        void onSuccess(ExtensionInfo info);

        void onError(String msg);
    }

    public static final class MenuItem {
        public final String title;
        public final Runnable action;
        public final String extId;
        public final String extName;

        MenuItem(String title, Runnable action, String extId, String extName) {
            this.title = title;
            this.action = action;
            this.extId = extId;
            this.extName = extName;
        }
    }

    private static final class EventSub {
        final String extId;
        final String event;
        final ExtensionHost.EventListener listener;

        EventSub(String extId, String event, ExtensionHost.EventListener listener) {
            this.extId = extId;
            this.event = event;
            this.listener = listener;
        }
    }

    /** 扩展注册的一个 APK 优化器（构建后流水线用） */
    public static final class ApkOptEntry {
        public final String extId;
        public final String extName;
        public final String name;
        public final ExtensionHost.ApkOptimizer optimizer;

        ApkOptEntry(String extId, String extName, String name, ExtensionHost.ApkOptimizer optimizer) {
            this.extId = extId;
            this.extName = extName;
            this.name = name;
            this.optimizer = optimizer;
        }
    }

    /** optimizeApk 的结果：changed 时 outApk 已写好；lines / errors 直接进优化报告 */
    public static final class OptResult {
        public boolean changed;
        public final List<String> lines = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<ExtensionInfo> installed = new ArrayList<>();
    private final List<IExtension> loaded = new ArrayList<>();
    private final List<MenuItem> menuItems = new ArrayList<>();
    private final List<EventSub> eventSubs = new ArrayList<>();
    private final List<ApkOptEntry> apkOpts = new ArrayList<>();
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

    /* ============================ 启用 / 停用 ============================ */

    private SharedPreferences statePrefs() {
        return ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
    }

    public boolean isEnabled(String id) {
        return statePrefs().getBoolean("on:" + id, true);
    }

    public void setEnabled(String id, boolean on) {
        if (id == null) return;
        statePrefs().edit().putBoolean("on:" + id, on).apply();
        reload();
    }

    /* ============================ 事件 ============================ */

    /** 宿主在关键动作后调用：file.open / file.save / project.open / build.start */
    public void fireEvent(String event, String data) {
        if (event == null) return;
        final List<EventSub> snapshot;
        synchronized (this) {
            ensureInit();
            if (eventSubs.isEmpty()) return;
            snapshot = new ArrayList<>(eventSubs);
        }
        for (final EventSub s : snapshot) {
            if (!event.equals(s.event)) continue;
            ui(() -> {
                try {
                    s.listener.onEvent(event, data == null ? "" : data);
                } catch (Throwable t) {
                    Log.w(TAG, "event " + event + " in " + s.extId + " failed", t);
                }
            });
        }
    }

    /* ============================ 构建后 APK 优化器 ============================ */

    /** 已注册的 APK 优化器（顺序 = 扩展加载顺序 + 注册顺序） */
    public List<ApkOptEntry> apkOptimizers() {
        ensureInit();
        synchronized (this) {
            return new ArrayList<>(apkOpts);
        }
    }

    public boolean hasApkOptimizers() {
        ensureInit();
        synchronized (this) {
            return !apkOpts.isEmpty();
        }
    }

    /**
     * 对 apk 依次跑一遍所有已注册的优化器；有改动就把改写后的 APK 写到 outApk。
     * 某个优化器抛异常会回滚它自己的改动、记进 errors，其它优化器照常执行。
     */
    public OptResult optimizeApk(File apk, File projectRoot, File outApk) throws IOException {
        final OptResult res = new OptResult();
        final List<ApkOptEntry> opts = apkOptimizers();
        if (opts.isEmpty()) return res;
        try (ApkEdit edit = new ApkEdit(apk, projectRoot)) {
            for (ApkOptEntry o : opts) {
                ApkEdit.Snapshot snap = edit.snapshot();
                long t0 = System.currentTimeMillis();
                try {
                    String note = o.optimizer.optimize(edit);
                    long ms = System.currentTimeMillis() - t0;
                    if (note != null && !note.trim().isEmpty()) {
                        res.lines.add("[" + o.extName + " · " + o.name + "] " + note.trim() + "（" + ms + " ms）");
                    }
                    for (String l : edit.drainLogs()) res.lines.add("    · " + l);
                } catch (Throwable t) {
                    edit.restore(snap);
                    edit.drainLogs();
                    res.errors.add("[" + o.extName + " · " + o.name + "] "
                            + (t.getMessage() == null ? t.toString() : t.getMessage()));
                    Log.w(TAG, "apk optimizer " + o.extId + "/" + o.name + " failed", t);
                }
            }
            if (edit.isModified()) {
                edit.writeTo(outApk);
                res.changed = true;
            }
        }
        return res;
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
        eventSubs.clear();
        apkOpts.clear();
        installed.clear();
        errors.clear();

        File[] kids = extRoot().listFiles();
        if (kids == null) return;
        Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File k : kids) {
            if (!k.isDirectory()) continue;
            try {
                ExtensionInfo info = ExtensionInfo.fromManifest(k);
                File dex = new File(k, "classes.dex");
                if (!dex.isFile() || !isDex(dex)) throw new Exception("classes.dex 缺失或格式不对");
                info.enabled = isEnabled(info.id);
                installed.add(info);
                if (!info.enabled) continue;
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
                /* 重新装同一个扩展时清掉「停用」状态，否则装上却不生效 */
                statePrefs().edit().remove("on:" + info.id).apply();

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
        statePrefs().edit().remove("on:" + id).apply();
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

    /** 已经在 UI 线程就立刻执行（保证「setEditorText 后马上 saveCurrentFile」这种顺序调用生效），否则 post */
    private void ui(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
    }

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
            ui(() -> bridge.insertText(text));
        }

        @Override
        public void registerMenuItem(String title, Runnable action) {
            if (title == null || action == null) return;
            menuItems.add(new MenuItem(title, action, info.id, info.name));
        }

        @Override
        public void log(String msg) {
            Log.d(TAG, "[" + info.id + "] " + msg);
        }

        @Override
        public void toast(String msg) {
            if (msg == null) return;
            ui(() -> {
                Activity a = activity.get();
                if (a != null) android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_SHORT).show();
                else if (bridge != null) bridge.toast(msg);
            });
        }

        @Override
        public void showMessage(String title, String message) {
            ui(() -> {
                Activity a = activity.get();
                if (a == null || a.isFinishing()) return;
                new AlertDialog.Builder(a).setTitle(title).setMessage(message)
                        .setPositiveButton("知道了", null).show();
            });
        }

        @Override
        public void showMessage(String title, String message, String[] buttons, OnPick onPick) {
            ui(() -> {
                Activity a = activity.get();
                if (a == null || a.isFinishing()) {
                    if (onPick != null) onPick.onPick(-1);
                    return;
                }
                if (buttons == null || buttons.length == 0) {
                    new AlertDialog.Builder(a).setTitle(title).setMessage(message)
                            .setPositiveButton("知道了", (d, w) -> {
                                if (onPick != null) onPick.onPick(-1);
                            }).show();
                    return;
                }
                final boolean[] done = {false};
                AlertDialog.Builder b = new AlertDialog.Builder(a)
                        .setTitle(title).setMessage(message)
                        .setItems(buttons, (d, w) -> {
                            done[0] = true;
                            if (onPick != null) onPick.onPick(w);
                        });
                b.setOnCancelListener(d -> {
                    if (!done[0] && onPick != null) onPick.onPick(-1);
                });
                b.show();
            });
        }

        @Override
        public void showInput(String title, String hint, String def, OnInput cb) {
            ui(() -> {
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

        /* -------------------- v2：编辑器 -------------------- */

        @Override
        public int[] getSelection() {
            if (bridge == null) return new int[]{-1, -1};
            int[] s = bridge.selection();
            return s == null ? new int[]{-1, -1} : s;
        }

        @Override
        public void replaceSelection(String text) {
            if (bridge == null || text == null) return;
            ui(() -> {
                int[] s = bridge.selection();
                if (s == null || s[0] < 0) return;
                bridge.replaceRange(s[0], s[1], text);
            });
        }

        @Override
        public void replaceRange(int start, int end, String text) {
            if (bridge == null) return;
            final String t = text == null ? "" : text;
            ui(() -> bridge.replaceRange(start, end, t));
        }

        @Override
        public void setEditorText(String text) {
            if (bridge == null) return;
            final String t = text == null ? "" : text;
            ui(() -> bridge.setEditorText(t));
        }

        @Override
        public boolean saveCurrentFile() {
            if (bridge == null) return false;
            if (Looper.myLooper() == Looper.getMainLooper()) return bridge.saveCurrentFile();
            final boolean[] ok = {false};
            final CountDownLatch latch = new CountDownLatch(1);
            main.post(() -> {
                try {
                    ok[0] = bridge.saveCurrentFile();
                } catch (Throwable t) {
                    Log.w(TAG, "saveCurrentFile failed", t);
                } finally {
                    latch.countDown();
                }
            });
            try {
                latch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return ok[0];
        }

        /* -------------------- v2：工程内文件 -------------------- */

        @Override
        public File resolve(String relativePath) {
            File root = getProjectRoot();
            if (root == null || relativePath == null) return null;
            try {
                return inside(root.getCanonicalFile(), relativePath);
            } catch (IOException e) {
                return null;
            }
        }

        @Override
        public String[] listFiles(String relativeDir) {
            File root = getProjectRoot();
            if (root == null) return new String[0];
            try {
                File base = root.getCanonicalFile();
                File dir = (relativeDir == null || relativeDir.isEmpty())
                        ? base : inside(base, relativeDir);
                if (dir == null || !dir.isDirectory()) return new String[0];
                File[] kids = dir.listFiles();
                if (kids == null) return new String[0];
                String[] names = new String[kids.length];
                for (int i = 0; i < kids.length; i++) {
                    names[i] = kids[i].getName() + (kids[i].isDirectory() ? "/" : "");
                }
                Arrays.sort(names);
                return names;
            } catch (IOException e) {
                return new String[0];
            }
        }

        @Override
        public String readFile(String relativePath) {
            File f = resolve(relativePath);
            if (f == null || !f.isFile()) return null;
            if (f.length() > MAX_READ) return null;
            try {
                return readUtf8(f);
            } catch (IOException e) {
                return null;
            }
        }

        @Override
        public boolean writeFile(String relativePath, String content) {
            File f = resolve(relativePath);
            if (f == null) return false;
            try {
                File p = f.getParentFile();
                if (p != null && !p.isDirectory() && !p.mkdirs() && !p.isDirectory()) return false;
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
                }
                return true;
            } catch (IOException e) {
                Log.w(TAG, "writeFile failed: " + relativePath, e);
                return false;
            }
        }

        @Override
        public boolean openFile(String path) {
            if (path == null || path.isEmpty()) return false;
            File f = resolve(path);
            if (f == null) {
                File raw = new File(path);
                if (raw.isAbsolute() && raw.isFile()) f = raw;
            }
            if (f == null || !f.isFile()) return false;
            final File target = f;
            ui(() -> {
                if (bridge != null) bridge.openFile(target);
            });
            return true;
        }

        /* -------------------- v2：终端 / 交互 -------------------- */

        @Override
        public void runInTerminal(String command) {
            if (command == null || command.trim().isEmpty()) return;
            final String cmd = command.replace("\r", "").replace("\n", " ");
            ui(() -> {
                if (bridge != null) bridge.runInTerminal(cmd);
            });
        }

        @Override
        public void showQuickPick(String title, String[] items, OnPick onPick) {
            ui(() -> {
                Activity a = activity.get();
                if (a == null || a.isFinishing()) {
                    if (onPick != null) onPick.onPick(-1);
                    return;
                }
                if (items == null || items.length == 0) {
                    if (onPick != null) onPick.onPick(-1);
                    return;
                }
                final boolean[] done = {false};
                AlertDialog.Builder b = new AlertDialog.Builder(a)
                        .setTitle(title)
                        .setItems(items, (d, w) -> {
                            done[0] = true;
                            if (onPick != null) onPick.onPick(w);
                        });
                b.setOnCancelListener(d -> {
                    if (!done[0] && onPick != null) onPick.onPick(-1);
                });
                b.show();
            });
        }

        /* -------------------- v2：配置 / 事件 -------------------- */

        @Override
        public String getConfig(String key, String def) {
            if (key == null) return def;
            return ctx.getSharedPreferences(CFG_PREFIX + info.id, Context.MODE_PRIVATE)
                    .getString(key, def);
        }

        @Override
        public void setConfig(String key, String value) {
            if (key == null) return;
            ctx.getSharedPreferences(CFG_PREFIX + info.id, Context.MODE_PRIVATE)
                    .edit().putString(key, value).apply();
        }

        @Override
        public void onEvent(String event, EventListener listener) {
            if (event == null || listener == null) return;
            eventSubs.add(new EventSub(info.id, event, listener));
        }

        @Override
        public void registerApkOptimizer(String name, ApkOptimizer optimizer) {
            if (optimizer == null) return;
            String n = (name == null || name.trim().isEmpty()) ? "未命名优化器" : name.trim();
            apkOpts.add(new ApkOptEntry(info.id, info.name, n, optimizer));
        }
    }

    /** 相对路径解析到 base 之内；越界（../、绝对路径、软链跳出去）返回 null */
    private static File inside(File baseCanon, String rel) {
        try {
            String b = baseCanon.getPath();
            String c = new File(baseCanon, rel).getCanonicalPath();
            if (c.equals(b) || c.startsWith(b + File.separator)) return new File(c);
        } catch (IOException ignored) {
        }
        return null;
    }

    private static String readUtf8(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(1024, (int) f.length()));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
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
