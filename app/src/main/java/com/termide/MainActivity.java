package com.termide;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termide.terminal.KeyMapper;
import com.termide.terminal.TerminalEmulator;
import com.termide.terminal.TerminalInput;
import com.termide.terminal.TerminalSession;
import com.termide.terminal.TerminalView;
import com.termide.ui.CodeEditor;
import com.termide.ui.FileTreeView;
import com.termide.ui.SyntaxHighlighter;
import com.termide.ui.TabBar;
import com.termide.ui.Theme;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * IDE 外壳：工具栏 + 标签栏 + 内容区 + 底部功能键。
 *
 * 竖屏一次只显示一个标签（终端或某个文件），文件树从左边缘滑出。
 * 所有控件都是代码搭的，没有 XML 布局 —— 这个界面几乎全是动态内容，
 * 写在代码里比写在 XML 里更容易对齐状态。
 */
public final class MainActivity extends Activity {

    /* ---------------- 终端 ---------------- */
    private TerminalEmulator emu;
    private TerminalView term;
    private TerminalInput input;
    private TerminalSession session;
    private Bootstrap bootstrap;

    /* ---------------- 外壳 ---------------- */
    private LinearLayout root;
    private TabBar tabBar;
    private FrameLayout content;
    private LinearLayout keyRow;
    private LinearLayout statusBar;
    private TextView titleView;
    private TextView subView;
    private TextView statusText;

    private FrameLayout shell;
    private View scrim;
    private View drawer;
    private FileTreeView tree;
    private int drawerW;

    /* ---------------- 标签 ---------------- */
    private static final int T_TERM = 0;
    private static final int T_FILE = 1;

    private static final class Tab {
        int type;
        String title;
        File file;
        View view;
        CodeEditor editor;
    }

    private final List<Tab> tabs = new ArrayList<>();
    private int current = -1;

    /* ---------------- 状态 ---------------- */
    private float textSp = 14f;
    private float editorSp = 13f;
    private boolean pendingCtrl;
    private boolean pendingAlt;
    private Button ctrlBtn;
    private Button altBtn;
    private long lastBack;
    private boolean drawerOpen;
    private boolean selecting;

    private final TabBar.Listener tabListener = new TabBar.Listener() {
        @Override
        public void onSelect(int index) {
            if (selecting) return;
            if (index == current) return;
            selectTab(index);
        }

        @Override
        public void onClose(int index) {
            closeTab(index);
        }
    };

    private final CodeEditor.Listener editorListener = new CodeEditor.Listener() {
        @Override
        public void onDirtyChanged(CodeEditor e, boolean dirty) {
            int i = indexOf(e);
            if (i >= 0) tabBar.setTitle(i, tabs.get(i).title, dirty);
        }

        @Override
        public void onCursorMoved(CodeEditor e, int line, int col) {
            if (indexOf(e) != current) return;
            Tab t = tabs.get(current);
            statusText.setText("行 " + line + "，列 " + col
                    + "    " + langName(SyntaxHighlighter.detect(t.file.getName()))
                    + "    UTF-8");
        }
    };

    // ============================================================ 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        emu = new TerminalEmulator(24, 80);
        term = new TerminalView(this);
        term.setEmulator(emu);
        term.setTextSizeSp(textSp);
        term.setBackgroundColor(0xFF101216);

        input = new TerminalInput(this);
        input.setSink(this::sendInput);

        buildShell();
        addTerminalTab();

        term.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                term.removeOnLayoutChangeListener(this);
                term.fitColumns(64, 8f);
                textSp = term.getTextSizeSp();
                term.post(MainActivity.this::startBootstrap);
            }
        });

        term.setCallbacks(new TerminalView.Callbacks() {
            @Override
            public void onResize(int rows, int cols) {
                if (session != null) session.resize(rows, cols);
            }

            @Override
            public void onTap() {
                showIme();
            }
        });

        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            String s = KeyMapper.map(event);
            if (s == null) return false;
            sendInput(s);
            return true;
        });

        input.requestFocus();
        goImmersive();
    }

    // ============================================================ 界面搭建

    private void buildShell() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);

        root.addView(buildToolbar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, Theme.TOOLBAR_H)));

        tabBar = new TabBar(this);
        tabBar.setListener(tabListener);
        root.addView(tabBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, Theme.TABBAR_H)));

        View hair = new View(this);
        hair.setBackgroundColor(Theme.LINE);
        root.addView(hair, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        content = new FrameLayout(this);
        content.setBackgroundColor(Theme.BG);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        keyRow = buildKeyRow();
        root.addView(keyRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, Theme.KEYROW_H)));

        statusBar = buildStatusBar();
        statusBar.setVisibility(View.GONE);
        root.addView(statusBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 28)));

        /* ---- 抽屉 ---- */
        drawerW = Math.min(Theme.dp(this, Theme.DRAWER_W),
                Math.round(getResources().getDisplayMetrics().widthPixels * 0.84f));

        tree = new FileTreeView(this);
        tree.setListener(new FileTreeView.Listener() {
            @Override
            public void onOpenFile(File f) {
                openFile(f);
            }

            @Override
            public void onRequestNew(File dir) {
                showNewDialog(dir);
            }
        });

        drawer = tree;
        drawer.setVisibility(View.GONE);

        scrim = new View(this);
        scrim.setBackgroundColor(0x99000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(v -> closeDrawer());

        shell = new FrameLayout(this);
        shell.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(drawer, new FrameLayout.LayoutParams(
                drawerW, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
        /* 1×1 的透明输入框：软键盘的字符都从这里出去，终端本身不接输入法 */
        shell.addView(input, new FrameLayout.LayoutParams(1, 1));

        setContentView(shell);

        shell.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int cut = 0;
            WindowInsets ins = v.getRootWindowInsets();
            if (ins != null && Build.VERSION.SDK_INT >= 28 && ins.getDisplayCutout() != null) {
                cut = ins.getDisplayCutout().getSafeInsetTop();
            }
            if (cut > 0 && root.getPaddingTop() != cut) {
                root.setPadding(0, cut, 0, 0);
                drawer.setPadding(0, cut, 0, 0);
            }
        });
    }

    private View buildToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(Theme.dp(this, 4), 0, Theme.dp(this, 4), 0);

        bar.addView(iconBtn("☰", "文件", v -> openDrawer()));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setGravity(Gravity.CENTER_VERTICAL);
        titles.setPadding(Theme.dp(this, 6), 0, Theme.dp(this, 6), 0);

        titleView = new TextView(this);
        titleView.setTextSize(13.5f);
        titleView.setTextColor(Theme.TEXT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titles.addView(titleView);

        subView = new TextView(this);
        subView.setTextSize(9.5f);
        subView.setTypeface(Typeface.MONOSPACE);
        subView.setTextColor(Theme.TEXT_FAINT);
        subView.setSingleLine(true);
        subView.setEllipsize(TextUtils.TruncateAt.START);
        titles.addView(subView);

        bar.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView run = iconBtn("▶", "构建", v -> runBuild());
        run.setTextColor(Theme.OK);
        bar.addView(run);
        bar.addView(iconBtn("⋯", "菜单", v -> showMenu()));
        return bar;
    }

    private LinearLayout buildStatusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(Theme.dp(this, 12), 0, Theme.dp(this, 4), 0);

        statusText = new TextView(this);
        statusText.setTextSize(10.5f);
        statusText.setTypeface(Typeface.MONOSPACE);
        statusText.setTextColor(Theme.TEXT_DIM);
        statusText.setSingleLine(true);
        bar.addView(statusText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView save = new TextView(this);
        save.setText("保存");
        save.setTextSize(11f);
        save.setTextColor(Theme.OK);
        save.setGravity(Gravity.CENTER);
        save.setPadding(Theme.dp(this, 12), 0, Theme.dp(this, 12), 0);
        save.setOnClickListener(v -> saveCurrent());
        bar.addView(save, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return bar;
    }

    private TextView iconBtn(String label, String desc, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(16f);
        t.setTextColor(Theme.TEXT_DIM);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(desc);
        t.setLayoutParams(new LinearLayout.LayoutParams(
                Theme.dp(this, 38), Theme.dp(this, 38)));
        t.setOnClickListener(l);
        return t;
    }

    // ============================================================ 抽屉

    private void openDrawer() {
        if (drawerOpen) return;
        drawerOpen = true;
        hideIme();
        File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
        if (tree.getRoot() == null || !home.getAbsolutePath().equals(tree.getRoot().getAbsolutePath())) {
            tree.setRoot(home);
        } else {
            tree.refresh();
        }
        drawer.setTranslationX(-drawerW);
        drawer.setVisibility(View.VISIBLE);
        scrim.setAlpha(0f);
        scrim.setVisibility(View.VISIBLE);
        drawer.animate().translationX(0f).setDuration(200).start();
        scrim.animate().alpha(1f).setDuration(200).start();
    }

    private void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        drawer.animate().translationX(-drawerW).setDuration(180)
                .withEndAction(() -> drawer.setVisibility(View.GONE)).start();
        scrim.animate().alpha(0f).setDuration(180)
                .withEndAction(() -> scrim.setVisibility(View.GONE)).start();
    }

    // ============================================================ 标签

    private void addTerminalTab() {
        Tab t = new Tab();
        t.type = T_TERM;
        t.title = "终端";
        t.view = term;
        tabs.add(t);
        tabBar.add(">_", "终端");
        selectTab(tabs.size() - 1);
    }

    private void openFile(File f) {
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            if (t.type == T_FILE && f.equals(t.file)) {
                selectTab(i);
                closeDrawer();
                return;
            }
        }

        CodeEditor ed = new CodeEditor(this);
        try {
            ed.load(f);
        } catch (Exception e) {
            toast("打不开 " + f.getName() + "：" + e.getMessage());
            return;
        }
        ed.setListener(editorListener);
        ed.setTextSizeSp(editorSp);

        Tab t = new Tab();
        t.type = T_FILE;
        t.file = f;
        t.title = f.getName();
        t.view = ed;
        t.editor = ed;
        tabs.add(t);
        tabBar.add("▪", f.getName());
        selectTab(tabs.size() - 1);
        closeDrawer();
    }

    private void selectTab(int i) {
        if (i < 0 || i >= tabs.size()) return;
        current = i;
        Tab t = tabs.get(i);

        content.removeAllViews();
        View v = t.view;
        if (v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
        content.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        selecting = true;
        tabBar.select(i);
        selecting = false;

        boolean isTerm = t.type == T_TERM;
        keyRow.setVisibility(isTerm ? View.VISIBLE : View.GONE);
        statusBar.setVisibility(isTerm ? View.GONE : View.VISIBLE);

        updateTitles();
        if (isTerm) {
            input.requestFocus();
        } else {
            t.editor.focus();
            t.editor.reportCursor();
        }
    }

    private void updateTitles() {
        if (current < 0 || current >= tabs.size()) return;
        Tab t = tabs.get(current);
        if (t.type == T_TERM) {
            titleView.setText("终端");
            subView.setText("Termux bash · JDK 17 · Gradle 8.11.1");
            statusText.setText("");
        } else {
            titleView.setText(t.title);
            subView.setText(relPath(t.file));
            statusText.setText("");
        }
    }

    private void closeTab(int i) {
        if (i < 0 || i >= tabs.size()) return;
        Tab t = tabs.get(i);
        if (t.type == T_TERM) {
            toast("终端标签不能关闭");
            return;
        }
        if (t.editor.isDirty()) {
            new AlertDialog.Builder(this)
                    .setTitle("还没保存")
                    .setMessage(t.title + " 有未保存的修改")
                    .setPositiveButton("保存并关闭", (d, w) -> {
                        try {
                            t.editor.save();
                        } catch (Exception e) {
                            toast("保存失败：" + e.getMessage());
                            return;
                        }
                        doClose(i);
                    })
                    .setNegativeButton("放弃", (d, w) -> doClose(i))
                    .setNeutralButton("取消", null)
                    .show();
            return;
        }
        doClose(i);
    }

    private void doClose(int i) {
        tabs.remove(i);
        tabBar.setListener(null);
        tabBar.remove(i);
        tabBar.setListener(tabListener);
        if (tabs.isEmpty()) {
            finish();
            return;
        }
        selectTab(Math.min(i, tabs.size() - 1));
    }

    private int indexOf(CodeEditor e) {
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).editor == e) return i;
        }
        return -1;
    }

    private Tab currentTab() {
        if (current < 0 || current >= tabs.size()) return null;
        return tabs.get(current);
    }

    // ============================================================ 启动

    private void startBootstrap() {
        /* 先在这里建好：抽屉要读 getHome()，后台线程赋值主线程不一定看得见 */
        bootstrap = new Bootstrap(this);

        final Bootstrap.Progress progress = text -> runOnUiThread(() -> {
            emu.appendText(text + "\r\n");
            term.scrollToBottom();
            term.postUpdate();
        });

        new Thread(() -> {
            progress.line("\u001b[38;5;39mTermIDE\u001b[0m  "
                    + "Termux bash · JDK 17 · Android SDK · Gradle 8.11.1");
            progress.line("\u001b[38;5;244m首次启动要解压约 350 MB 用户态，之后不再重复\u001b[0m");
            progress.line("");
            String err = bootstrap.run(progress);
            if (err != null) {
                progress.line("");
                progress.line("\u001b[38;5;203m✗ 启动失败\u001b[0m " + err);
                progress.line("把上面这段发给我就能定位。");
                return;
            }
            runOnUiThread(this::startSession);
        }, "bootstrap").start();
    }

    private void startSession() {
        if (bootstrap == null) return;
        String bash = new File(bootstrap.getPrefix(), "bin/bash").getAbsolutePath();
        try {
            session = TerminalSession.start(
                    new String[]{bash, "-i"},
                    bootstrap.envArray(),
                    bootstrap.homePath(),
                    emu);

            session.setListener(new TerminalSession.Listener() {
                @Override
                public void onOutput() {
                    term.postUpdate();
                }

                @Override
                public void onExit(int code) {
                    runOnUiThread(() -> {
                        emu.appendText("\r\n\u001b[38;5;214m[会话结束，退出码 " + code + "]\u001b[0m\r\n");
                        term.postUpdate();
                    });
                }
            });

            session.resize(term.getRows(), term.getCols());
            term.requestFocus();
            showIme();
        } catch (Exception e) {
            emu.appendText("\r\n\u001b[38;5;203m✗ 无法启动 bash: " + e.getMessage() + "\u001b[0m\r\n");
            term.postUpdate();
        }
    }

    // ============================================================ 构建

    private void runBuild() {
        if (session == null) {
            toast("终端还没起来，稍等一下");
            return;
        }
        File dir = projectRoot();
        if (dir == null) {
            toast("没找到 Gradle 工程（缺 settings.gradle）");
            return;
        }
        selectTab(0);
        String cmd = "cd " + shellQuote(dir.getAbsolutePath()) + " && gradle assembleDebug\n";
        session.write(cmd);
        showIme();
    }

    /** 当前文件所在工程；没有就退回内置示例 */
    private File projectRoot() {
        Tab t = currentTab();
        File start = null;
        if (t != null && t.type == T_FILE && t.file != null) {
            start = t.file.isDirectory() ? t.file : t.file.getParentFile();
        }
        File d = start;
        for (int i = 0; i < 12 && d != null; i++) {
            if (new File(d, "settings.gradle").isFile()
                    || new File(d, "settings.gradle.kts").isFile()) {
                return d;
            }
            d = d.getParentFile();
        }
        if (bootstrap != null) {
            File hello = new File(bootstrap.getHome(), "hello");
            if (hello.isDirectory()) return hello;
            return bootstrap.getHome();
        }
        return null;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // ============================================================ 新建 / 保存

    private void showNewDialog(File dir) {
        new AlertDialog.Builder(this)
                .setTitle("在 " + (dir == null ? "?" : dir.getName()) + " 下新建")
                .setItems(new String[]{"文件", "文件夹"}, (d, w) -> {
                    boolean folder = w == 1;
                    EditText et = new EditText(this);
                    et.setHint(folder ? "目录名" : "文件名，如 Main.java");
                    et.setTextColor(Theme.TEXT);
                    et.setHintTextColor(Theme.TEXT_FAINT);
                    et.setPadding(Theme.dp(this, 20), Theme.dp(this, 8),
                            Theme.dp(this, 20), Theme.dp(this, 8));

                    new AlertDialog.Builder(this)
                            .setTitle(folder ? "新建文件夹" : "新建文件")
                            .setView(et)
                            .setPositiveButton("创建", (dd, ww) -> {
                                String name = et.getText().toString().trim();
                                if (name.isEmpty() || name.contains("/")) {
                                    toast("名字不合法");
                                    return;
                                }
                                File f = new File(dir, name);
                                try {
                                    if (folder) {
                                        if (!f.mkdirs()) throw new Exception("创建失败");
                                        tree.refresh();
                                    } else {
                                        if (!f.createNewFile()) throw new Exception("创建失败");
                                        tree.refresh();
                                        openFile(f);
                                    }
                                } catch (Exception e) {
                                    toast(e.getMessage());
                                }
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .show();
    }

    private void saveCurrent() {
        Tab t = currentTab();
        if (t == null || t.type != T_FILE) {
            toast("当前不是文件标签");
            return;
        }
        try {
            t.editor.save();
            toast("已保存 " + t.title);
        } catch (Exception e) {
            toast("保存失败：" + e.getMessage());
        }
    }

    private void saveAll() {
        int n = 0;
        for (Tab t : tabs) {
            if (t.type == T_FILE && t.editor.isDirty()) {
                try {
                    t.editor.save();
                    n++;
                } catch (Exception e) {
                    toast(t.title + " 保存失败：" + e.getMessage());
                }
            }
        }
        toast(n == 0 ? "没有需要保存的文件" : "已保存 " + n + " 个文件");
    }

    // ============================================================ 输入

    private void sendInput(String s) {
        if (s == null) return;
        String out = applyModifiers(s);
        if (session != null) session.write(out);
    }

    private String applyModifiers(String s) {
        boolean ctrl = pendingCtrl;
        boolean alt = pendingAlt;
        if (!ctrl && !alt) return s;

        pendingCtrl = false;
        pendingAlt = false;
        updateModButtons();

        if (s.length() != 1) return s;
        int c = s.charAt(0);
        if (ctrl) {
            if (c >= 'a' && c <= 'z') c = c - 'a' + 1;
            else if (c >= 'A' && c <= 'Z') c = c - 'A' + 1;
            else if (c == ' ') c = 0;
            else c &= 0x1F;
        }
        String r = String.valueOf((char) c);
        return alt ? "\u001b" + r : r;
    }

    private void updateModButtons() {
        if (ctrlBtn != null) ctrlBtn.setTextColor(pendingCtrl ? Theme.OK : Theme.TEXT_DIM);
        if (altBtn != null) altBtn.setTextColor(pendingAlt ? Theme.OK : Theme.TEXT_DIM);
    }

    private void showIme() {
        input.requestFocus();
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideIme() {
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    // ============================================================ 快捷键栏

    private LinearLayout buildKeyRow() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(Theme.SURFACE);
        hs.setPadding(0, Theme.dp(this, 1), 0, Theme.dp(this, 1));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(row);

        addBtn(row, "ESC", "\u001b");
        addBtn(row, "TAB", "\t");
        ctrlBtn = addBtn(row, "CTRL", null);
        ctrlBtn.setOnClickListener(v -> {
            pendingCtrl = !pendingCtrl;
            updateModButtons();
        });
        altBtn = addBtn(row, "ALT", null);
        altBtn.setOnClickListener(v -> {
            pendingAlt = !pendingAlt;
            updateModButtons();
        });

        addBtn(row, "←", "\u001b[D");
        addBtn(row, "↑", "\u001b[A");
        addBtn(row, "↓", "\u001b[B");
        addBtn(row, "→", "\u001b[C");
        addBtn(row, "/", "/");
        addBtn(row, "-", "-");
        addBtn(row, "|", "|");
        addBtn(row, "~", "~");

        Button minus = addBtn(row, "A-", null);
        minus.setOnClickListener(v -> zoom(-1));
        Button plus = addBtn(row, "A+", null);
        plus.setOnClickListener(v -> zoom(+1));

        Button menu = addBtn(row, "≡", null);
        menu.setOnClickListener(v -> showMenu());

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return wrap;
    }

    private Button addBtn(LinearLayout parent, String label, String seq) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13f);
        b.setTextColor(Theme.TEXT_DIM);
        b.setTypeface(Typeface.MONOSPACE);
        b.setBackground(null);
        b.setPadding(Theme.dp(this, 10), 0, Theme.dp(this, 10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setAllCaps(false);
        if (seq != null) b.setOnClickListener(v -> sendInput(seq));
        parent.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return b;
    }

    private void zoom(int delta) {
        Tab t = currentTab();
        if (t != null && t.type == T_FILE) {
            editorSp = Math.max(8f, Math.min(22f, editorSp + delta));
            t.editor.setTextSizeSp(editorSp);
            return;
        }
        textSp = Math.max(8f, Math.min(24f, textSp + delta));
        term.setTextSizeSp(textSp);
    }

    // ============================================================ 菜单

    private void showMenu() {
        Tab t = currentTab();
        boolean file = t != null && t.type == T_FILE;

        String[] items = file
                ? new String[]{"保存", "全部保存", "关闭当前文件", "清屏终端", "重启会话", "退出"}
                : new String[]{"全部保存", "清屏", "发送 Ctrl-C", "字号加大", "字号减小",
                "重启会话", "退出"};

        new AlertDialog.Builder(this)
                .setItems(items, (d, w) -> {
                    if (file) {
                        switch (w) {
                            case 0:
                                saveCurrent();
                                break;
                            case 1:
                                saveAll();
                                break;
                            case 2:
                                closeTab(current);
                                break;
                            case 3:
                                sessionWrite("\u001b[H\u001b[2J");
                                selectTab(0);
                                break;
                            case 4:
                                restart();
                                break;
                            default:
                                finish();
                                break;
                        }
                    } else {
                        switch (w) {
                            case 0:
                                saveAll();
                                break;
                            case 1:
                                sessionWrite("\u001b[H\u001b[2J");
                                break;
                            case 2:
                                sessionWrite("\u0003");
                                break;
                            case 3:
                                zoom(+1);
                                break;
                            case 4:
                                zoom(-1);
                                break;
                            case 5:
                                restart();
                                break;
                            default:
                                finish();
                                break;
                        }
                    }
                })
                .show();
    }

    private void sessionWrite(String s) {
        if (session != null) session.write(s);
    }

    private void restart() {
        if (session != null) {
            session.hangup();
            session.close();
            session = null;
        }
        emu.appendText("\r\n");
        startSession();
    }

    // ============================================================ 杂项

    private String relPath(File f) {
        if (f == null) return "";
        String home = bootstrap != null ? bootstrap.getHome().getAbsolutePath() : null;
        String ap = f.getAbsolutePath();
        if (home != null && ap.startsWith(home)) return "~" + ap.substring(home.length());
        return ap;
    }

    private static String langName(SyntaxHighlighter.Lang l) {
        switch (l) {
            case JAVA:
                return "Java";
            case KOTLIN:
                return "Kotlin";
            case XML:
                return "XML";
            case GRADLE:
                return "Gradle";
            case SHELL:
                return "Shell";
            case JSON:
                return "JSON";
            case PROPS:
                return "Properties";
            case MARKDOWN:
                return "Markdown";
            default:
                return "Text";
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Theme.dp(this, v);
    }

    private void goImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) goImmersive();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.isCtrlPressed()
                && e.getKeyCode() == KeyEvent.KEYCODE_S) {
            Tab t = currentTab();
            if (t != null && t.type == T_FILE) {
                saveCurrent();
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onBackPressed() {
        if (drawerOpen) {
            closeDrawer();
            return;
        }
        Tab t = currentTab();
        if (t != null && t.type == T_FILE) {
            closeTab(current);
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) {
            if (session != null) {
                session.hangup();
                session.close();
            }
            finish();
            return;
        }
        lastBack = now;
        hideIme();
        toast("再按一次退出");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing() && session != null) {
            session.hangup();
            session.close();
            session = null;
        }
    }
}
