package com.apkbuilder.studio.project;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import com.apkbuilder.studio.Storage;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 项目的发现、创建与「最近打开」记录。
 *
 * 扫描三处：/sdcard/TermIDE（设备存储工作区）、应用私有 projects/（未授权存储时的落点）、
 * 以及 files/home（内置示例 hello 在这里；有存储权限时它只是指向 /sdcard/TermIDE/hello 的软链）。
 * 同一个目录（规范化路径）只出现一次。授权存储后私有 projects/ 里的工程会被搬进工作区。
 */
public final class ProjectStore {

    private static final String PREFS = "termide_projects";
    private static final String KEY_OPENED = "opened:";
    private static final String META_DIR = ".termide";
    private static final String META_FILE = "project.json";

    private ProjectStore() {
    }

    /** 新建项目默认放哪：有存储权限放 /sdcard/TermIDE，否则退到私有目录 */
    public static File defaultBase(Context c) {
        if (Storage.hasAccess(c)) return Storage.workspace();
        return new File(c.getFilesDir(), "projects");
    }

    public static boolean isProject(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        if (new File(dir, "settings.gradle").isFile()) return true;
        if (new File(dir, "settings.gradle.kts").isFile()) return true;
        return false;
    }

    /** 扫描并排序（最近打开在前；没打开过的按修改时间倒序） */
    public static List<ProjectInfo> list(Context c) {
        Map<String, ProjectInfo> found = new LinkedHashMap<>();
        /* 工作区优先：~/hello 与 /sdcard/TermIDE/hello 都有时只显示工作区那份 */
        scan(c, Storage.workspace(), found);
        scan(c, new File(c.getFilesDir(), "projects"), found);
        scan(c, new File(c.getFilesDir(), "home"), found);

        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<ProjectInfo> out = new ArrayList<>(found.values());
        for (ProjectInfo p : out) {
            p.lastOpened = sp.getLong(KEY_OPENED + key(p.dir), 0L);
        }
        Collections.sort(out, (a, b) -> {
            if (a.lastOpened != b.lastOpened) return Long.compare(b.lastOpened, a.lastOpened);
            return Long.compare(b.dir.lastModified(), a.dir.lastModified());
        });
        return out;
    }

    private static void scan(Context c, File base, Map<String, ProjectInfo> out) {
        if (base == null) return;
        File[] kids;
        try {
            kids = base.listFiles();
        } catch (Exception e) {
            return;
        }
        if (kids == null) return;
        for (File k : kids) {
            if (k.getName().startsWith(".")) continue;
            if (!isProject(k)) continue;
            String k2 = canonical(k);
            if (out.containsKey(k2)) continue;
            ProjectInfo p = read(c, k);
            boolean sameName = false;
            for (ProjectInfo old : out.values()) {
                if (old.name.equalsIgnoreCase(p.name)) {
                    sameName = true;
                    break;
                }
            }
            if (sameName) continue;
            out.put(k2, p);
        }
    }

    public static ProjectInfo read(Context c, File dir) {
        ProjectInfo p = new ProjectInfo();
        p.dir = dir;
        p.name = dir.getName();

        String metaType = null;
        File meta = new File(dir, META_DIR + "/" + META_FILE);
        if (meta.isFile()) {
            try {
                JSONObject o = new JSONObject(readText(meta));
                if (o.has("name")) p.name = o.optString("name", p.name);
                if (o.has("package")) p.pkg = o.optString("package", "");
                metaType = o.optString("template", null);
                if ("kotlin".equalsIgnoreCase(o.optString("language", ""))) p.lang = "kotlin";
                String hex = o.optString("color", null);
                if (hex != null) {
                    try {
                        p.color = Color.parseColor(hex);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }

        if (p.pkg == null || p.pkg.isEmpty()) p.pkg = findPackage(dir);
        if (metaType != null) {
            p.typeId = metaType;
            p.typeName = Templates.get(metaType).title + ("kotlin".equals(p.lang) ? " · Kotlin" : "");
            p.color = p.color | 0xFF000000;
        } else {
            /* 老工程 / 手工建的工程：按文件猜类型，没有元数据就显示「已有工程」 */
            p.typeId = guessType(dir);
            if (hasKotlinSource(dir)) p.lang = "kotlin";
            p.typeName = "已有工程" + ("kotlin".equals(p.lang) ? " · Kotlin" : "");
            p.color = findPrimaryColor(dir, p.color);
        }
        return p;
    }

    private static boolean hasKotlinSource(File dir) {
        File java = new File(dir, "app/src/main/java");
        return findKt(java, 0);
    }

    private static boolean findKt(File dir, int depth) {
        if (dir == null || depth > 10) return false;
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            if (k.isDirectory()) {
                if (findKt(k, depth + 1)) return true;
            } else if (k.getName().endsWith(".kt")) {
                return true;
            }
        }
        return false;
    }

    public static ProjectInfo create(Context c, File base, ProjectGenerator.Spec spec) throws IOException {
        File dir = new File(base, spec.name.trim());
        if (dir.exists()) {
            String[] kids = dir.list();
            if (kids != null && kids.length > 0) {
                throw new IOException("同名目录已存在：" + dir.getAbsolutePath());
            }
        }
        ProjectGenerator.generate(dir, spec);
        markOpened(c, dir);
        return read(c, dir);
    }

    public static void markOpened(Context c, File dir) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_OPENED + key(dir), System.currentTimeMillis()).apply();
    }

    private static String key(File dir) {
        return canonical(dir);
    }

    private static String canonical(File f) {
        try {
            return f.getCanonicalPath();
        } catch (IOException e) {
            return f.getAbsolutePath();
        }
    }

    // ------------------------------------------------------------ 从文件里读信息

    private static String findPackage(File dir) {
        File g = new File(dir, "app/build.gradle");
        if (!g.isFile()) g = new File(dir, "app/build.gradle.kts");
        if (!g.isFile()) return "";
        String s = readText(g);
        Matcher m = Pattern.compile("applicationId\\s*=?\\s*['\"]([^'\"]+)['\"]").matcher(s);
        if (m.find()) return m.group(1);
        return "";
    }

    private static int findPrimaryColor(File dir, int fallback) {
        File f = new File(dir, "app/src/main/res/values/colors.xml");
        if (!f.isFile()) return fallback;
        Matcher m = Pattern.compile("<color\\s+name=\"colorPrimary\"\\s*>([^<]+)</color>")
                .matcher(readText(f));
        if (m.find()) {
            try {
                return Color.parseColor(m.group(1).trim()) | 0xFF000000;
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }

    private static String guessType(File dir) {
        File manifest = new File(dir, "app/src/main/AndroidManifest.xml");
        if (!manifest.isFile()) return "blank";
        String m = readText(manifest);
        if (!m.contains("<activity")) return "blank";
        return "empty";
    }

    private static String readText(File f) {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
