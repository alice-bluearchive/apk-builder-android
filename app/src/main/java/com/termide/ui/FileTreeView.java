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
import android.widget.FrameLayout;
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
 * Project 面板（左侧抽屉里的文件树），照 Android Studio 的样式：
 *
 * - 顶部是「Project + 路径 + 刷新/新建/更多」的面板标题栏；
 * - 每行「展开箭头 + 文件类型图标 + 文件名」，目录用线框文件夹图标；
 * - 文件名统一浅色（AS 里靠图标区分类型，不给文件名上色）；
 * - 选中的行铺一层深蓝底（#2E436E）。
 *
 * 树本身是「拍平」成带 depth 的 List 交给 ListView 的，展开/收起只重算列表。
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
    private String selectedPath;
    private boolean showHidden;
    private Listener listener;

    public FileTreeView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Theme.SURFACE);

        /* ---- 面板标题栏 ---- */
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Theme.dp(c, 12), 0, Theme.dp(c, 4), 0);
        head.setBackgroundColor(Theme.SURFACE);

        TextView title = new TextView(c);
        title.setText("Project");
        title.setTextSize(11f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.TEXT);
        head.addView(title);

        pathView = new TextView(c);
        pathView.setTextSize(9.5f);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setTextColor(Theme.TEXT_FAINT);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathView.setPadding(Theme.dp(c, 7), 0, 0, 0);
        head.addView(pathView, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        head.addView(iconBtn(ToolIcon.MORE, "更多", v -> showMore()));
        head.addView(iconBtn(ToolIcon.FOLDER, "新建", v -> {
            if (listener != null) listener.onRequestNew(lastDir != null ? lastDir : root);
        }));
        head.addView(iconBtn(ToolIcon.EXPAND, "刷新", v -> refresh()));

        addView(head, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 36)));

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
        list.setBackgroundColor(Theme.SURFACE);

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
                selectedPath = n.file.getAbsolutePath();
                adapter.notifyDataSetChanged();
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
        this.selectedPath = null;
        expanded.clear();
        /* 内置示例工程默认展开，省得第一次进来面对一个折叠的目录 */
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
        selectedPath = f.getAbsolutePath();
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

    private View iconBtn(int iconType, String desc, View.OnClickListener l) {
        FrameLayout box = new FrameLayout(getContext());
        box.setContentDescription(desc);
        ToolIcon ic = new ToolIcon(getContext(), iconType, 13);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                Theme.dp(getContext(), 13), Theme.dp(getContext(), 13), Gravity.CENTER);
        box.addView(ic, ilp);
        box.setOnClickListener(l);
        box.setLayoutParams(new LayoutParams(Theme.dp(getContext(), 30),
                Theme.dp(getContext(), 30)));
        return box;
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
        private final FrameLayout iconSlot;
        private final ToolIcon folderIcon;
        private final FileTypeBadge badge;
        private final TextView name;

        Row(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, Theme.ROW_H)));

            arrow = new TextView(c);
            arrow.setTypeface(Typeface.MONOSPACE);
            arrow.setTextSize(9f);
            arrow.setGravity(Gravity.CENTER);
            arrow.setTextColor(Theme.TEXT_DIM);
            addView(arrow, new LayoutParams(Theme.dp(c, 14),
                    ViewGroup.LayoutParams.MATCH_PARENT));

            iconSlot = new FrameLayout(c);
            addView(iconSlot, new LayoutParams(Theme.dp(c, 18),
                    ViewGroup.LayoutParams.MATCH_PARENT));

            folderIcon = new ToolIcon(c, ToolIcon.FOLDER, 13);
            folderIcon.setColor(0xFFB8A44A);
            iconSlot.addView(folderIcon, new FrameLayout.LayoutParams(
                    Theme.dp(c, 13), Theme.dp(c, 13), Gravity.CENTER));

            badge = new FileTypeBadge(c, 13);
            iconSlot.addView(badge, new FrameLayout.LayoutParams(
                    Theme.dp(c, 13), Theme.dp(c, 13), Gravity.CENTER));

            name = new TextView(c);
            name.setTextSize(13f);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setPadding(Theme.dp(c, 6), 0, Theme.dp(c, 8), 0);
            addView(name, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        void bind(Node n) {
            boolean dir = n.file.isDirectory();
            boolean open = dir && expanded.contains(n.file.getAbsolutePath());

            arrow.setText(dir ? (open ? "\u25BE" : "\u25B8") : "");

            folderIcon.setVisibility(dir ? View.VISIBLE : View.GONE);
            badge.setVisibility(dir ? View.GONE : View.VISIBLE);
            if (!dir) badge.bind(n.file.getName());

            name.setText(n.file.getName());
            name.setTextColor(dir ? Theme.TEXT : 0xFFC9CCD3);
            name.setTypeface(dir ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);

            boolean selected = !dir && selectedPath != null
                    && selectedPath.equals(n.file.getAbsolutePath());
            setBackgroundColor(selected ? Theme.ACCENT_SOFT : 0x00000000);

            setPadding(Theme.dp(getContext(), 4) + n.depth * Theme.dp(getContext(), 12),
                    0, 0, 0);
        }
    }
}
