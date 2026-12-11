package com.termide;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
import com.termide.ui.ToolIcon;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * IDE 外壳，布局照 Android Studio 的新 UI 搭：
 *
 * <pre>
 * ┌──────────────────────────────────────────────┐
 * │ ≡  hello  ▾                      ▶   ⋯      │ 主工具栏 40dp
 * ├──┬───────────────────────────────────────────┤
 * │📁│ app/build.gradle ×│ MainActivity.java ×   │ 编辑器标签 34dp
 * │⚒ ├───────────────────────────────────────────┤
 * │>_│  1  package com.hello;                    │
 * │  │                                           │ 编辑器
 * │  ├───────────────────────────────────────────┤
 * │  │ ▾ Terminal                          ⤢  ×  │ 工具窗口标题 28dp
 * │  │ ~/hello $ gradle assembleDebug            │ 终端（可折叠/全屏）
 * │  │ [ESC][TAB][CTRL]...                       │ 功能键行
 * ├──┴───────────────────────────────────────────┤
 * │ ~/hello/app/build.gradle   Ln 4, Col 8  Java │ 状态栏 22dp
 * └──────────────────────────────────────────────┘
 * </pre>
 *
 * 终端从「一个标签」变成了底部的工具窗口（和 AS 的 Terminal 一样），
 * 编辑器区域没有打开文件时显示欢迎页。所有控件都是代码搭的，没有 XML 布局。
 */
public final class MainActivity extends Activity {

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    /* ---------------- 终端 ---------------- */
    private TerminalEmulator emu;
    private TerminalView term;
    private TerminalInput input;
    private TerminalSession session;
    private Bootstrap bootstrap;

    /* ---------------- 外壳 ---------------- */
    private LinearLayout root;
    private LinearLayout work;
    private TabBar tabBar;
    private FrameLayout editorArea;
    private View welcome;
    private LinearLayout toolWindow;
    private LinearLayout twBody;
    private LinearLayout keyRow;
    private LinearLayout statusBar;
    private TextView statusLeft;
    private TextView statusRight;
    private TextView projectTitle;

    /* 左侧工具条 */
    private View projectItem;
    private View terminalItem;

    /* 抽屉 */
    private FrameLayout shell;
    private View scrim;
    private View drawer;
    private FileTreeView tree;
    private int drawerW;
    private int drawerLeft;

    /* ---------------- 标签 ---------------- */
    private static final class Tab {
        String title;
        File file;
        CodeEditor editor;
        int line = 1;
        int col = 1;
    }

    private final List<Tab> tabs = new ArrayList<>();
    private int current = -1;

    /* ---------------- 工具窗口 ---------------- */
    private static final int TW_COLLAPSED = 0;
    private static final int TW_NORMAL = 1;
    private static final int TW_FULL = 2;
    private int twState = TW_NORMAL;
    private int twHeightPx;

    /* ---------------- 状态 ---------------- */
    private float textSp = 13f;
    private float editorSp = 13f;
    private boolean pendingCtrl;
    private boolean pendingAlt;
    private Button ctrlBtn;
    private Button altBtn;
    private long lastBack;
    private boolean drawerOpen;
    /** 刚从系统设置页回来，等 onResume 里复查存储权限 */
    private boolean pendingStorage;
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
            int i = indexOf(e);
            if (i < 0) return;
            Tab t = tabs.get(i);
            t.line = line;
            t.col = col;
            if (i == current) statusRight.setText(cursorText(t));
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

        input = new TerminalInput(this);
        input.setSink(this::sendInput);

        buildShell();
        applyTwState();
        selectTab(-1);

        term.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (term.getWidth() <= 0) return;
                term.removeOnLayoutChangeListener(this);
                /* 左侧工具条吃掉 40dp，目标列数比全屏时少一些，免得字被压得太小 */
                term.fitColumns(56, 8f);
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

        root.addView(buildTopBar(), lp(MP, dp(Theme.TOOLBAR_H)));

        View tbLine = new View(this);
        tbLine.setBackgroundColor(Theme.LINE);
        root.addView(tbLine, lp(MP, 1));

        /* ---- 中间：左侧工具条 + 工作区 ---- */
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(buildToolStrip(), lp(dp(Theme.TOOLBAR_W), MP));

        View stripLine = new View(this);
        stripLine.setBackgroundColor(Theme.LINE);
        body.addView(stripLine, lp(1, MP));

        body.addView(buildWork(), lpw(0, MP, 1f));
        root.addView(body, lpw(MP, 0, 1f));

        /* ---- 状态栏 ---- */
        View statusLine = new View(this);
        statusLine.setBackgroundColor(Theme.LINE);
        root.addView(statusLine, lp(MP, 1));

        statusBar = buildStatusBar();
        root.addView(statusBar, lp(MP, dp(Theme.STATUS_H)));

        /* ---- 抽屉 ---- */
        drawerW = Math.min(dp(Theme.DRAWER_W),
                Math.round(getResources().getDisplayMetrics().widthPixels * 0.78f));
        drawerLeft = dp(Theme.TOOLBAR_W) + 1;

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

            @Override
            public void onOpenInTerminal(File dir) {
                openInTerminal(dir);
            }

            @Override
            public void onRequestStorage() {
                requestStorageAccess();
            }
        });

        drawer = tree;
        drawer.setVisibility(View.GONE);

        scrim = new View(this);
        scrim.setBackgroundColor(0x99000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(v -> closeDrawer());

        shell = new FrameLayout(this);
        shell.addView(root, new FrameLayout.LayoutParams(MP, MP));
        shell.addView(scrim, new FrameLayout.LayoutParams(MP, MP));

        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(drawerW, MP, Gravity.START);
        dlp.leftMargin = drawerLeft;
        shell.addView(drawer, dlp);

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

    /* ---------------- 主工具栏 ---------------- */

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(2), 0, dp(4), 0);

        bar.addView(toolButton(ToolIcon.MENU, 17, "Project", v -> openDrawer()),
                lp(dp(36), dp(36)));

        LinearLayout nameBox = new LinearLayout(this);
        nameBox.setOrientation(LinearLayout.HORIZONTAL);
        nameBox.setGravity(Gravity.CENTER_VERTICAL);
        nameBox.setPadding(dp(2), 0, dp(6), 0);
        nameBox.setBackground(pressBg(0));
        nameBox.setOnClickListener(v -> openDrawer());

        projectTitle = new TextView(this);
        projectTitle.setText("TermIDE");
        projectTitle.setTextSize(13f);
        projectTitle.setTextColor(Theme.TEXT);
        projectTitle.setSingleLine(true);
        projectTitle.setEllipsize(TextUtils.TruncateAt.END);
        nameBox.addView(projectTitle);

        ToolIcon chev = new ToolIcon(this, ToolIcon.CHEVRON, 9);
        chev.setColor(Theme.TEXT_FAINT);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(9), dp(9));
        clp.leftMargin = dp(3);
        nameBox.addView(chev, clp);

        bar.addView(nameBox, lpw(0, MP, 1f));

        /* 运行按钮：绿色三角 + 圆角底，AS 的样子 */
        FrameLayout runBox = new FrameLayout(this);
        GradientDrawable rgb = new GradientDrawable();
        rgb.setColor(Theme.SURFACE_2);
        rgb.setCornerRadius(Theme.dpf(this, 6));
        runBox.setBackground(rgb);
        runBox.setContentDescription("构建");
        ToolIcon runIcon = new ToolIcon(this, ToolIcon.RUN, 12);
        runIcon.setColor(Theme.OK_BRIGHT);
        runBox.addView(runIcon, new FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER));
        runBox.setOnClickListener(v -> runBuild());

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(30), dp(24));
        rlp.rightMargin = dp(4);
        bar.addView(runBox, rlp);

        bar.addView(toolButton(ToolIcon.MORE, 15, "菜单", v -> showMenu()),
                lp(dp(34), dp(34)));
        return bar;
    }

    /* ---------------- 左侧工具窗口条 ---------------- */

    private View buildToolStrip() {
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setBackgroundColor(Theme.SURFACE);
        strip.setPadding(0, dp(2), 0, dp(2));

        projectItem = stripItem(ToolIcon.FOLDER, "Project", v -> {
            if (drawerOpen) closeDrawer();
            else openDrawer();
        });
        strip.addView(projectItem, lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));

        strip.addView(stripItem(ToolIcon.HAMMER, "构建", v -> runBuild()),
                lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));

        terminalItem = stripItem(ToolIcon.TERMINAL, "Terminal", v -> {
            if (twState == TW_COLLAPSED) setTwState(TW_NORMAL);
            else if (twState == TW_NORMAL) setTwState(TW_FULL);
            else setTwState(TW_NORMAL);
            showIme();
        });
        strip.addView(terminalItem, lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));

        strip.addView(new View(this), lpw(1, 0, 1f));

        strip.addView(stripItem(ToolIcon.SLIDERS, "设置", v -> showMenu()),
                lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));
        return strip;
    }

    private View stripItem(int iconType, String desc, View.OnClickListener l) {
        FrameLayout item = new FrameLayout(this);
        item.setContentDescription(desc);
        item.setClickable(true);
        item.setBackground(pressBg(0));

        ToolIcon ic = new ToolIcon(this, iconType, 18);
        item.addView(ic, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));

        View bar = new View(this);
        bar.setBackgroundColor(Theme.ACCENT);
        bar.setVisibility(View.INVISIBLE);
        item.addView(bar, new FrameLayout.LayoutParams(dp(2), dp(22),
                Gravity.START | Gravity.CENTER_VERTICAL));

        item.setTag(bar);
        item.setOnClickListener(l);
        return item;
    }

    private void setStripActive(View item, boolean active) {
        if (item == null) return;
        View bar = (View) item.getTag();
        if (bar != null) bar.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
        if (item instanceof ViewGroup && ((ViewGroup) item).getChildCount() > 0) {
            View first = ((ViewGroup) item).getChildAt(0);
            if (first instanceof ToolIcon) {
                ((ToolIcon) first).setColor(active ? Theme.ACCENT : Theme.TEXT_DIM);
            }
        }
    }

    /* ---------------- 工作区 ---------------- */

    private View buildWork() {
        work = new LinearLayout(this);
        work.setOrientation(LinearLayout.VERTICAL);
        work.setBackgroundColor(Theme.BG);

        tabBar = new TabBar(this);
        tabBar.setListener(tabListener);
        work.addView(tabBar, lp(MP, dp(Theme.TABBAR_H)));

        editorArea = new FrameLayout(this);
        editorArea.setBackgroundColor(Theme.ED_BG);
        work.addView(editorArea, lpw(MP, 0, 1f));

        welcome = buildWelcome();
        editorArea.addView(welcome, new FrameLayout.LayoutParams(MP, MP));

        toolWindow = buildToolWindow();
        work.addView(toolWindow, lp(MP, WC));

        return work;
    }

    private LinearLayout buildToolWindow() {
        LinearLayout tw = new LinearLayout(this);
        tw.setOrientation(LinearLayout.VERTICAL);
        tw.setBackgroundColor(Theme.SURFACE);

        View topLine = new View(this);
        topLine.setBackgroundColor(Theme.LINE);
        tw.addView(topLine, lp(MP, 1));

        /* ---- 标题栏 ---- */
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(8), 0, dp(2), 0);
        head.setBackgroundColor(Theme.SURFACE);

        ToolIcon twIcon = new ToolIcon(this, ToolIcon.TERMINAL, 12);
        twIcon.setColor(Theme.TEXT_DIM);
        head.addView(twIcon, lp(dp(13), dp(13)));

        TextView twTitle = new TextView(this);
        twTitle.setText("Terminal");
        twTitle.setTextSize(10.5f);
        twTitle.setTextColor(Theme.TEXT_DIM);
        twTitle.setPadding(dp(6), 0, 0, 0);
        head.addView(twTitle);

        head.addView(new View(this), lpw(0, 1, 1f));

        head.addView(toolButton(ToolIcon.EXPAND, 11, "最大化", v -> {
            setTwState(twState == TW_FULL ? TW_NORMAL : TW_FULL);
        }), lp(dp(28), dp(28)));

        head.addView(toolButton(ToolIcon.CLOSE, 11, "折叠", v -> setTwState(TW_COLLAPSED)),
                lp(dp(28), dp(28)));

        head.setOnClickListener(v -> {
            setTwState(twState == TW_COLLAPSED ? TW_NORMAL : TW_COLLAPSED);
        });

        tw.addView(head, lp(MP, dp(Theme.TW_HEAD_H)));

        /* ---- 终端 ---- */
        twBody = new LinearLayout(this);
        twBody.setOrientation(LinearLayout.VERTICAL);
        twBody.setBackgroundColor(Theme.BG);
        twBody.addView(term, lpw(MP, 0, 1f));

        twHeightPx = dp(196);
        tw.addView(twBody, lp(MP, twHeightPx));

        /* ---- 功能键 ---- */
        keyRow = buildKeyRow();
        tw.addView(keyRow, lp(MP, dp(Theme.KEYROW_H)));

        return tw;
    }

    private View buildWelcome() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Theme.ED_BG);
        box.setPadding(dp(20), 0, dp(20), dp(20));

        TextView logo = new TextView(this);
        logo.setText(">_");
        logo.setTextSize(24f);
        logo.setTypeface(Typeface.MONOSPACE);
        logo.setTextColor(Theme.ACCENT);
        logo.setGravity(Gravity.CENTER);
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(Theme.SURFACE_2);
        lbg.setCornerRadius(Theme.dpf(this, 12));
        logo.setBackground(lbg);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(70), dp(70));
        llp.bottomMargin = dp(18);
        box.addView(logo, llp);

        TextView title = new TextView(this);
        title.setText("TermIDE");
        title.setTextSize(20f);
        title.setTextColor(Theme.TEXT);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Android 终端 IDE");
        sub.setTextSize(12f);
        sub.setTextColor(Theme.TEXT_DIM);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WC, WC);
        slp.topMargin = dp(5);
        box.addView(sub, slp);

        TextView info = new TextView(this);
        info.setText("Gradle 8.11.1 · JDK 17 · SDK 35");
        info.setTextSize(9.5f);
        info.setTypeface(Typeface.MONOSPACE);
        info.setTextColor(Theme.TEXT_FAINT);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(WC, WC);
        ilp.topMargin = dp(10);
        box.addView(info, ilp);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(WC, WC);
        blp.topMargin = dp(26);
        box.addView(btns, blp);

        btns.addView(welcomeBtn("打开 Project", v -> openDrawer()));
        btns.addView(welcomeBtn("设备存储", v -> {
            if (!Storage.hasAccess(this)) {
                requestStorageAccess();
                return;
            }
            openDrawer();
            tree.setRoot(bootstrap != null ? bootstrap.getWorkspace() : Storage.workspace());
        }));
        btns.addView(welcomeBtn("新建文件", v -> {
            File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
            showNewDialog(home);
        }));
        btns.addView(welcomeBtn("构建 hello", v -> runBuild()));

        return box;
    }

    private View welcomeBtn(String text, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(11.5f);
        b.setTextColor(Theme.TEXT_DIM);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(13), dp(8), dp(13), dp(8));

        GradientDrawable d = new GradientDrawable();
        d.setColor(Theme.SURFACE);
        d.setCornerRadius(Theme.dpf(this, 6));
        d.setStroke(dp(1), Theme.LINE);
        b.setBackground(d);
        b.setOnClickListener(l);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WC, WC);
        lp.rightMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout buildStatusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(10), 0, dp(10), 0);

        statusLeft = new TextView(this);
        statusLeft.setText("就绪");
        statusLeft.setTextSize(9.5f);
        statusLeft.setTextColor(Theme.TEXT_FAINT);
        statusLeft.setSingleLine(true);
        statusLeft.setEllipsize(TextUtils.TruncateAt.START);
        bar.addView(statusLeft, lpw(0, WC, 1f));

        statusRight = new TextView(this);
        statusRight.setText("UTF-8");
        statusRight.setTextSize(9.5f);
        statusRight.setTypeface(Typeface.MONOSPACE);
        statusRight.setTextColor(Theme.TEXT_FAINT);
        statusRight.setSingleLine(true);
        statusRight.setPadding(dp(8), 0, 0, 0);
        bar.addView(statusRight);
        return bar;
    }

    /* ---------------- 小部件 ---------------- */

    private View toolButton(int iconType, float iconDp, String desc, View.OnClickListener l) {
        FrameLayout box = new FrameLayout(this);
        box.setContentDescription(desc);
        box.setBackground(pressBg(0));
        ToolIcon ic = new ToolIcon(this, iconType, iconDp);
        box.addView(ic, new FrameLayout.LayoutParams(
                Math.round(Theme.dpf(this, iconDp)), Math.round(Theme.dpf(this, iconDp)),
                Gravity.CENTER));
        box.setOnClickListener(l);
        return box;
    }

    private StateListDrawable pressBg(int radiusDp) {
        StateListDrawable d = new StateListDrawable();
        if (radiusDp > 0) {
            GradientDrawable pressed = new GradientDrawable();
            pressed.setColor(Theme.SURFACE_2);
            pressed.setCornerRadius(Theme.dpf(this, radiusDp));
            d.addState(new int[]{android.R.attr.state_pressed}, pressed);
        } else {
            d.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(Theme.SURFACE_2));
        }
        d.addState(new int[]{}, new ColorDrawable(0));
        return d;
    }

    // ============================================================ 工具窗口

    private void setTwState(int s) {
        if (twState == s) return;
        twState = s;
        applyTwState();
    }

    private void applyTwState() {
        boolean full = twState == TW_FULL;
        boolean collapsed = twState == TW_COLLAPSED;

        tabBar.setVisibility(full ? View.GONE : View.VISIBLE);
        editorArea.setVisibility(full ? View.GONE : View.VISIBLE);
        twBody.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        keyRow.setVisibility(collapsed ? View.GONE : View.VISIBLE);

        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) toolWindow.getLayoutParams();
        lp.height = full ? 0 : WC;
        lp.weight = full ? 1f : 0f;
        toolWindow.setLayoutParams(lp);

        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) twBody.getLayoutParams();
        blp.height = full ? 0 : twHeightPx;
        blp.weight = full ? 1f : 0f;
        twBody.setLayoutParams(blp);

        setStripActive(terminalItem, !collapsed);
    }

    // ============================================================ 抽屉

    private void openDrawer() {
        if (drawerOpen) return;
        drawerOpen = true;
        hideIme();

        File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
        File ws = bootstrap != null ? bootstrap.getWorkspace() : Storage.workspace();
        tree.setRoots(home, Storage.externalRoot(), ws);
        /* 根目录由用户选择，不要每次打开抽屉都强行切回 ~ */
        if (tree.getRoot() == null) tree.setRoot(home);
        else tree.refresh();

        Tab t = currentTab();
        if (t != null) tree.reveal(t.file);

        drawer.setTranslationX(-drawerW);
        drawer.setVisibility(View.VISIBLE);
        scrim.setAlpha(0f);
        scrim.setVisibility(View.VISIBLE);
        drawer.animate().translationX(0f).setDuration(200).start();
        scrim.animate().alpha(1f).setDuration(200).start();
        setStripActive(projectItem, true);
    }

    private void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        drawer.animate().translationX(-drawerW).setDuration(180)
                .withEndAction(() -> drawer.setVisibility(View.GONE)).start();
        scrim.animate().alpha(0f).setDuration(180)
                .withEndAction(() -> scrim.setVisibility(View.GONE)).start();
        setStripActive(projectItem, false);
    }

    // ============================================================ 存储权限

    /** 引导用户去系统设置开「所有文件访问权限」；已经开了就直接切到工作区 */
    private void requestStorageAccess() {
        File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
        File ws = bootstrap != null ? bootstrap.getWorkspace() : Storage.workspace();
        if (Storage.hasAccess(this)) {
            try {
                if (bootstrap != null) bootstrap.ensureWorkspace();
            } catch (Exception ignored) {
            }
            tree.setRoots(home, Storage.externalRoot(), ws);
            tree.setRoot(ws);
            if (!drawerOpen) openDrawer();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("需要「所有文件访问权限」")
                .setMessage(Storage.deniedHint())
                .setPositiveButton("去授权", (d, w) -> {
                    pendingStorage = true;
                    Storage.request(this);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!pendingStorage || !Storage.hasAccess(this)) return;
        pendingStorage = false;
        onStorageGranted();
    }

    @Override
    public void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        /* 正常路径是 onResume 先到；部分 ROM 从设置页返回不触发 onResume，这里兜底 */
        if (req == Storage.REQ_MANAGE && pendingStorage && Storage.hasAccess(this)) {
            pendingStorage = false;
            onStorageGranted();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == Storage.REQ_LEGACY && Storage.hasAccess(this)) onStorageGranted();
    }

    /** 授权成功：建工作区、示例工程复制过去、~/sdcard 软链，然后把树切到工作区 */
    private void onStorageGranted() {
        try {
            if (bootstrap != null) bootstrap.ensureWorkspace();
        } catch (Exception e) {
            toast("建工作区失败：" + e.getMessage());
        }
        File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
        File ws = bootstrap != null ? bootstrap.getWorkspace() : Storage.workspace();
        tree.setRoots(home, Storage.externalRoot(), ws);
        tree.setRoot(ws);
        if (!drawerOpen) openDrawer();
        toast("/sdcard/TermIDE 已可用");
    }

    private void openInTerminal(File dir) {
        if (dir == null) return;
        if (session == null) {
            toast("终端还没起来，稍等一下");
            return;
        }
        if (twState == TW_COLLAPSED) setTwState(TW_NORMAL);
        closeDrawer();
        session.write("cd " + shellQuote(dir.getAbsolutePath()) + "\n");
        showIme();
    }

    // ============================================================ 标签

    private void openFile(File f) {
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            if (f.equals(t.file)) {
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
        t.file = f;
        t.title = f.getName();
        t.editor = ed;
        tabs.add(t);
        tabBar.add(f.getName());
        selectTab(tabs.size() - 1);
        closeDrawer();
    }

    private void selectTab(int i) {
        current = i;
        editorArea.removeAllViews();

        View v = i < 0 ? welcome : tabs.get(i).editor;
        if (v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
        editorArea.addView(v, new FrameLayout.LayoutParams(MP, MP));

        selecting = true;
        tabBar.select(i);
        selecting = false;

        if (i < 0) {
            statusLeft.setText("就绪");
            statusRight.setText("UTF-8");
            hideIme();
            return;
        }

        Tab t = tabs.get(i);
        t.editor.focus();
        t.editor.reportCursor();
        statusLeft.setText(relPath(t.file));
        statusRight.setText(cursorText(t));
    }

    private void closeTab(int i) {
        if (i < 0 || i >= tabs.size()) return;
        Tab t = tabs.get(i);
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
        boolean wasCurrent = i == current;
        tabs.remove(i);
        tabBar.setListener(null);
        tabBar.remove(i);
        tabBar.setListener(tabListener);
        if (tabs.isEmpty()) {
            selectTab(-1);
            return;
        }
        if (wasCurrent) {
            selectTab(Math.min(i, tabs.size() - 1));
        } else {
            /* 关的是后台标签：只把索引挪一下，不要切走当前文件 */
            if (i < current) current--;
            Tab t = tabs.get(current);
            statusLeft.setText(relPath(t.file));
            statusRight.setText(cursorText(t));
        }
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

    private String cursorText(Tab t) {
        return "Ln " + t.line + ", Col " + t.col
                + "    UTF-8    " + langName(SyntaxHighlighter.detect(t.file.getName()));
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
            runOnUiThread(() -> {
                File proj = projectRoot();
                if (proj != null) projectTitle.setText(proj.getName());
                startSession();
            });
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
        if (twState == TW_COLLAPSED) setTwState(TW_NORMAL);

        statusLeft.setText("构建 " + dir.getName() + " …");
        String cmd = "cd " + shellQuote(dir.getAbsolutePath()) + " && gradle assembleDebug";
        /*
         * 工程放在 /sdcard 上时，Gradle 的工程缓存（.gradle/）也会落在 FUSE 上。
         * FUSE 的 fcntl 锁语义和 ext4 不完全一样，历史上有人撞到 "Could not lock"；
         * 把工程缓存指到私有目录能绕开，构建产物仍在工程的 build/ 下。
         */
        String ext = Storage.externalRoot().getAbsolutePath();
        if (dir.getAbsolutePath().startsWith(ext + "/")) {
            File cache = new File(bootstrap != null ? bootstrap.getHome() : getFilesDir(),
                    ".gradle/projects/" + dir.getName());
            cmd += " --project-cache-dir " + shellQuote(cache.getAbsolutePath());
        }
        session.write(cmd + "\n");
        showIme();
    }

    /** 当前文件所在工程；没有就退回内置示例 */
    private File projectRoot() {
        Tab t = currentTab();
        File start = null;
        if (t != null && t.file != null) {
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
                    et.setPadding(dp(20), dp(8), dp(20), dp(8));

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
        if (t == null) {
            toast("当前没有打开的文件");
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
            if (t.editor.isDirty()) {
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
        if (ctrlBtn != null) ctrlBtn.setTextColor(pendingCtrl ? Theme.ACCENT : Theme.TEXT_DIM);
        if (altBtn != null) altBtn.setTextColor(pendingAlt ? Theme.ACCENT : Theme.TEXT_DIM);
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

    // ============================================================ 功能键栏

    private LinearLayout buildKeyRow() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(Theme.SURFACE);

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

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.addView(hs, new LinearLayout.LayoutParams(MP, MP));
        return wrap;
    }

    private Button addBtn(LinearLayout parent, String label, String seq) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(12.5f);
        b.setTextColor(Theme.TEXT_DIM);
        b.setTypeface(Typeface.MONOSPACE);
        b.setBackground(null);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setAllCaps(false);
        if (seq != null) b.setOnClickListener(v -> sendInput(seq));
        parent.addView(b, new LinearLayout.LayoutParams(WC, MP));
        return b;
    }

    private void zoom(int delta) {
        Tab t = currentTab();
        if (t != null) {
            editorSp = Math.max(8f, Math.min(22f, editorSp + delta));
            t.editor.setTextSizeSp(editorSp);
            return;
        }
        textSp = Math.max(7f, Math.min(22f, textSp + delta));
        term.setTextSizeSp(textSp);
    }

    // ============================================================ 菜单

    private void showMenu() {
        String[] items = {"设备存储 / 存储权限", "新建文件", "保存", "全部保存", "清屏终端",
                "发送 Ctrl-C", "终端字号 +", "终端字号 -", "重启会话", "退出"};

        new AlertDialog.Builder(this)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0:
                            requestStorageAccess();
                            break;
                        case 1: {
                            File home = bootstrap != null
                                    ? bootstrap.getHome() : new File(getFilesDir(), "home");
                            Tab t = currentTab();
                            File dir = t != null && t.file != null ? t.file.getParentFile() : home;
                            showNewDialog(dir != null ? dir : home);
                            break;
                        }
                        case 2:
                            saveCurrent();
                            break;
                        case 3:
                            saveAll();
                            break;
                        case 4:
                            sessionWrite("\u001b[H\u001b[2J");
                            break;
                        case 5:
                            sessionWrite("\u0003");
                            break;
                        case 6:
                            zoom(+1);
                            break;
                        case 7:
                            zoom(-1);
                            break;
                        case 8:
                            restart();
                            break;
                        default:
                            finish();
                            break;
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

    private static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private static LinearLayout.LayoutParams lpw(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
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
            if (currentTab() != null) {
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
        if (twState == TW_FULL) {
            setTwState(TW_NORMAL);
            return;
        }
        if (current >= 0) {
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
