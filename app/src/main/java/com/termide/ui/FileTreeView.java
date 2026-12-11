package com.termide.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 抽屉里的文件树。
 *
 * 没有做真正的树控件，而是把树「拍平」成一个 List（每个节点带 depth），
 * 交给 ListView 渲染 —— 展开/收起只是重算这个 List，缩进用 padding 表示。
 * 这样不用处理 View 的复用和递归层级，几千个文件也不卡。
 */
public final class FileTreeView extends LinearLayout {

    public interface Listener {
        /** 点到了文件 */
        void onOpenFile(File f);

        /** 需要弹「新建」对话框时调用，dir 是目标目录 */
        void onRequestNew(File dir);
    }

    private static final int MAX_CHILDREN = 400;

    private final ListView list;
    private final TextView pathView;
    private final Adapter adapter = new Adapter();
    private final List<Node> nodes = new ArrayList<>();
    private final Set<String> expanded = new HashSet<>();

    private File root;
    private File lastDir;
    private boolean showHidden;
    private Listener listener;

    public FileTreeView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Theme.SURFACE);

        /* ---- 顶部路径栏 ---- */
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Theme.dp(c, 6), 0, Theme.dp(c, 4), 0);
        head.setBackgroundColor(Theme.SURFACE);

        pathView = new TextView(c);
        pathView.setTextSize(12.5f);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setTextColor(Theme.TEXT_DIM);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathView.setPadding(Theme.dp(c, 6), 0, 0, 0);
        head.addView(pathView, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        head.addView(iconBtn("⟳", "刷新", v -> refresh()));
        head.addView(iconBtn("＋", "新建", v -> {
            if (listener != null) listener.onRequestNew(lastDir != null ? lastDir : root);
        }));
        head.addView(iconBtn("⋯", "更多", v -> showMore()));

        addView(head, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 42)));

        View divider = new View(c);
        divider.setBackgroundColor(Theme.LINE);
        addView(divider, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        /* ---- 列表 ---- */
        list = new ListView(c);
        list.setAdapter(adapter);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setVerticalScrollBarEnabled(false);
        list.setCacheColorHint(0);

        StateListDrawable sel = new StateListDrawable();
        sel.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(Theme.SURFACE_2));
        sel.addState(new int[]{}, new ColorDrawable(0));
        list.setSelector(sel);

        list.setOnItemClickListener((p, v, pos, id) -> {
            Node n = nodes.get(pos);
            if (n.file.isDirectory()) {
                String key = n.file.getAbsolutePath();
                if (!expanded.remove(key)) expanded.add(key);
                lastDir = n.file;
                rebuild();
            } else {
                if (listener != null) listener.onOpenFile(n.file);
            }
        });

        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Node n = nodes.get(pos);
            if (n.file.isDirectory()) lastDir = n.file;
            showItemMenu(n.file);
            return true;
        });

        addView(list, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setRoot(File dir) {
        this.root = dir;
        this.lastDir = dir;
        expanded.clear();
        /* 内置示例工程默认展开，省得用户第一次进来面对一个折叠的目录发呆 */
        if (dir != null) {
            File hello = new File(dir, "hello");
            if (hello.isDirectory()) expanded.add(hello.getAbsolutePath());
        }
        rebuild();
    }

    public File getRoot() {
        return root;
    }

    public void refresh() {
        rebuild();
    }

    /** 打开某个文件时，把它所在的目录链一路展开并滚到可见 */
    public void reveal(File f) {
        if (root == null || f == null) return;
        File p = f.getParentFile();
        while (p != null && p.getAbsolutePath().startsWith(root.getAbsolutePath())) {
            expanded.add(p.getAbsolutePath());
            p = p.getParentFile();
        }
        rebuild();
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i).file.equals(f)) {
                final int idx = i;
                list.post(() -> list.setSelection(idx));
                break;
            }
        }
    }

    /* ============================ 树拍平 ============================ */

    private void rebuild() {
        nodes.clear();
        if (root != null) addChildren(root, 0);
        adapter.notifyDataSetChanged();
        pathView.setText(root == null ? "" : pretty(root));
    }

    private void addChildren(File dir, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs, ORDER);
        int shown = 0;
        for (File f : fs) {
            if (shown >= MAX_CHILDREN) break;
            if (!showHidden && isHidden(f)) continue;
            nodes.add(new Node(f, depth));
            shown++;
            if (f.isDirectory() && expanded.contains(f.getAbsolutePath())) {
                addChildren(f, depth + 1);
            }
        }
    }

    private static final Comparator<File> ORDER = (a, b) -> {
        boolean da = a.isDirectory();
        boolean db = b.isDirectory();
        if (da != db) return da ? -1 : 1;
        return a.getName().compareToIgnoreCase(b.getName());
    };

    private static boolean isHidden(File f) {
        String n = f.getName();
        if (n.startsWith(".")) return true;
        return n.equals("build") || n.equals("node_modules") || n.equals("__pycache__");
    }

    private String pretty(File f) {
        if (root == null) return f.getAbsolutePath();
        String rp = root.getAbsolutePath();
        String ap = f.getAbsolutePath();
        if (ap.equals(rp)) return "~";
        if (ap.startsWith(rp)) return "~/" + root.getName() + ap.substring(rp.length());
        return ap;
    }

    /* ============================ 菜单 ============================ */

    private void showMore() {
        String[] items = {
                showHidden ? "隐藏 .git / build 等目录" : "显示隐藏目录",
                "全部折叠",
                "回到主目录"
        };
        new android.app.AlertDialog.Builder(getContext())
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        showHidden = !showHidden;
                        rebuild();
                    } else if (w == 1) {
                        expanded.clear();
                        rebuild();
                    } else {
                        setRoot(root);
                    }
                })
                .show();
    }

    private void showItemMenu(File f) {
        String[] items = {"重命名", "删除", "复制路径"};
        new android.app.AlertDialog.Builder(getContext())
                .setTitle(f.getName())
                .setItems(items, (d, w) -> {
                    if (w == 0) rename(f);
                    else if (w == 1) delete(f);
                    else copyPath(f);
                })
                .show();
    }

    private void rename(File f) {
        android.widget.EditText et = new android.widget.EditText(getContext());
        et.setText(f.getName());
        et.setSelection(f.getName().length());
        et.setTextColor(Theme.TEXT);
        et.setPadding(Theme.dp(getContext(), 20), Theme.dp(getContext(), 8),
                Theme.dp(getContext(), 20), Theme.dp(getContext(), 8));

        new android.app.AlertDialog.Builder(getContext())
                .setTitle("重命名")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/")) return;
                    File to = new File(f.getParentFile(), name);
                    if (f.renameTo(to)) rebuild();
                    else toast("重命名失败");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void delete(File f) {
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("删除？")
                .setMessage(f.getAbsolutePath())
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        com.termide.Fs.deleteTree(f);
                        rebuild();
                    } catch (Exception e) {
                        toast("删除失败：" + e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void copyPath(File f) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("path", f.getAbsolutePath()));
            toast("路径已复制");
        }
    }

    private void toast(String s) {
        android.widget.Toast.makeText(getContext(), s, android.widget.Toast.LENGTH_SHORT).show();
    }

    private TextView iconBtn(String label, String desc, View.OnClickListener l) {
        TextView t = new TextView(getContext());
        t.setText(label);
        t.setTextSize(15f);
        t.setTextColor(Theme.TEXT_DIM);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(desc);
        t.setLayoutParams(new LayoutParams(Theme.dp(getContext(), 38), Theme.dp(getContext(), 38)));
        t.setOnClickListener(l);
        return t;
    }

    /* ============================ 数据 ============================ */

    private static final class Node {
        final File file;
        final int depth;

        Node(File f, int d) {
            file = f;
            depth = d;
        }
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return nodes.size();
        }

        @Override
        public Object getItem(int i) {
            return nodes.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Row r = convert instanceof Row ? (Row) convert : new Row(getContext());
            r.bind(nodes.get(pos));
            return r;
        }
    }

    private final class Row extends LinearLayout {

        private final TextView arrow;
        private final TextView name;

        Row(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 42)));

            arrow = new TextView(c);
            arrow.setTypeface(Typeface.MONOSPACE);
            arrow.setTextSize(10f);
            arrow.setGravity(Gravity.CENTER);
            addView(arrow, new LayoutParams(Theme.dp(c, 18),
                    ViewGroup.LayoutParams.MATCH_PARENT));

            name = new TextView(c);
            name.setTextSize(13.5f);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setPadding(Theme.dp(c, 4), 0, 0, 0);
            addView(name, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        void bind(Node n) {
            boolean dir = n.file.isDirectory();
            boolean open = dir && expanded.contains(n.file.getAbsolutePath());

            arrow.setText(dir ? (open ? "▾" : "▸") : "");
            arrow.setTextColor(Theme.ACCENT);
            name.setText(n.file.getName());
            name.setTextColor(dir ? Theme.TEXT : fileColor(n.file.getName()));

            setPadding(Theme.dp(getContext(), 8) + n.depth * Theme.dp(getContext(), 13),
                    0, Theme.dp(getContext(), 10), 0);
        }
    }

    private static int fileColor(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".java") || n.endsWith(".kt")) return 0xFFD9C08A;
        if (n.endsWith(".xml")) return 0xFFCF8A92;
        if (n.endsWith(".gradle") || n.endsWith(".kts") || n.endsWith(".properties")) return 0xFFC79BD8;
        if (n.endsWith(".md")) return 0xFF8AB4E0;
        if (n.endsWith(".apk") || n.endsWith(".zip") || n.endsWith(".jar")) return 0xFF7FBFA0;
        return 0xFFC3CAD6;
    }
}
