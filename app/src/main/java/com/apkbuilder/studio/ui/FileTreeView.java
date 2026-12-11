package com.apkbuilder.studio.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.apkbuilder.studio.Fs;
import com.apkbuilder.studio.Storage;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Project 面板（左侧抽屉里的文件树），照 Android Studio 的样式。
 *
 * 行的画法：**整行是一个 View，箭头 / 图标 / 文件名画在同一块画布上**。
 * 之前是 LinearLayout 套 TextView + 两个自定义 View，各自有自己的
 * padding、字体度量、居中规则，结果就是图标和文字不在一条基线上 ——
 * 尤其是 13dp 的方块和 13sp 的汉字混排时，差 1~2dp 非常明显。
 * 现在所有 y 都由同一个 cy 推出来，基线用 FontMetrics 精确算：
 *
 *   baseline = cy - (ascent + descent) / 2
 *
 * 这样无论字号、字体、行高怎么变，图标中心和文字视觉中心永远对齐。
 *
 * 树本身拍平成带 depth 的 List 交给 ListView，展开/收起只重算列表；
 * 刷新时用「第一个可见节点」当锚点恢复滚动位置，不会跳回顶部。
 */
public final class FileTreeView extends LinearLayout {

    public interface Listener {
        /** 点到了文件 */
        void onOpenFile(File f);

        /** 需要弹「新建」对话框时调用，dir 是目标目录 */
        void onRequestNew(File dir);

        /** 在终端里 cd 到某个目录 */
        void onOpenInTerminal(File dir);

        /** 想访问 /sdcard 但还没有权限 */
        void onRequestStorage();
    }

    private static final int MAX_CHILDREN = 400;
    private static final String PREF = "termide";
    private static final String KEY_ROOT = "tree_root";

    private final ListView list;
    private final TextView pathView;
    private final android.content.SharedPreferences prefs;
    private final Adapter adapter = new Adapter();
    private final List<Node> nodes = new ArrayList<>();
    private final Set<String> expanded = new HashSet<>();

    /** 三个可以一键切换的根：私有 HOME、设备存储、工作区 */
    private File home;
    private File external;
    private File workspace;

    private File root;
    private String rootLabel = "";
    private File lastDir;
    private String selectedPath;
    private boolean showHidden;
    private Listener listener;

    public FileTreeView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Theme.SURFACE);
        prefs = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);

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
        /* 关掉字体上下留白，否则 36dp 的标题栏里文字会整体偏下 2~3dp */
        title.setIncludeFontPadding(false);
        title.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(title);

        /*
         * 路径标签以前是 MATCH_PARENT 高 + 默认 gravity(TOP)，于是 "~ ▾" 贴着
         * 标题栏上边缘，被裁掉半个字 —— 截图里那个残字就是它。TextView 的
         * gravity 默认是 TOP，给满高就必须自己居中。
         */
        pathView = new TextView(c);
        pathView.setTextSize(10f);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setTextColor(Theme.TEXT_DIM);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathView.setIncludeFontPadding(false);
        pathView.setGravity(Gravity.CENTER_VERTICAL);
        pathView.setPadding(Theme.dp(c, 7), 0, 0, 0);
        pathView.setOnClickListener(v -> showRootMenu());
        head.addView(pathView, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        head.addView(iconBtn(ToolIcon.MORE, "更多", v -> showMore()));
        head.addView(iconBtn(ToolIcon.PLUS, "新建", v -> {
            if (listener != null) listener.onRequestNew(lastDir != null ? lastDir : root);
        }));
        /* 以前这里用的是 ⛶（四角展开），和工具窗口的「最大化」撞脸，换成环形箭头 */
        head.addView(iconBtn(ToolIcon.REFRESH, "刷新", v -> refresh()));

        /* 和主工具栏同高（40dp）：抽屉打开时两边的标题栏能连成一条线 */
        addView(head, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Theme.dp(c, Theme.TOOLBAR_H)));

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
            if (pos < 0 || pos >= nodes.size()) return;
            Node n = nodes.get(pos);
            if (n.file == null) return;
            if (n.file.isDirectory()) {
                String key = path(n.file);
                if (!expanded.remove(key)) expanded.add(key);
                lastDir = n.file;
                rebuild(true);
            } else {
                selectedPath = path(n.file);
                adapter.notifyDataSetChanged();
                if (listener != null) listener.onOpenFile(n.file);
            }
        });

        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos < 0 || pos >= nodes.size()) return true;
            Node n = nodes.get(pos);
            if (n.file == null) return true;
            if (n.file.isDirectory()) lastDir = n.file;
            showItemMenu(n.file);
            return true;
        });

        addView(list, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** 每次打开抽屉时刷新三个根（Bootstrap 可能在布局之后才就绪） */
    public void setRoots(File home, File external, File workspace) {
        this.home = home;
        this.external = external;
        this.workspace = workspace;
        if (root == null) {
            /* 上次用的根目录优先；它可能已经被删了，那就退回 ~ */
            String saved = prefs.getString(KEY_ROOT, null);
            File f = saved == null ? null : new File(saved);
            setRoot(f != null && f.isDirectory() ? f : home);
        } else {
            rootLabel = labelFor(root);
            pathView.setText(rootLabel + "  \u25BE");
        }
    }

    public void setRoot(File dir) {
        setRoot(dir, labelFor(dir));
    }

    public void setRoot(File dir, String label) {
        this.root = dir;
        this.rootLabel = label == null ? labelFor(dir) : label;
        this.lastDir = dir;
        this.selectedPath = null;
        expanded.clear();
        if (dir != null) prefs.edit().putString(KEY_ROOT, dir.getAbsolutePath()).apply();
        /* 示例工程默认展开，省得第一次进来面对一个折叠的目录 */
        if (dir != null) {
            File hello = new File(dir, "hello");
            if (hello.isDirectory()) expanded.add(path(hello));
        }
        rebuild(false);
    }

    public File getRoot() {
        return root;
    }

    public void refresh() {
        rebuild(true);
    }

    /** 打开某个文件时，把它所在的目录链一路展开并滚到可见 */
    public void reveal(File f) {
        if (root == null || f == null) return;
        if (!same(f, root) && !isUnder(f, root)) return;

        File p = f.getParentFile();
        while (p != null && (same(p, root) || isUnder(p, root))) {
            expanded.add(path(p));
            if (same(p, root)) break;
            p = p.getParentFile();
        }
        selectedPath = path(f);
        rebuild(true);
        for (int i = 0; i < nodes.size(); i++) {
            if (f.equals(nodes.get(i).file)) {
                final int idx = i;
                list.post(() -> list.setSelection(idx));
                break;
            }
        }
    }

    /* ============================ 树拍平 ============================ */

    private void rebuild(boolean keepScroll) {
        /* 刷新前记下第一个可见节点，重建后按它恢复滚动位置 */
        String anchor = null;
        int anchorTop = 0;
        if (keepScroll) {
            int first = list.getFirstVisiblePosition();
            View v = list.getChildAt(0);
            if (v != null) anchorTop = v.getTop();
            if (first >= 0 && first < nodes.size()) anchor = nodes.get(first).key();
        }

        nodes.clear();
        if (root == null) {
            nodes.add(Node.note(0, "没有打开目录"));
        } else if (!root.isDirectory()) {
            nodes.add(Node.note(0, "目录不存在：" + root.getAbsolutePath()));
        } else {
            File[] fs = root.listFiles();
            if (fs == null) {
                nodes.add(Node.note(0, Storage.hasAccess(getContext())
                        ? "无法读取这个目录（系统限制）"
                        : "没有存储权限，点标题栏切换或授权"));
            } else {
                addChildren(root, 0);
                if (nodes.isEmpty()) nodes.add(Node.note(0, "（空目录）"));
            }
        }

        adapter.notifyDataSetChanged();
        pathView.setText(rootLabel + "  \u25BE");

        if (anchor != null) {
            for (int i = 0; i < nodes.size(); i++) {
                if (anchor.equals(nodes.get(i).key())) {
                    list.setSelectionFromTop(i, anchorTop);
                    return;
                }
            }
        } else if (!keepScroll) {
            list.setSelection(0);
        }
    }

    private void addChildren(File dir, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null) {
            nodes.add(Node.note(depth, "无法读取"));
            return;
        }
        Arrays.sort(fs, ORDER);
        int shown = 0;
        for (File f : fs) {
            if (shown >= MAX_CHILDREN) {
                nodes.add(Node.note(depth, "（条目过多，已截断）"));
                break;
            }
            if (!showHidden && isHidden(f)) continue;
            nodes.add(new Node(f, depth, null));
            shown++;
            if (f.isDirectory() && expanded.contains(path(f))) {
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

    /* ============================ 路径与根 ============================ */

    private static String path(File f) {
        return f.getAbsolutePath();
    }

    private static boolean same(File a, File b) {
        return a != null && b != null && a.getAbsolutePath().equals(b.getAbsolutePath());
    }

    private static boolean isUnder(File f, File base) {
        return f != null && base != null
                && f.getAbsolutePath().startsWith(base.getAbsolutePath() + "/");
    }

    private String labelFor(File dir) {
        if (dir == null) return "";
        if (same(dir, home)) return "~";
        if (same(dir, external)) return "/sdcard";
        if (same(dir, workspace)) return "/sdcard/TermIDE";
        if (isUnder(dir, home)) return "~" + dir.getAbsolutePath().substring(home.getAbsolutePath().length());
        if (isUnder(dir, external)) {
            return "/sdcard" + dir.getAbsolutePath().substring(external.getAbsolutePath().length());
        }
        return dir.getAbsolutePath();
    }

    private void showRootMenu() {
        final List<File> targets = new ArrayList<>();
        final List<String> labels = new ArrayList<>();

        addRoot(targets, labels, home, "主目录   ~");
        addRoot(targets, labels, external, "设备存储   /sdcard");
        addRoot(targets, labels, workspace, "工作区   /sdcard/TermIDE");
        labels.add("输入路径…");
        final int inputIndex = labels.size() - 1;

        new android.app.AlertDialog.Builder(getContext())
                .setTitle("Project 根目录")
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    if (w == inputIndex) {
                        inputPath();
                        return;
                    }
                    File target = targets.get(w);
                    boolean needsStorage = same(target, external) || same(target, workspace);
                    if (needsStorage && !Storage.hasAccess(getContext())) {
                        if (listener != null) listener.onRequestStorage();
                        return;
                    }
                    setRoot(target);
                })
                .show();
    }

    private void addRoot(List<File> targets, List<String> labels, File dir, String label) {
        if (dir == null) return;
        targets.add(dir);
        labels.add(label);
    }

    private void inputPath() {
        EditText et = new EditText(getContext());
        et.setText(root == null ? "" : root.getAbsolutePath());
        et.setSelection(et.getText().length());
        et.setTextColor(Theme.TEXT);
        et.setPadding(Theme.dp(getContext(), 20), Theme.dp(getContext(), 8),
                Theme.dp(getContext(), 20), Theme.dp(getContext(), 8));

        new android.app.AlertDialog.Builder(getContext())
                .setTitle("输入目录路径")
                .setView(et)
                .setPositiveButton("打开", (d, w) -> {
                    File f = new File(et.getText().toString().trim());
                    if (f.isDirectory()) setRoot(f);
                    else toast("目录不存在");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ============================ 菜单 ============================ */

    private void showMore() {
        String[] items = {
                showHidden ? "隐藏 .git / build 等目录" : "显示隐藏目录",
                "全部折叠",
                "切换根目录",
                "刷新"
        };
        new android.app.AlertDialog.Builder(getContext())
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        showHidden = !showHidden;
                        rebuild(true);
                    } else if (w == 1) {
                        expanded.clear();
                        rebuild(true);
                    } else if (w == 2) {
                        showRootMenu();
                    } else {
                        refresh();
                    }
                })
                .show();
    }

    private void showItemMenu(File f) {
        String[] items = f.isDirectory()
                ? new String[]{"在终端中打开", "重命名", "删除", "复制路径"}
                : new String[]{"在终端中打开所在目录", "重命名", "删除", "复制路径"};

        new android.app.AlertDialog.Builder(getContext())
                .setTitle(f.getName())
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        File dir = f.isDirectory() ? f : f.getParentFile();
                        if (dir != null && listener != null) listener.onOpenInTerminal(dir);
                    } else if (w == 1) {
                        rename(f);
                    } else if (w == 2) {
                        delete(f);
                    } else {
                        copyPath(f);
                    }
                })
                .show();
    }

    private void rename(File f) {
        EditText et = new EditText(getContext());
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
                    String oldPath = path(f);
                    if (!f.renameTo(to)) {
                        toast("重命名失败");
                        return;
                    }
                    /* 展开状态和选中项跟着搬家，否则重命名后目录会莫名折叠 */
                    String newPath = path(to);
                    if (expanded.remove(oldPath)) expanded.add(newPath);
                    if (oldPath.equals(selectedPath)) selectedPath = newPath;
                    if (same(f, lastDir)) lastDir = to;
                    rebuild(true);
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
                        Fs.deleteTree(f);
                        String p = path(f);
                        expanded.removeIf(s -> s.equals(p) || s.startsWith(p + "/"));
                        if (selectedPath != null && selectedPath.startsWith(p)) selectedPath = null;
                        rebuild(true);
                    } catch (Exception e) {
                        toast("删除失败：" + e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void copyPath(File f) {
        ClipboardManager cm = (ClipboardManager)
                getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("path", f.getAbsolutePath()));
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
        /** 非 null 表示这是占位行（空目录 / 无权限 / 截断提示） */
        final String note;

        Node(File f, int d, String note) {
            this.file = f;
            this.depth = d;
            this.note = note;
        }

        static Node note(int depth, String text) {
            return new Node(null, depth, text);
        }

        String key() {
            return file != null ? file.getAbsolutePath() : "note:" + depth + ":" + note;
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
        public boolean isEnabled(int position) {
            return position >= 0 && position < nodes.size() && nodes.get(position).file != null;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Row r = convert instanceof Row ? (Row) convert : new Row(getContext());
            r.bind(nodes.get(pos));
            return r;
        }
    }

    /**
     * 一行 = 一块画布。
     *
     * 布局（全部相对行高中心 cy，单位 dp）：
     *   indent = 6 + depth*12
     *   [indent]  箭头 12 宽（只在目录上画）
     *   [indent+11, +14]  图标方块 14×14，垂直中心 = cy
     *   [indent+32, ...]  文件名，基线 = cy - (ascent+descent)/2
     */
    private final class Row extends View {

        private final float d;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint letter = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        private Node node;

        Row(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, Theme.ROW_H)));

            text.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f,
                    c.getResources().getDisplayMetrics()));
            text.setTypeface(Typeface.DEFAULT);

            letter.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 8.5f,
                    c.getResources().getDisplayMetrics()));
            letter.setTypeface(Typeface.DEFAULT_BOLD);
            letter.setTextAlign(Paint.Align.CENTER);

            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
        }

        void bind(Node n) {
            node = n;
            boolean selected = n.file != null && !n.file.isDirectory()
                    && selectedPath != null && selectedPath.equals(path(n.file));
            setBackgroundColor(selected ? Theme.ACCENT_SOFT : 0x00000000);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Node n = node;
            if (n == null) return;

            float w = getWidth();
            float cy = getHeight() / 2f;
            float indent = dpf(6) + n.depth * dpf(12);

            /* 占位行：只有一句灰字 */
            if (n.file == null) {
                text.setColor(Theme.TEXT_FAINT);
                text.setTypeface(Typeface.DEFAULT);
                float x = indent + dpf(12);
                CharSequence s = TextUtils.ellipsize(n.note, text,
                        Math.max(0, w - x - dpf(10)), TextUtils.TruncateAt.END);
                canvas.drawText(s, 0, s.length(), x, baseline(text, cy), text);
                return;
            }

            boolean dir = n.file.isDirectory();
            boolean open = dir && expanded.contains(path(n.file));

            if (dir) drawArrow(canvas, indent + dpf(6), cy, open);

            float iconX = indent + dpf(11);
            float iconY = cy - dpf(7);
            if (dir) {
                drawFolder(canvas, iconX, iconY);
            } else {
                drawBadge(canvas, iconX, iconY, n.file.getName());
            }

            float tx = iconX + dpf(14) + dpf(7);
            float avail = w - tx - dpf(8);
            if (avail <= dpf(8)) return;

            text.setColor(dir ? Theme.TEXT : 0xFFC9CCD3);
            text.setTypeface(dir ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            CharSequence name = TextUtils.ellipsize(n.file.getName(), text,
                    avail, TextUtils.TruncateAt.MIDDLE);
            canvas.drawText(name, 0, name.length(), tx, baseline(text, cy), text);
        }

        private float baseline(Paint p, float cy) {
            Paint.FontMetrics fm = p.getFontMetrics();
            return cy - (fm.ascent + fm.descent) / 2f;
        }

        private void drawArrow(Canvas canvas, float cx, float cy, boolean open) {
            float a = dpf(3.2f);
            float b = dpf(4.4f);
            path.reset();
            if (open) {
                path.moveTo(cx - b, cy - a);
                path.lineTo(cx + b, cy - a);
                path.lineTo(cx, cy + a);
            } else {
                path.moveTo(cx - a, cy - b);
                path.lineTo(cx + a, cy);
                path.lineTo(cx - a, cy + b);
            }
            path.close();
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(Theme.TEXT_DIM);
            canvas.drawPath(path, fill);
        }

        private void drawFolder(Canvas canvas, float x, float y) {
            float size = dpf(14);
            canvas.save();
            canvas.translate(x, y);
            canvas.scale(size / 24f, size / 24f);
            line.setStrokeWidth(1.7f);
            line.setColor(0xFFB8A44A);
            path.reset();
            path.moveTo(3.2f, 19.6f);
            path.lineTo(3.2f, 6.4f);
            path.lineTo(9.4f, 6.4f);
            path.lineTo(11.6f, 9.2f);
            path.lineTo(20.8f, 9.2f);
            path.lineTo(20.8f, 19.6f);
            path.close();
            canvas.drawPath(path, line);
            canvas.restore();
        }

        private void drawBadge(Canvas canvas, float x, float y, String name) {
            float size = dpf(14);
            rect.set(x, y, x + size, y + size);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(FileTypeBadge.colorOf(name));
            canvas.drawRoundRect(rect, dpf(2.5f), dpf(2.5f), fill);

            letter.setColor(0xFFF0F2F5);
            canvas.drawText(FileTypeBadge.letterOf(name),
                    x + size / 2f, baseline(letter, y + size / 2f), letter);
        }

        private float dpf(float v) {
            return v * d;
        }
    }
}
