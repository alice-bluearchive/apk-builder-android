package com.apkbuilder.studio.ext;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * 扩展包里 manifest.json 的内容：
 *
 * <pre>
 * {
 *   "id": "hello",
 *   "name": "Hello Extension",
 *   "version": "1.0",
 *   "author": "someone",
 *   "description": "…",
 *   "entryClass": "com.example.hello.HelloExtension"
 * }
 * </pre>
 *
 * 目录里必须有 classes.dex，由 d8 从扩展的 jar 转出来。
 */
public final class ExtensionInfo {

    public String id = "";
    public String name = "";
    public String version = "0";
    public String author = "";
    public String description = "";
    public String entryClass = "";
    public File dir;
    /** 运行状态：由 ExtensionManager 根据「扩展管理页的启用开关」填，不来自 manifest */
    public boolean enabled = true;

    public static ExtensionInfo fromManifest(File extDir) throws Exception {
        File mf = new File(extDir, "manifest.json");
        if (!mf.isFile()) throw new Exception("缺少 manifest.json");

        String text;
        try (InputStream in = new FileInputStream(mf)) {
            byte[] buf = new byte[(int) mf.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            text = new String(buf, 0, off, "UTF-8");
        }

        JSONObject o = new JSONObject(text);
        ExtensionInfo e = new ExtensionInfo();
        e.id = o.optString("id", "").trim();
        e.name = o.optString("name", e.id);
        e.version = o.optString("version", "0");
        e.author = o.optString("author", "");
        e.description = o.optString("description", "");
        e.entryClass = o.optString("entryClass", "").trim();
        e.dir = extDir;

        if (e.id.isEmpty()) throw new Exception("manifest 里没有 id");
        if (!e.id.matches("[A-Za-z0-9_.-]+")) throw new Exception("id 只能包含字母数字和 _.-");
        if (e.entryClass.isEmpty()) throw new Exception("manifest 里没有 entryClass");
        return e;
    }
}
