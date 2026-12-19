package com.example.assist;

import com.apkbuilder.studio.ext.ExtensionHost;
import com.apkbuilder.studio.ext.IExtension;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 辅助工具包（Assist Kit）：演示 v2 宿主 API 的一批 VS Code 风格辅助命令。
 *
 *   - 格式化 JSON（当前文件）：setEditorText + saveCurrentFile
 *   - 切换行注释（选中行或当前行）：getSelection + replaceRange
 *   - 选区转大写 / 转小写：getSelection + replaceRange
 *   - 快速打开工程文件…：listFiles 递归 + showQuickPick + openFile
 *   - 新建 README.md（工程根）：resolve + writeFile + openFile
 *   - 配置：README 简介：showInput + setConfig
 *   - 插入当前时间：insertText
 *   - 在终端运行 gradle clean：runInTerminal
 *   - 统计工程源码（app/src/main）：listFiles + readFile
 *   - 事件监听：file.open / file.save / build.start（只写 log，不打扰用户）
 *
 * 编译打包：bash tools/sample-ext/build.sh assist
 */
public final class AssistExtension implements IExtension {

    private ExtensionHost host;

    @Override
    public String getId() {
        return "assist";
    }

    @Override
    public String getName() {
        return "Assist Kit";
    }

    @Override
    public String getVersion() {
        return "1.0";
    }

    @Override
    public void onLoad(final ExtensionHost h) {
        this.host = h;

        h.registerMenuItem("格式化 JSON（当前文件）", () -> formatJson(h));
        h.registerMenuItem("切换行注释（选中行或当前行）", () -> toggleLineComment(h));
        h.registerMenuItem("选区转大写", () -> transformSelection(h, true));
        h.registerMenuItem("选区转小写", () -> transformSelection(h, false));
        h.registerMenuItem("快速打开工程文件…", () -> quickOpen(h));
        h.registerMenuItem("新建 README.md（工程根）", () -> writeReadme(h));
        h.registerMenuItem("配置：README 简介", () -> configureReadme(h));
        h.registerMenuItem("插入当前时间", () -> {
            String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            h.insertText(now);
        });
        h.registerMenuItem("在终端运行 gradle clean", () -> h.runInTerminal("gradle clean"));
        h.registerMenuItem("统计工程源码（app/src/main）", () -> countSource(h));

        h.onEvent("file.open", (event, data) -> h.log("open " + data));
        h.onEvent("file.save", (event, data) -> h.log("save " + data));
        h.onEvent("project.open", (event, data) -> h.log("project " + data));
        h.onEvent("build.start", (event, data) -> h.log("build " + data));
        h.log("loaded");
    }

    @Override
    public void onUnload() {
        if (host != null) host.log("unloaded");
    }

    /* ============================ 文本处理 ============================ */

    private static void formatJson(ExtensionHost h) {
        String text = h.getEditorText();
        if (text == null || text.trim().isEmpty()) {
            h.showMessage("格式化 JSON", "当前没有打开的文件，或者文件是空的。");
            return;
        }
        try {
            String t = text.trim();
            String out;
            if (t.startsWith("[")) out = new JSONArray(t).toString(2);
            else out = new JSONObject(t).toString(2);
            h.setEditorText(out + "\n");
            boolean saved = h.saveCurrentFile();
            h.toast(saved ? "JSON 已格式化并保存" : "JSON 已格式化（保存失败，请手动保存）");
        } catch (Exception e) {
            h.showMessage("格式化 JSON 失败", String.valueOf(e.getMessage()));
        }
    }

    private static void toggleLineComment(ExtensionHost h) {
        String text = h.getEditorText();
        if (text == null || text.isEmpty()) {
            h.toast("先打开一个文件");
            return;
        }
        int[] sel = h.getSelection();
        if (sel == null || sel[0] < 0) {
            h.toast("先打开一个文件");
            return;
        }
        int s = sel[0], e = sel[1];
        int ls = text.lastIndexOf('\n', s - 1) + 1;
        int le = text.indexOf('\n', e);
        if (le < 0) le = text.length();
        /* 选区正好停在一行开头的换行后 / 行尾换行前：别把相邻那一行捎带进来 */
        if (e > s && e > 0 && text.charAt(e - 1) == '\n') le = e - 1;
        if (le < ls) le = ls;

        String block = text.substring(ls, le);
        String[] lines = block.split("\n", -1);
        boolean any = false, allCommented = true;
        for (String ln : lines) {
            String t = ln.trim();
            if (t.isEmpty()) continue;
            any = true;
            if (!t.startsWith("//")) {
                allCommented = false;
                break;
            }
        }
        if (!any) {
            h.toast("没有可注释的行");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            String t = ln.trim();
            if (t.isEmpty()) {
                sb.append(ln);
            } else if (allCommented) {
                int idx = ln.indexOf("//");
                String after = ln.substring(idx + 2);
                if (after.startsWith(" ")) after = after.substring(1);
                sb.append(ln, 0, idx).append(after);
            } else {
                int ind = 0;
                while (ind < ln.length() && (ln.charAt(ind) == ' ' || ln.charAt(ind) == '\t')) ind++;
                sb.append(ln, 0, ind).append("// ").append(ln.substring(ind));
            }
            if (i < lines.length - 1) sb.append('\n');
        }
        h.replaceRange(ls, le, sb.toString());
        h.saveCurrentFile();
        h.toast(allCommented ? "已取消注释" : "已添加注释");
    }

    private static void transformSelection(ExtensionHost h, boolean upper) {
        String text = h.getEditorText();
        int[] sel = h.getSelection();
        if (sel == null || sel[0] < 0) {
            h.toast("先打开一个文件");
            return;
        }
        if (sel[0] == sel[1]) {
            h.toast("先在编辑器里选中一段文本");
            return;
        }
        String part = text.substring(sel[0], sel[1]);
        h.replaceRange(sel[0], sel[1], upper ? part.toUpperCase(Locale.ROOT) : part.toLowerCase(Locale.ROOT));
    }

    /* ============================ 文件 / 工程 ============================ */

    private static void quickOpen(ExtensionHost h) {
        if (h.getProjectRoot() == null) {
            h.toast("没打开工程");
            return;
        }
        List<String> files = new ArrayList<>();
        collectFiles(h, "", files, 0);
        if (files.isEmpty()) {
            h.toast("工程里没有可打开的文件");
            return;
        }
        final int total = files.size();
        final String[] items = files.subList(0, Math.min(total, 200)).toArray(new String[0]);
        h.showQuickPick("快速打开（" + total + " 个文件）", items, index -> {
            if (index >= 0 && index < items.length) h.openFile(items[index]);
        });
    }

    private static void collectFiles(ExtensionHost h, String dir, List<String> out, int depth) {
        if (depth > 6 || out.size() >= 400) return;
        String[] entries = h.listFiles(dir);
        if (entries == null) return;
        for (String e : entries) {
            if (e == null || e.isEmpty()) continue;
            if (e.endsWith("/")) {
                String name = e.substring(0, e.length() - 1);
                if (name.startsWith(".") || name.equals("build") || name.equals("node_modules")) continue;
                collectFiles(h, dir + e, out, depth + 1);
            } else {
                out.add(dir + e);
            }
            if (out.size() >= 400) return;
        }
    }

    private static void configureReadme(ExtensionHost h) {
        h.showInput("README 简介", "写一句话，生成 README.md 时用", h.getConfig("readmeDesc", ""), text -> {
            h.setConfig("readmeDesc", text == null ? "" : text.trim());
            h.toast("已保存 README 简介");
        });
    }

    private static void writeReadme(ExtensionHost h) {
        File root = h.getProjectRoot();
        if (root == null) {
            h.toast("没打开工程");
            return;
        }
        File readme = h.resolve("README.md");
        if (readme == null) {
            h.toast("读取工程目录失败");
            return;
        }
        if (readme.isFile()) {
            h.toast("README.md 已存在，直接打开");
            h.openFile("README.md");
            return;
        }
        String desc = h.getConfig("readmeDesc", "由 APK Builder Studio 的 Assist Kit 辅助生成。");
        if (desc == null || desc.trim().isEmpty()) desc = "由 APK Builder Studio 的 Assist Kit 辅助生成。";
        String content = "# " + root.getName() + "\n\n" + desc + "\n";
        if (h.writeFile("README.md", content)) {
            h.toast("已写入 README.md");
            h.openFile("README.md");
        } else {
            h.toast("写入 README.md 失败");
        }
    }

    private static void countSource(ExtensionHost h) {
        if (h.getProjectRoot() == null) {
            h.toast("没打开工程");
            return;
        }
        int[] files = {0}, lines = {0};
        long[] chars = {0};
        countSourceDir(h, "app/src/main/", files, lines, chars, 0);
        h.showMessage("源码统计（app/src/main）",
                "文件  " + files[0] + " 个\n代码行  " + lines[0] + " 行\n字符  " + chars[0]);
    }

    private static void countSourceDir(ExtensionHost h, String dir,
                                       int[] files, int[] lines, long[] chars, int depth) {
        if (depth > 8) return;
        String[] entries = h.listFiles(dir);
        if (entries == null) return;
        for (String e : entries) {
            if (e == null || e.isEmpty()) continue;
            if (e.endsWith("/")) {
                countSourceDir(h, dir + e, files, lines, chars, depth + 1);
                continue;
            }
            String low = e.toLowerCase(Locale.ROOT);
            if (!(low.endsWith(".java") || low.endsWith(".kt")
                    || low.endsWith(".xml") || low.endsWith(".gradle"))) {
                continue;
            }
            String text = h.readFile(dir + e);
            if (text == null) continue;
            files[0]++;
            chars[0] += text.length();
            if (!text.isEmpty()) {
                int ln = text.split("\n", -1).length;
                if (text.endsWith("\n")) ln--;   // 文件末尾的换行不算新的一行
                lines[0] += ln;
            }
        }
    }
}
