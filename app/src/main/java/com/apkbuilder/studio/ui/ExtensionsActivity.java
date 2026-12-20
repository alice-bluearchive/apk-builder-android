package com.apkbuilder.studio.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.apkbuilder.studio.ext.ExtensionInfo;
import com.apkbuilder.studio.ext.ExtensionManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 扩展管理页，照 Android Studio 的 Plugins 页面做：
 *
 * - 顶栏：返回 + 标题 + 「安装」；
 * - 列表：名字、版本、作者、说明；
 * - 点进去能卸载；
 * - 空态里直接把扩展包的结构写清楚（manifest.json + classes.dex），
 *   省得用户装了个 zip 进来发现「什么都没发生」。
 */
public final class ExtensionsActivity extends Activity {

    private static final int REQ_PICK = 0x6A01;

    private final List<ExtensionInfo> items = new ArrayList<>();
    private ExtensionManager ext;
    private Adapter adapter;
    private TextView empty;
    private ListView list;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ext = ExtensionManager.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);

        root.addView(buildBar(), lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(Theme.TOOLBAR_H)));

        View line = new View(this);
        line.setBackgroundColor(Theme.LINE);
        root.addView(line, lp(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        FrameLayout body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setCacheColorHint(0);
        list.setBackgroundColor(Theme.BG);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> showDetail(items.get(pos)));
        body.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setTextSize(11.5f);
        empty.setTextColor(Theme.TEXT_FAINT);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(dp(3), 1f);
        empty.setPadding(dp(28), 0, dp(28), 0);
        empty.setText("还没有安装扩展\n\n"
                + "扩展包是一个 zip：\n"
                + "  manifest.json   —— id / name / version / entryClass\n"
                + "  classes.dex     —— 用 d8 从 jar 转出来\n\n"
                + "装好后命令会出现在 ⋯ 菜单和左侧「>_」命令面板里。\n"
                + "点右上角「安装」选一个 zip 就能装上。");

        LinearLayout emptyBox = new LinearLayout(this);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.addView(empty, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sample = new TextView(this);
        sample.setText("安装示例扩展（Hello Snippet）");
        sample.setTextSize(11.5f);
        sample.setTextColor(Theme.ACCENT);
        sample.setGravity(Gravity.CENTER);
        sample.setPadding(dp(16), dp(12), dp(16), dp(12));
        sample.setOnClickListener(v -> installBundled("extensions/hello.zip", "Hello Snippet"));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(14);
        emptyBox.addView(sample, slp);

        TextView assist = new TextView(this);
        assist.setText("安装辅助工具包（Assist Kit）");
        assist.setTextSize(11.5f);
        assist.setTextColor(Theme.ACCENT);
        assist.setGravity(Gravity.CENTER);
        assist.setPadding(dp(16), dp(6), dp(16), dp(12));
        assist.setOnClickListener(v -> installBundled("extensions/assist.zip", "Assist Kit"));
        emptyBox.addView(assist);

        TextView slim = new TextView(this);
        slim.setText("安装 APK 优化扩展（APK Slim）");
        slim.setTextSize(11.5f);
        slim.setTextColor(Theme.ACCENT);
        slim.setGravity(Gravity.CENTER);
        slim.setPadding(dp(16), dp(0), dp(16), dp(12));
        slim.setOnClickListener(v -> installBundled("extensions/apkslim.zip", "APK Slim"));
        emptyBox.addView(slim);

        TextView note = new TextView(this);
        note.setText("Assist Kit：格式化 JSON / 切换行注释 / 选区大小写 / 快速打开文件 /\n"
                + "生成 README / 源码统计 / 在终端跑 gradle clean\n"
                + "APK Slim：每次 ▶ 构建后自动清掉 APK 里的冗余条目与本机用不到的 ABI，\n"
                + "宿主重新对齐 + 签名并弹出优化报告");
        note.setTextSize(10f);
        note.setTextColor(Theme.TEXT_FAINT);
        note.setGravity(Gravity.CENTER);
        note.setLineSpacing(dp(2), 1f);
        emptyBox.addView(note, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        body.addView(emptyBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyBoxRef = emptyBox;

        setContentView(root);
        reload();
    }

    private View emptyBoxRef;

    /** 内置的示例扩展：assets/extensions/*.zip，装完就在 ⋯ 菜单 / 命令面板里出现对应命令 */
    private void installBundled(String asset, String label) {
        File tmp = new File(getCacheDir(), "bundled_ext.zip");
        try (InputStream in = getAssets().open(asset);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            toast("读取 " + label + " 失败：" + e.getMessage());
            return;
        }
        toast("正在安装 " + label + "…");
        ext.importZip(tmp, new ExtensionManager.ImportCallback() {
            @Override
            public void onSuccess(ExtensionInfo info) {
                toast("已安装 " + info.name + "（" + info.version + "）");
                reload();
            }

            @Override
            public void onError(String msg) {
                toast("安装失败：" + msg);
            }
        });
    }

    private View buildBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(2), 0, dp(6), 0);

        FrameLayout back = new FrameLayout(this);
        ToolIcon bi = new ToolIcon(this, ToolIcon.BACK, 15);
        back.addView(bi, new FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER));
        back.setOnClickListener(v -> finish());
        bar.addView(back, lp(dp(36), dp(36)));

        TextView title = new TextView(this);
        title.setText("Extensions");
        title.setTextSize(13f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.TEXT);
        title.setIncludeFontPadding(false);
        title.setPadding(dp(6), 0, 0, 0);
        bar.addView(title);

        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout install = new LinearLayout(this);
        install.setOrientation(LinearLayout.HORIZONTAL);
        install.setGravity(Gravity.CENTER_VERTICAL);
        install.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.SURFACE_2);
        bg.setCornerRadius(Theme.dpf(this, 6));
        install.setBackground(bg);
        ToolIcon plus = new ToolIcon(this, ToolIcon.PLUS, 11);
        plus.setColor(Theme.TEXT);
        install.addView(plus, lp(dp(11), dp(11)));
        TextView it = new TextView(this);
        it.setText("安装");
        it.setTextSize(11.5f);
        it.setTextColor(Theme.TEXT);
        it.setPadding(dp(5), 0, 0, 0);
        install.addView(it);
        install.setOnClickListener(v -> pickZip());
        bar.addView(install);

        FrameLayout more = new FrameLayout(this);
        ToolIcon mi = new ToolIcon(this, ToolIcon.MORE, 14);
        mi.setColor(Theme.TEXT_DIM);
        more.addView(mi, new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        more.setOnClickListener(v -> showMore());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(30), dp(30));
        mlp.leftMargin = dp(4);
        bar.addView(more, mlp);
        return bar;
    }

    private void showMore() {
        final List<String> items = new ArrayList<>();
        items.add("从 store 目录批量安装");
        items.add("重新加载扩展");
        items.add("扩展安装位置");
        items.add("扩展开发说明");
        final List<String> errs = ext.errors();
        if (!errs.isEmpty()) items.add("加载错误（" + errs.size() + "）");
        new AlertDialog.Builder(this)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String picked = items.get(w);
                    if ("从 store 目录批量安装".equals(picked)) installFromStore();
                    else if ("重新加载扩展".equals(picked)) {
                        ext.reload();
                        reload();
                        toast("已重新加载");
                    } else if ("扩展安装位置".equals(picked)) {
                        new AlertDialog.Builder(this)
                                .setTitle("扩展目录")
                                .setMessage(ext.extRoot().getAbsolutePath()
                                        + "\n\n扩展是普通的目录，直接删掉也能卸载。")
                                .setPositiveButton("知道了", null)
                                .show();
                    } else if ("扩展开发说明".equals(picked)) {
                        showDevNotes();
                    } else {
                        StringBuilder sb = new StringBuilder();
                        for (String e : ext.errors()) sb.append("· ").append(e).append('\n');
                        new AlertDialog.Builder(this)
                                .setTitle("加载错误")
                                .setMessage(sb.toString().trim())
                                .setPositiveButton("知道了", null)
                                .show();
                    }
                })
                .show();
    }

    private void showDevNotes() {
        String msg = "扩展包 = zip：\n"
                + "  manifest.json  {id,name,version,author,description,entryClass}\n"
                + "  classes.dex    用 d8 从 class 转出来（--min-api 24）\n\n"
                + "入口类实现 com.apkbuilder.studio.ext.IExtension：\n"
                + "  onLoad(ExtensionHost host) 里用 host 注册命令 / 监听事件\n"
                + "  host.registerMenuItem(title, runnable)\n\n"
                + "宿主 API 覆盖：编辑器选区与替换、工程内文件读写、\n"
                + "终端命令、Quick Pick / 输入框 / 带按钮消息、扩展配置、\n"
                + "事件（file.open / file.save / project.open / build.start / build.finish）。\n\n"
                + "APK 优化器：host.registerApkOptimizer(name, ctx -> …) 注册后，\n"
                + "每次 ▶ 构建成功都会用 ctx 删 / 改 / 加 APK 里的条目，\n"
                + "宿主统一 zipalign + 重新签名（debug key），并弹出优化报告。\n\n"
                + "示例源码与打包脚本：仓库 tools/sample-ext/{src,build.sh}\n"
                + "（hello = 入门，assist = 格式化 JSON / 注释 / 快速打开，\n"
                + "  apkslim = 构建后 APK 瘦身）";
        new AlertDialog.Builder(this)
                .setTitle("扩展开发说明")
                .setMessage(msg)
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 老的扩展商店就是「往一个目录里丢 zip」，这里保留同样的用法 */
    private void installFromStore() {
        File dir = new File(com.apkbuilder.studio.Storage.workspace(), "store");
        File[] zips = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".zip"));
        if (zips == null || zips.length == 0) {
            toast("没有找到 " + dir.getAbsolutePath() + "/*.zip");
            return;
        }
        installQueue(java.util.Arrays.asList(zips), 0, 0);
    }

    private void installQueue(final java.util.List<File> zips, final int index, final int done) {
        if (index >= zips.size()) {
            toast("安装完成，共 " + done + " 个");
            reload();
            return;
        }
        ext.importZip(zips.get(index), new ExtensionManager.ImportCallback() {
            @Override
            public void onSuccess(ExtensionInfo info) {
                installQueue(zips, index + 1, done + 1);
            }

            @Override
            public void onError(String msg) {
                toast(zips.get(index).getName() + " 失败：" + msg);
                installQueue(zips, index + 1, done);
            }
        });
    }

    private void reload() {
        items.clear();
        items.addAll(ext.installed());
        adapter.notifyDataSetChanged();
        if (emptyBoxRef != null) {
            emptyBoxRef.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    /* ---------------- 安装 ---------------- */

    private void pickZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("没有文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        File tmp = new File(getCacheDir(), "ext_pick.zip");
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new Exception("读不到这个文件");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            toast("读取失败：" + e.getMessage());
            return;
        }

        toast("正在安装…");
        ext.importZip(tmp, new ExtensionManager.ImportCallback() {
            @Override
            public void onSuccess(ExtensionInfo info) {
                toast("已安装 " + info.name + " v" + info.version);
                reload();
            }

            @Override
            public void onError(String msg) {
                toast("安装失败：" + msg);
            }
        });
    }

    /* ---------------- 详情 ---------------- */

    private void showDetail(final ExtensionInfo info) {
        StringBuilder cmds = new StringBuilder();
        int n = 0;
        if (info.enabled) {
            for (ExtensionManager.MenuItem m : ext.menuItems()) {
                if (info.id.equals(m.extId)) {
                    cmds.append("\n  · ").append(m.title);
                    n++;
                }
            }
        }
        StringBuilder optNames = new StringBuilder();
        int optN = 0;
        if (info.enabled) {
            for (ExtensionManager.ApkOptEntry o : ext.apkOptimizers()) {
                if (info.id.equals(o.extId)) {
                    optNames.append(optNames.length() == 0 ? "" : "、").append(o.name);
                    optN++;
                }
            }
        }
        String msg = "id: " + info.id
                + "\n版本: " + info.version
                + (info.author.isEmpty() ? "" : "\n作者: " + info.author)
                + "\n状态: " + (info.enabled
                        ? "已启用 · " + n + " 个命令" + (optN > 0 ? " · " + optN + " 个 APK 优化器" : "")
                        : "已停用")
                + "\n入口: " + info.entryClass
                + (cmds.length() > 0 ? "\n命令:" + cmds : "")
                + (optN > 0 ? "\nAPK 优化器（构建后自动执行）: " + optNames : "")
                + (info.description.isEmpty() ? "" : "\n\n" + info.description);

        new AlertDialog.Builder(this)
                .setTitle(info.name)
                .setMessage(msg)
                .setPositiveButton("卸载", (d, w) -> new AlertDialog.Builder(this)
                        .setTitle("卸载 " + info.name + "？")
                        .setMessage("扩展目录会被删除，命令菜单里的入口也会一起消失。")
                        .setPositiveButton("卸载", (d2, w2) -> {
                            ext.uninstall(info.id);
                            reload();
                            toast("已卸载");
                        })
                        .setNegativeButton("取消", null)
                        .show())
                .setNeutralButton(info.enabled ? "停用" : "启用", (d, w) -> {
                    ext.setEnabled(info.id, !info.enabled);
                    reload();
                    toast(info.enabled ? "已停用 " + info.name : "已启用 " + info.name);
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /* ---------------- 列表 ---------------- */

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Row row = convert instanceof Row ? (Row) convert : new Row();
            row.bind(items.get(pos));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        private final TextView badge;
        private final TextView name;
        private final TextView meta;
        private final TextView desc;

        Row() {
            super(ExtensionsActivity.this);
            setOrientation(HORIZONTAL);
            setPadding(dp(14), dp(11), dp(14), dp(11));
            setBackgroundColor(Theme.BG);

            badge = new TextView(ExtensionsActivity.this);
            badge.setTextSize(13f);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setTextColor(0xFFF0F2F5);
            badge.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF6E56A8);
            bg.setCornerRadius(Theme.dpf(ExtensionsActivity.this, 7));
            badge.setBackground(bg);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(34), dp(34));
            blp.rightMargin = dp(12);
            addView(badge, blp);

            LinearLayout col = new LinearLayout(ExtensionsActivity.this);
            col.setOrientation(VERTICAL);
            addView(col, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            name = new TextView(ExtensionsActivity.this);
            name.setTextSize(12.5f);
            name.setTextColor(Theme.TEXT);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(name);

            meta = new TextView(ExtensionsActivity.this);
            meta.setTextSize(10f);
            meta.setTextColor(Theme.TEXT_FAINT);
            meta.setSingleLine(true);
            meta.setPadding(0, dp(2), 0, 0);
            col.addView(meta);

            desc = new TextView(ExtensionsActivity.this);
            desc.setTextSize(10.5f);
            desc.setTextColor(Theme.TEXT_DIM);
            desc.setMaxLines(2);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            desc.setPadding(0, dp(4), 0, 0);
            col.addView(desc);
        }

        void bind(ExtensionInfo i) {
            badge.setText(i.name.isEmpty() ? "E" : i.name.substring(0, 1).toUpperCase());
            name.setText(i.name);
            String m = "v" + i.version;
            if (!i.author.isEmpty()) m += "  ·  " + i.author;
            m += "  ·  " + i.id;
            if (!i.enabled) m += "  ·  已停用";
            meta.setText(m);
            desc.setText(i.description);
            desc.setVisibility(i.description.isEmpty() ? GONE : VISIBLE);
            setAlpha(i.enabled ? 1f : 0.5f);
        }
    }

    /* ---------------- 杂项 ---------------- */

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return Theme.dp(this, v);
    }

    private static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }
}
