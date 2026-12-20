package com.apkbuilder.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

import com.apkbuilder.studio.build.ApkPipeline;
import com.apkbuilder.studio.ext.ExtensionManager;
import com.apkbuilder.studio.git.GitChange;
import com.apkbuilder.studio.git.GitPanel;
import com.apkbuilder.studio.git.GitRepo;
import com.apkbuilder.studio.git.GitRunner;
import com.apkbuilder.studio.terminal.KeyMapper;
import com.apkbuilder.studio.terminal.TerminalEmulator;
import com.apkbuilder.studio.terminal.TerminalInput;
import com.apkbuilder.studio.terminal.TerminalSession;
import com.apkbuilder.studio.terminal.TerminalView;
import com.apkbuilder.studio.toolchain.ToolchainManager;
import com.apkbuilder.studio.ui.CodeEditor;
import com.apkbuilder.studio.ui.CommandPalette;
import com.apkbuilder.studio.ui.DiffView;
import com.apkbuilder.studio.ui.FileTreeView;
import com.apkbuilder.studio.ui.SyntaxHighlighter;
import com.apkbuilder.studio.ui.TabBar;
import com.apkbuilder.studio.ui.Theme;
import com.apkbuilder.studio.ui.ToolIcon;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    /** 从项目列表进来时带的参数：工程目录绝对路径 */
    public static final String EXTRA_PROJECT = "com.apkbuilder.studio.PROJECT";

    /** 当前打开的工程（项目列表 / 新建向导传进来）；为空时退回旧的「按当前文件猜工程」逻辑 */
    private File openedProject;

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
    private FrameLayout twBody;
    private LinearLayout keyRow;
    private LinearLayout statusBar;
    private TextView statusLeft;
    private TextView statusRight;
    private TextView projectTitle;

    /* 左侧工具条 */
    private View projectItem;
    private View terminalItem;
    private View gitItem;

    /* 工具窗口里的两个标签页 */
    private static final int TOOL_TERMINAL = 0;
    private static final int TOOL_GIT = 1;
    private int toolTab = TOOL_TERMINAL;
    private View termBox;
    private GitPanel gitPanel;
    private View[] toolTabViews = new View[2];

    /* 扩展 */
    private ExtensionManager ext;
    private TextView statusBranch;

    /* 构建完成监视（构建命令末尾写 ~/.termide_last_build）+ 上次 APK 优化报告 */
    private final Handler buildWatch = new Handler(Looper.getMainLooper());
    private Runnable buildWatchTask;
    private String lastOptReport;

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
        /** 徽标按这个算类型，diff 标签的标题带后缀但徽标仍按原文件名 */
        String badgeName;
        File file;
        CodeEditor editor;
        View view;
        boolean diff;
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
    /** 等用户在系统设置里打开「安装未知应用」后要装的 APK */
    private String pendingInstallApk;
    /** 当前 Bootstrap 加载时的工具链代次；设置页切了 JDK / Gradle 后它变了就重启会话 */
    private int toolchainGen = -1;
    private static final int REQ_INSTALL = 0x5301;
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

        String pp = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_PROJECT);
        if (pp != null && !pp.isEmpty()) {
            File f = new File(pp);
            if (f.isDirectory()) openedProject = f;
        }

        emu = new TerminalEmulator(24, 80);
        term = new TerminalView(this);
        term.setEmulator(emu);
        term.setTextSizeSp(textSp);

        input = new TerminalInput(this);
        input.setSink(this::sendInput);

        buildShell();
        applyTwState();
        selectTab(-1);
        initExtensions();
        /* 从项目列表 / 新建向导进来的：默认把入口 Activity 的源码打开（MainActivity.java / .kt） */
        if (openedProject != null) openEntryFile(openedProject);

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
        /*
         * 遮罩别太黑：深色主题下 60% 黑会把工具栏和左侧工具条压成一片死黑，
         * 看着像 App 挂了。20% 足够分出层次，点一下仍然能关抽屉。
         */
        scrim.setBackgroundColor(0x33000000);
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
            if (Build.VERSION.SDK_INT < 28) return;
            WindowInsets ins = v.getRootWindowInsets();
            if (ins == null || ins.getDisplayCutout() == null) return;
            int cut = ins.getDisplayCutout().getSafeInsetTop();
            if (cut <= 0) return;

            /*
             * 有些 ROM 在「不画到状态栏下面」时，也会把状态栏高度算进
             * safeInsetTop。直接拿它当 padding 就会叠两层：窗口已经把内容
             * 压下来 52px，再补 52px，顶上白白多出 26dp 的空带（截图里
             * Project 标题下面那截空就是这个）。
             *
             * 所以先看自己现在离屏幕顶有多远：已经让开了就不补，
             * 只有真的贴到 0（全屏沉浸）时才补差值。
             */
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int need = Math.max(0, cut - loc[1]);
            if (need != root.getPaddingTop()) {
                root.setPadding(0, need, 0, 0);
                drawer.setPadding(0, need, 0, 0);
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
        projectTitle.setText(openedProject != null ? openedProject.getName() : "APK Builder Studio");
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
            /* 会话被终止过 / 用户敲过 exit：先重新拉一条，别打开一个死面板 */
            if (session == null || !session.isAlive()) {
                newSession();
                return;
            }
            if (twState == TW_COLLAPSED) setTwState(TW_NORMAL);
            else if (twState == TW_NORMAL) setTwState(TW_FULL);
            else setTwState(TW_NORMAL);
            showIme();
        });
        strip.addView(terminalItem, lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));

        gitItem = stripItem(ToolIcon.BRANCH, "Git", v -> selectToolTab(TOOL_GIT));
        strip.addView(gitItem, lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));

        strip.addView(stripItem(ToolIcon.PALETTE, "命令面板", v -> showCommandPalette()),
                lp(dp(Theme.TOOLBAR_W), dp(Theme.TOOLBAR_W)));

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

        /* ---- 标题栏：左边 Terminal / Git 两个页签，右边最大化 / 折叠 ---- */
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(2), 0, dp(2), 0);
        head.setBackgroundColor(Theme.SURFACE);

        toolTabViews[TOOL_TERMINAL] = new ToolTab(ToolIcon.TERMINAL, "Terminal", TOOL_TERMINAL);
        toolTabViews[TOOL_GIT] = new ToolTab(ToolIcon.BRANCH, "Git", TOOL_GIT);
        head.addView(toolTabViews[TOOL_TERMINAL], lp(WC, MP));
        head.addView(toolTabViews[TOOL_GIT], lp(WC, MP));

        head.addView(new View(this), lpw(0, 1, 1f));

        head.addView(toolButton(ToolIcon.EXPAND, 11, "最大化", v ->
                setTwState(twState == TW_FULL ? TW_NORMAL : TW_FULL)), lp(dp(28), dp(28)));

        head.addView(toolButton(ToolIcon.CLOSE, 11, "关闭", v -> setTwState(TW_COLLAPSED)),
                lp(dp(28), dp(28)));

        tw.addView(head, lp(MP, dp(Theme.TW_HEAD_H)));

        /* ---- 内容：终端和 Git 面板叠在一个 Frame 里，切页签只换可见性 ---- */
        twBody = new FrameLayout(this);
        twBody.setBackgroundColor(Theme.BG);

        termBox = new FrameLayout(this);
        ((FrameLayout) termBox).addView(term, new FrameLayout.LayoutParams(MP, MP));
        twBody.addView(termBox, new FrameLayout.LayoutParams(MP, MP));

        gitPanel = new GitPanel(this, gitHost);
        gitPanel.setVisibility(View.GONE);
        twBody.addView(gitPanel, new FrameLayout.LayoutParams(MP, MP));

        twHeightPx = dp(196);
        tw.addView(twBody, lp(MP, twHeightPx));

        /* ---- 功能键：只有终端页签需要 ---- */
        keyRow = buildKeyRow();
        tw.addView(keyRow, lp(MP, dp(Theme.KEYROW_H)));

        applyToolTab();
        return tw;
    }

    /** 工具窗口页签：图标 + 文字 + 底部 2dp 蓝线 */
    private final class ToolTab extends FrameLayout {
        private final ToolIcon icon;
        private final TextView label;
        private final Paint barPaint = new Paint();
        private boolean active;

        ToolTab(int iconType, String text, int which) {
            super(MainActivity.this);
            setClickable(true);
            setBackground(pressBg(0));
            barPaint.setColor(Theme.ACCENT);

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(7), 0, dp(9), 0);

            icon = new ToolIcon(MainActivity.this, iconType, 11);
            icon.setColor(Theme.TEXT_DIM);
            row.addView(icon, lp(dp(12), dp(12)));

            label = new TextView(MainActivity.this);
            label.setText(text);
            label.setTextSize(10.5f);
            label.setTextColor(Theme.TEXT_DIM);
            label.setIncludeFontPadding(false);
            label.setPadding(dp(6), 0, 0, 0);
            row.addView(label);

            addView(row, new FrameLayout.LayoutParams(WC, MP));

            setOnClickListener(v -> selectToolTab(which));
        }

        void setActive(boolean active) {
            this.active = active;
            icon.setColor(active ? Theme.ACCENT : Theme.TEXT_DIM);
            label.setTextColor(active ? Theme.TEXT : Theme.TEXT_DIM);
            label.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            invalidate();
        }

        /*
         * 下划线直接画，不要放一个 MATCH_PARENT 宽的子 View：
         * FrameLayout 在 WRAP_CONTENT 下会被那个子 View 撑满整行，
         * 页签吃掉整个标题栏，右边的「最大化 / 关闭」被挤到屏幕外面
         * —— 看起来就是「终端关不掉」。
         */
        @Override
        protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (!active) return;
            int h = dp(2);
            canvas.drawRect(0, getHeight() - h, getWidth(), getHeight(), barPaint);
        }
    }

    private void selectToolTab(int which) {
        toolTab = which;
        if (twState == TW_COLLAPSED) {
            twState = TW_NORMAL;
            applyTwState();
        } else {
            applyToolTab();
        }
        if (which == TOOL_GIT) {
            gitPanel.refresh();
        } else {
            showIme();
        }
    }

    private void applyToolTab() {
        boolean term = toolTab == TOOL_TERMINAL;
        if (toolTabViews[0] instanceof ToolTab) ((ToolTab) toolTabViews[0]).setActive(term);
        if (toolTabViews[1] instanceof ToolTab) ((ToolTab) toolTabViews[1]).setActive(!term);

        if (termBox != null) termBox.setVisibility(term ? View.VISIBLE : View.GONE);
        if (gitPanel != null) gitPanel.setVisibility(term ? View.GONE : View.VISIBLE);

        boolean open = twState != TW_COLLAPSED;
        if (keyRow != null) keyRow.setVisibility(term && open ? View.VISIBLE : View.GONE);

        setStripActive(terminalItem, term && open);
        setStripActive(gitItem, !term && open);
    }

    /** Git 面板要的那点上下文，全部由 Activity 提供 */
    private final GitPanel.Host gitHost = new GitPanel.Host() {
        @Override
        public String[] env() {
            return bootstrap != null ? bootstrap.envArray() : null;
        }

        @Override
        public String gitBin() {
            if (bootstrap == null) return null;
            File f = new File(bootstrap.getPrefix(), "bin/git");
            return f.exists() ? f.getAbsolutePath() : null;
        }

        @Override
        public File projectRoot() {
            return MainActivity.this.projectRoot();
        }

        @Override
        public void openDiff(GitChange change) {
            MainActivity.this.openDiff(change);
        }

        @Override
        public void toast(String msg) {
            MainActivity.this.toast(msg);
        }

        @Override
        public void onBranchChanged(String branch) {
            if (statusBranch == null) return;
            /* 不用 ⑂ 之类的符号：Roboto 里不一定有字形，缺字会变成方块 */
            statusBranch.setText(branch == null || branch.isEmpty() ? "" : "git " + branch);
        }

        @Override
        public void openInTerminal(File dir) {
            MainActivity.this.openInTerminal(dir);
        }
    };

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
        if (openedProject != null) {
            title.setText(openedProject.getName());
        } else {
            title.setText("APK Builder Studio");
        }
        title.setTextSize(18f);
        title.setTextColor(Theme.TEXT);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText(openedProject != null ? shortPath(openedProject) : "Android 终端 IDE");
        sub.setTextSize(12f);
        sub.setTextColor(Theme.TEXT_DIM);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        sub.setMaxWidth(dp(300));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WC, WC);
        slp.topMargin = dp(5);
        box.addView(sub, slp);

        TextView info = new TextView(this);
        info.setText(ToolchainManager.gradleLabel(this) + " · " + ToolchainManager.jdkLabel(this) + " · SDK 35");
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

        btns.addView(welcomeBtn("构建项目", true, v -> runBuild()));
        btns.addView(welcomeBtn("打开 Project", false, v -> openDrawer()));

        LinearLayout btns2 = new LinearLayout(this);
        btns2.setOrientation(LinearLayout.HORIZONTAL);
        btns2.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(WC, WC);
        blp2.topMargin = dp(10);
        box.addView(btns2, blp2);

        btns2.addView(welcomeBtn("安装 APK", false, v -> installBuiltApk()));
        btns2.addView(welcomeBtn("新建文件", false, v -> {
            File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
            showNewDialog(home);
        }));
        btns2.addView(welcomeBtn("项目列表", false, v -> backToProjects()));

        return box;
    }

    private View welcomeBtn(String text, boolean primary, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(11.5f);
        b.setTextColor(primary ? 0xFFFFFFFF : Theme.TEXT_DIM);
        if (primary) b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));

        GradientDrawable d = new GradientDrawable();
        d.setColor(primary ? Theme.ACCENT : Theme.SURFACE);
        d.setCornerRadius(Theme.dpf(this, 6));
        if (!primary) d.setStroke(dp(1), Theme.LINE);
        b.setBackground(d);
        b.setOnClickListener(l);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WC, WC);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        b.setLayoutParams(lp);
        return b;
    }

    /** 欢迎页上显示的工程路径：在 HOME 下面用 ~ 开头，太长就保留末尾两段 */
    private String shortPath(File dir) {
        String full = relPath(dir);
        String[] parts = full.split("/");
        if (parts.length > 4) {
            return "…/" + parts[parts.length - 2] + "/" + parts[parts.length - 1];
        }
        return full;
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

        /* 分支名：AS 的状态栏右侧也会挂一个 git 分支 */
        statusBranch = new TextView(this);
        statusBranch.setTextSize(9.5f);
        statusBranch.setTypeface(Typeface.MONOSPACE);
        statusBranch.setTextColor(Theme.TEXT_DIM);
        statusBranch.setSingleLine(true);
        statusBranch.setPadding(dp(6), 0, dp(6), 0);
        bar.addView(statusBranch);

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

        /*
         * 关闭就是整块收掉：连 28dp 的标题条也不留。
         * 以前只把内容藏起来、标题条还钉在底部，看着像「关不掉」；
         * 现在整块 GONE，编辑器吃满高度，重新打开走左侧工具条或 ⋯ 菜单。
         */
        toolWindow.setVisibility(collapsed ? View.GONE : View.VISIBLE);

        /* 收面板时把键盘一起收：否则面板没了、键盘还占半屏，看着像没关掉 */
        if (collapsed) {
            hideIme();
            input.clearFocus();
        }

        tabBar.setVisibility(full ? View.GONE : View.VISIBLE);
        editorArea.setVisibility(full ? View.GONE : View.VISIBLE);
        twBody.setVisibility(collapsed ? View.GONE : View.VISIBLE);

        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) toolWindow.getLayoutParams();
        lp.height = full ? 0 : WC;
        lp.weight = full ? 1f : 0f;
        toolWindow.setLayoutParams(lp);

        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) twBody.getLayoutParams();
        blp.height = full ? 0 : twHeightPx;
        blp.weight = full ? 1f : 0f;
        twBody.setLayoutParams(blp);

        applyToolTab();
    }

    // ============================================================ 抽屉

    private void openDrawer() {
        if (drawerOpen) return;
        drawerOpen = true;
        hideIme();

        File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
        File ws = bootstrap != null ? bootstrap.getWorkspace() : Storage.workspace();
        tree.setRoots(home, Storage.externalRoot(), ws);
        /* 根目录由用户选择，不要每次打开抽屉都强行切回 ~；刚打开工程就先落在工程目录 */
        if (tree.getRoot() == null) {
            tree.setRoot(openedProject != null ? openedProject : home);
        } else {
            tree.refresh();
        }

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
        if (ext != null) ext.setActivity(this);
        /* 从「安装未知应用」设置页回来：权限开了就继续装刚才那个 APK */
        resumePendingInstall(0);
        /* 从工具链设置页回来：JDK / Gradle 换了就重跑 Bootstrap 并重启会话 */
        if (bootstrap != null && toolchainGen >= 0 && ToolchainManager.generation(this) != toolchainGen) {
            toolchainGen = ToolchainManager.generation(this);
            reloadToolchain();
            return;
        }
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
        if (req == REQ_INSTALL && pendingInstallApk != null) {
            resumePendingInstall(0);
        }
    }

    /**
     * 从「安装未知应用」设置页返回后继续装。部分 ROM 写 AppOps 开关有延迟，
     * onResume 那一瞬间 canRequestPackageInstalls() 还是 false —— 隔 600ms 再查几次。
     */
    private void resumePendingInstall(int attempt) {
        final String p = pendingInstallApk;
        if (p == null) return;
        if (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = null;
            startApkInstaller(new File(p));
            return;
        }
        if (attempt >= 5) return;
        root.postDelayed(() -> {
            if (p.equals(pendingInstallApk)) resumePendingInstall(attempt + 1);
        }, 600);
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
            if (!t.diff && f.equals(t.file)) {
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
        t.badgeName = f.getName();
        t.editor = ed;
        t.view = ed;
        tabs.add(t);
        tabBar.add(f.getName(), f.getName());
        selectTab(tabs.size() - 1);
        closeDrawer();
        fireExtEvent("file.open", f.getAbsolutePath());
    }

    /** 打开一个只读的 diff 标签页；同一个文件同一种 diff 只开一个 */
    private void openDiff(GitChange change) {
        File repo = GitRunner.findRepoRoot(projectRoot());
        if (repo == null) {
            toast("找不到 Git 仓库");
            return;
        }
        String key = "diff:" + change.path + (change.staged ? ":staged" : ":work");
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            if (t.diff && key.equals(t.title)) {
                selectTab(i);
                return;
            }
        }

        DiffView dv = new DiffView(this);
        dv.setContent(change.name(), "正在读取差异…", "");

        Tab t = new Tab();
        t.diff = true;
        t.title = key;
        t.badgeName = change.name();
        t.file = new File(repo, change.path);
        t.view = dv;
        tabs.add(t);
        tabBar.add(change.name() + " \u00B1", change.name());
        selectTab(tabs.size() - 1);
        closeDrawer();

        final GitChange c = change;
        final DiffView view = dv;
        final String gitBin = gitBin();
        final String[] env = bootstrap != null ? bootstrap.envArray() : null;
        if (gitBin == null) {
            dv.setContent(change.name(), "", "用户态还没就绪，稍后再试");
            return;
        }
        new Thread(() -> {
            GitRunner runner = new GitRunner(repo, gitBin, env, "TermIDE", "termide@localhost");
            String text = new GitRepo(runner).diff(c);
            runOnUiThread(() -> view.setContent(c.name(),
                    c.staged ? "暂存区 vs HEAD" : "工作区 vs 暂存区", text));
        }, "git-diff").start();
    }

    private String gitBin() {
        if (bootstrap == null) return null;
        File f = new File(bootstrap.getPrefix(), "bin/git");
        return f.exists() ? f.getAbsolutePath() : null;
    }

    private void selectTab(int i) {
        current = i;
        editorArea.removeAllViews();

        View v = i < 0 ? welcome : tabs.get(i).view;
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
        statusLeft.setText(relPath(t.file));
        if (t.editor != null) {
            t.editor.focus();
            t.editor.reportCursor();
            statusRight.setText(cursorText(t));
        } else {
            statusRight.setText("Diff");
        }
    }

    private void closeTab(int i) {
        if (i < 0 || i >= tabs.size()) return;
        Tab t = tabs.get(i);
        if (t.editor != null && t.editor.isDirty()) {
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
            statusRight.setText(t.editor != null ? cursorText(t) : "Diff");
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
        String name = t.file == null ? "" : t.file.getName();
        return "Ln " + t.line + ", Col " + t.col
                + "    UTF-8    " + langName(SyntaxHighlighter.detect(name));
    }

    // ============================================================ 扩展

    /**
     * 扩展在 onCreate 就加载：加载只是扫目录 + DexClassLoader，几十毫秒，
     * 换来的是 ⋯ 菜单第一次打开就有扩展命令，不用等。
     */
    private void initExtensions() {
        ext = ExtensionManager.get(this);
        ext.setActivity(this);
        ext.setBridge(new ExtensionManager.Bridge() {
            @Override
            public File projectRoot() {
                return MainActivity.this.projectRoot();
            }

            @Override
            public File currentFile() {
                Tab t = currentTab();
                return t == null ? null : t.file;
            }

            @Override
            public String editorText() {
                Tab t = currentTab();
                return t == null || t.editor == null ? "" : t.editor.getText();
            }

            @Override
            public void insertText(String text) {
                Tab t = currentTab();
                if (t != null && t.editor != null) t.editor.insert(text);
            }

            @Override
            public void toast(String msg) {
                MainActivity.this.toast(msg);
            }

            /* ---------- v2：编辑器 ---------- */

            @Override
            public int[] selection() {
                Tab t = currentTab();
                if (t == null || t.editor == null) return new int[]{-1, -1};
                return t.editor.selection();
            }

            @Override
            public void replaceRange(int start, int end, String text) {
                Tab t = currentTab();
                if (t != null && t.editor != null) t.editor.replaceRange(start, end, text);
            }

            @Override
            public void setEditorText(String text) {
                Tab t = currentTab();
                if (t != null && t.editor != null) t.editor.setContent(text);
            }

            @Override
            public boolean saveCurrentFile() {
                Tab t = currentTab();
                if (t == null || t.editor == null) return false;
                try {
                    t.editor.save();
                    refreshGitIfVisible();
                    fireExtEvent("file.save", t.file.getAbsolutePath());
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }

            @Override
            public boolean openFile(File f) {
                if (f == null || !f.isFile()) return false;
                MainActivity.this.openFile(f);
                return true;
            }

            @Override
            public void runInTerminal(String command) {
                if (session == null) {
                    toast("终端还没起来，稍等一下");
                    return;
                }
                if (twState == TW_COLLAPSED) setTwState(TW_NORMAL);
                session.write(command + "\n");
            }
        });
        ext.ensureInit();
        if (openedProject != null) fireExtEvent("project.open", openedProject.getAbsolutePath());
    }

    /** 通知扩展：file.open / file.save / project.open / build.start */
    private void fireExtEvent(String event, String data) {
        if (ext != null) ext.fireEvent(event, data);
    }

    // ============================================================ 启动

    private void startBootstrap() {
        /* 先在这里建好：抽屉要读 getHome()，后台线程赋值主线程不一定看得见 */
        bootstrap = new Bootstrap(this);
        toolchainGen = ToolchainManager.generation(this);

        final Bootstrap.Progress progress = text -> runOnUiThread(() -> {
            emu.appendText(text + "\r\n");
            term.scrollToBottom();
            term.postUpdate();
        });

        new Thread(() -> {
            progress.line("\u001b[38;5;39mAPK Builder Studio\u001b[0m  "
                    + ToolchainManager.gradleLabel(MainActivity.this) + " · "
                    + ToolchainManager.jdkLabel(MainActivity.this) + " · Android SDK");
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
                if (toolTab == TOOL_GIT) gitPanel.refresh();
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
        /*
         * ~/hello 现在是指向 /sdcard/TermIDE/hello 的软链：不规范化的话
         * getAbsolutePath() 还是私有目录前缀，下面「是否在 sdcard 上」的判断会漏掉。
         */
        try {
            dir = dir.getCanonicalFile();
        } catch (Exception ignored) {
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
        /*
         * 末尾把 gradle 的退出码写进 ~/.termide_last_build：交互式终端拿不到子进程退出通知，
         * 宿主轮询这个文件就知道构建什么时候真正结束，然后跑扩展注册的 APK 优化器。
         */
        File marker = new File(bootstrap != null ? bootstrap.getHome() : getFilesDir(), BUILD_MARKER);
        //noinspection ResultOfMethodCallIgnored
        marker.delete();
        cmd += "; echo $? > \"$HOME/" + BUILD_MARKER + "\"";
        session.write(cmd + "\n");
        showIme();
        fireExtEvent("build.start", dir.getAbsolutePath());
        startBuildWatch(dir, marker);
    }

    private static final String BUILD_MARKER = ".termide_last_build";

    /** 轮询构建结束标记（400ms 一次，最多 30 分钟）；出现后触发 onBuildFinished */
    private void startBuildWatch(final File dir, final File marker) {
        stopBuildWatch();
        final long startedAt = System.currentTimeMillis();
        final long limit = startedAt + 30 * 60 * 1000L;
        buildWatchTask = new Runnable() {
            int emptyReads;

            @Override
            public void run() {
                if (!buildWatchTask.equals(this)) return;
                if (marker.isFile()) {
                    String s = readSmall(marker).trim();
                    if (!s.isEmpty()) {
                        //noinspection ResultOfMethodCallIgnored
                        marker.delete();
                        buildWatchTask = null;
                        int code;
                        try {
                            code = Integer.parseInt(s);
                        } catch (Exception e) {
                            code = -1;
                        }
                        onBuildFinished(dir, code, startedAt);
                        return;
                    }
                    if (++emptyReads > 10) {
                        buildWatchTask = null;
                        return;
                    }
                }
                if (System.currentTimeMillis() > limit) {
                    buildWatchTask = null;
                    return;
                }
                buildWatch.postDelayed(this, 400);
            }
        };
        buildWatch.postDelayed(buildWatchTask, 400);
    }

    private void stopBuildWatch() {
        if (buildWatchTask != null) buildWatch.removeCallbacks(buildWatchTask);
        buildWatchTask = null;
    }

    /** 构建结束：通知扩展，然后如果有 APK 优化器就对新产出的 APK 跑一遍流水线 */
    private void onBuildFinished(final File dir, final int code, final long startedAt) {
        fireExtEvent("build.finish", String.valueOf(code));
        if (code != 0) {
            if (statusLeft.getText().toString().startsWith("构建")) statusLeft.setText("就绪");
            return;
        }
        if (ext == null || !ext.hasApkOptimizers() || bootstrap == null) return;
        final List<File> all = new ArrayList<>();
        collectApks(new File(dir, "app/build/outputs/apk"), all, 0);
        final List<File> fresh = new ArrayList<>();
        for (File a : all) {
            /* 只处理这次构建新写出的 APK（文件系统时间戳粒度按秒，留 3 秒余量） */
            if (a.lastModified() >= startedAt - 3000L) fresh.add(a);
        }
        if (fresh.isEmpty()) return;
        for (File apk : fresh) {
            /* 这一轮构建产出的 APK 是新的原件，上一轮的 .orig 备份已过时，删掉让流水线重新备份 */
            File old = new File(apk.getParentFile(), apk.getName() + ".orig");
            if (old.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                old.delete();
            }
        }
        runApkPipeline(fresh, dir);
    }

    private void showOptReport(List<ApkPipeline.Result> results) {
        StringBuilder sb = new StringBuilder();
        long before = 0, after = 0;
        boolean anyChanged = false, anyErr = false;
        long millis = 0;
        for (ApkPipeline.Result r : results) {
            before += r.bytesBefore;
            after += r.bytesAfter;
            millis += r.millis;
            if (r.changed) anyChanged = true;
            if (!r.ok) anyErr = true;
            sb.append(r.apkName).append('\n');
            if (r.changed) {
                long saved = r.bytesBefore - r.bytesAfter;
                sb.append("  大小  ").append(fmtSize(r.bytesBefore)).append(" → ").append(fmtSize(r.bytesAfter))
                        .append("（").append(saved >= 0 ? "省 " : "多 ").append(fmtSize(Math.abs(saved)));
                if (saved != 0 && r.bytesBefore > 0) {
                    sb.append(String.format(Locale.US, " · %+.1f%%", saved * 100.0 / r.bytesBefore));
                }
                sb.append("）\n");
            } else if (r.ok) {
                sb.append("  大小  ").append(fmtSize(r.bytesBefore)).append("（未变）\n");
            }
            for (String l : r.lines) sb.append("  ").append(l).append('\n');
            if (r.error != null) sb.append("  \u2717 ").append(r.error).append('\n');
            sb.append('\n');
        }
        if (!results.isEmpty()) sb.append("耗时 ").append(millis).append(" ms");
        final String report = sb.toString().trim();
        lastOptReport = report;
        saveLastOptReport(report);
        statusLeft.setText("就绪");
        if (!anyChanged && !anyErr) {
            toast("APK 优化器已执行，APK 未改动");
            return;
        }
        if (anyErr) {
            toast("APK 优化有失败项，看报告");
        } else {
            long saved = before - after;
            toast(saved > 0 ? "APK 优化完成，省了 " + fmtSize(saved)
                    : "APK 优化完成（" + (saved == 0 ? "大小不变" : "增大 " + fmtSize(-saved)) + "）");
        }
        new AlertDialog.Builder(this)
                .setTitle("APK 优化报告")
                .setMessage(report)
                .setPositiveButton("知道了", null)
                .show();
    }

    private void showLastOptReport() {
        if (lastOptReport == null || lastOptReport.isEmpty()) {
            lastOptReport = loadLastOptReport();
        }
        if (lastOptReport == null || lastOptReport.isEmpty()) {
            toast("还没有优化记录：先装上带 APK 优化器的扩展，再点 ▶ 构建");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("上次 APK 优化报告")
                .setMessage(lastOptReport)
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 上次优化报告落盘，重启 App 后「上次 APK 优化报告」还能看 */
    private static final String LAST_OPT_FILE = "last_opt_report.txt";

    private void saveLastOptReport(String report) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(getFilesDir(), LAST_OPT_FILE))) {
            out.write(report.getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
    }

    private String loadLastOptReport() {
        return readText(new File(getFilesDir(), LAST_OPT_FILE), 64 * 1024);
    }

    private static String readText(File f, int max) {
        if (f == null || !f.isFile()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > max) break;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ============================================================ 手动优化 / 恢复

    /**
     * 手动对当前工程已经构建好的 APK 再跑一遍优化流水线（不用重新构建）。
     * 装好 APK Slim 扩展、或想重跑的时候用。
     */
    private void optimizeBuiltApkNow() {
        final File dir = projectRoot();
        if (dir == null) {
            toast("先打开一个工程");
            return;
        }
        if (ext == null || !ext.hasApkOptimizers()) {
            toast("还没有 APK 优化器：扩展管理里装「APK Slim」");
            return;
        }
        if (bootstrap == null) {
            toast("工具链还没就绪");
            return;
        }
        final List<File> apks = new ArrayList<>();
        collectApks(new File(dir, "app/build/outputs/apk"), apks, 0);
        if (apks.isEmpty()) {
            toast("还没有 APK，先点 ▶ 构建一次");
            return;
        }
        runApkPipeline(apks, dir);
    }

    /** 后台线程跑优化流水线 → UI 线程弹报告（构建后自动优化 / 手动优化共用） */
    private void runApkPipeline(final List<File> apks, final File dir) {
        final Bootstrap bs = bootstrap;
        if (bs == null || ext == null || apks.isEmpty()) return;
        statusLeft.setText("APK 优化中（" + apks.size() + " 个）…");
        new Thread(() -> {
            final List<ApkPipeline.Result> results = new ArrayList<>();
            for (File apk : apks) {
                results.add(ApkPipeline.process(getApplicationContext(), bs, ext, apk, dir));
            }
            runOnUiThread(() -> showOptReport(results));
        }, "apk-optimize").start();
    }

    private void collectSuffix(File dir, String suffix, List<File> out, int depth) {
        if (dir == null || depth > 6) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) collectSuffix(k, suffix, out, depth + 1);
            else if (k.getName().endsWith(suffix)) out.add(k);
        }
    }

    /** 优化前备份（*.apk.orig）一键还原，优化坏了不用重新构建 */
    private void restoreOptBackup() {
        File dir = projectRoot();
        if (dir == null) {
            toast("先打开一个工程");
            return;
        }
        final List<File> backups = new ArrayList<>();
        collectSuffix(new File(dir, "app/build/outputs/apk"), ".apk.orig", backups, 0);
        if (backups.isEmpty()) {
            toast("没有优化前的备份（*.apk.orig）");
            return;
        }
        java.util.Collections.sort(backups, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        int n = 0;
        for (File b : backups) {
            String name = b.getName();
            File target = new File(b.getParentFile(), name.substring(0, name.length() - ".orig".length()));
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(target);
                try (FileInputStream in = new FileInputStream(b)) {
                    byte[] buf = new byte[64 * 1024];
                    int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                } finally {
                    try { out.close(); } catch (Exception ignored) { }
                }
                //noinspection ResultOfMethodCallIgnored
                b.delete();
                n++;
            } catch (Exception e) {
                toast("恢复失败：" + e.getMessage());
                return;
            }
        }
        toast("已恢复优化前的 APK（" + n + " 个）");
    }

    private static String fmtSize(long bytes) {
        long b = Math.abs(bytes);
        if (b < 1024) return bytes + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
    }

    private static String readSmall(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 4096) break;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** 当前打开的工程；没有就从当前文件往上找，再退回内置示例 */
    private File projectRoot() {
        if (openedProject != null && openedProject.isDirectory()) return openedProject;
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
        if (t == null || t.editor == null) {
            toast("当前没有打开的文件");
            return;
        }
        try {
            t.editor.save();
            toast("已保存 " + t.title);
            refreshGitIfVisible();
            fireExtEvent("file.save", t.file.getAbsolutePath());
        } catch (Exception e) {
            toast("保存失败：" + e.getMessage());
        }
    }

    /** 保存后工作区变了，Git 面板开着就顺手刷一下 */
    private void refreshGitIfVisible() {
        if (gitPanel != null && toolTab == TOOL_GIT && twState != TW_COLLAPSED) {
            gitPanel.refresh();
        }
    }

    private void saveAll() {
        int n = 0;
        for (Tab t : tabs) {
            if (t.editor != null && t.editor.isDirty()) {
                try {
                    t.editor.save();
                    n++;
                    fireExtEvent("file.save", t.file.getAbsolutePath());
                } catch (Exception e) {
                    toast(t.title + " 保存失败：" + e.getMessage());
                }
            }
        }
        toast(n == 0 ? "没有需要保存的文件" : "已保存 " + n + " 个文件");
        if (n > 0) refreshGitIfVisible();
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
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        collectCommands(false, labels, actions);
        new AlertDialog.Builder(this)
                .setItems(labels.toArray(new String[0]), (d, w) -> actions.get(w).run())
                .show();
    }

    /** 命令面板（Ctrl+Shift+P）：同一张命令表，带输入筛选 */
    private void showCommandPalette() {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        collectCommands(true, labels, actions);
        CommandPalette.show(this, labels.toArray(new String[0]), actions.toArray(new Runnable[0]));
    }

    /**
     * 内置命令 + 扩展注册的命令。
     * palette=false 给 ⋯ 菜单用（原样）；palette=true 给命令面板用（补上「构建工程」，
     * 扩展命令后面标出来源扩展名，不显示「命令面板」自己）。
     */
    private void collectCommands(boolean palette, List<String> labels, List<Runnable> actions) {
        if (palette) {
            addMenu(labels, actions, "构建工程（gradle assembleDebug）", this::runBuild);
        } else {
            addMenu(labels, actions, "命令面板…", this::showCommandPalette);
        }
        addMenu(labels, actions, "项目列表", this::backToProjects);
        addMenu(labels, actions, "安装 APK", this::installBuiltApk);
        addMenu(labels, actions, "优化已构建 APK（手动）", this::optimizeBuiltApkNow);
        addMenu(labels, actions, "工具链设置（JDK / Gradle）", this::openToolchain);
        addMenu(labels, actions, "设备存储 / 存储权限", this::requestStorageAccess);
        addMenu(labels, actions, "新建文件", () -> {
            File home = bootstrap != null ? bootstrap.getHome() : new File(getFilesDir(), "home");
            Tab t = currentTab();
            File dir = t != null && t.file != null ? t.file.getParentFile() : home;
            showNewDialog(dir != null ? dir : home);
        });
        addMenu(labels, actions, "保存", this::saveCurrent);
        addMenu(labels, actions, "全部保存", this::saveAll);
        addMenu(labels, actions, "上次 APK 优化报告", this::showLastOptReport);
        addMenu(labels, actions, "恢复优化前 APK（备份 .orig）", this::restoreOptBackup);
        addMenu(labels, actions, "Git 面板", () -> selectToolTab(TOOL_GIT));
        addMenu(labels, actions, "扩展管理", this::openExtensions);
        addMenu(labels, actions, "清屏终端", () -> sessionWrite("\u001b[H\u001b[2J"));
        addMenu(labels, actions, "发送 Ctrl-C", () -> sessionWrite("\u0003"));
        addMenu(labels, actions, "终端字号 +", () -> zoom(+1));
        addMenu(labels, actions, "终端字号 -", () -> zoom(-1));
        addMenu(labels, actions, "新建会话", this::newSession);
        addMenu(labels, actions, "终止会话", this::terminateSession);
        addMenu(labels, actions, "关闭终端面板", () -> setTwState(TW_COLLAPSED));
        addMenu(labels, actions, openedProject != null ? "关闭工程" : "退出", this::finish);

        /* 扩展注册的命令排在最后；菜单里前缀一个小点，面板里标来源扩展名 */
        if (ext != null) {
            for (final ExtensionManager.MenuItem m : ext.menuItems()) {
                if (palette) {
                    labels.add(m.title + "  \u00B7  " + (m.extName == null || m.extName.isEmpty()
                            ? m.extId : m.extName));
                } else {
                    labels.add("\u00B7 " + m.title);
                }
                actions.add(m.action);
            }
        }
    }

    private static void addMenu(List<String> labels, List<Runnable> actions,
                                String label, Runnable action) {
        labels.add(label);
        actions.add(action);
    }

    private void openExtensions() {
        startActivity(new android.content.Intent(this,
                com.apkbuilder.studio.ui.ExtensionsActivity.class));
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

    /** 新开一条 shell：旧的先收掉，面板跟着打开 */
    private void newSession() {
        if (bootstrap == null) {
            toast("用户态还在解压，稍等一下");
            return;
        }
        restart();
        if (twState == TW_COLLAPSED) setTwState(TW_NORMAL);
        showIme();
    }

    /**
     * 终止会话：SIGHUP 挂断进程组（前台跑着的 gradle 也会一起收），再关 master fd。
     * 面板同时收掉 —— 这个动作的语义就是「不要这个终端了」。
     */
    private void terminateSession() {
        if (session == null) {
            toast("终端没有在跑");
            return;
        }
        session.hangup();
        session.close();
        session = null;
        emu.appendText("\r\n\u001b[38;5;244m[会话已终止 · ⋯ → 新建会话 可重新打开]\u001b[0m\r\n");
        term.postUpdate();
        setTwState(TW_COLLAPSED);
        toast("终端会话已终止");
    }

    // ============================================================ 打开工程默认文件

    /** 打开工程时默认打开入口 Activity 的源码（MainActivity.java / MainActivity.kt） */
    private void openEntryFile(File project) {
        File f = findEntryFile(project);
        if (f != null && f.isFile()) openFile(f);
    }

    private File findEntryFile(File project) {
        File main = null, anyActivity = null, anyKt = null, anyJava = null;
        for (String rel : new String[]{"app/src/main/java", "app/src/main/kotlin"}) {
            List<File> files = new ArrayList<>();
            collectSources(new File(project, rel), files, 0);
            for (File f : files) {
                String n = f.getName();
                if (n.equals("MainActivity.java") || n.equals("MainActivity.kt")) return f;
                if (anyActivity == null && (n.endsWith("Activity.java") || n.endsWith("Activity.kt"))) {
                    anyActivity = f;
                }
                if (anyKt == null && n.endsWith(".kt")) anyKt = f;
                if (anyJava == null && n.endsWith(".java")) anyJava = f;
            }
        }
        if (anyActivity != null) return anyActivity;
        if (anyKt != null) return anyKt;
        return anyJava != null ? anyJava : main;
    }

    private void collectSources(File dir, List<File> out, int depth) {
        if (dir == null || depth > 12) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        java.util.Arrays.sort(kids, (a, b) -> a.getName().compareTo(b.getName()));
        for (File k : kids) {
            if (k.isDirectory()) collectSources(k, out, depth + 1);
            else if (k.getName().endsWith(".java") || k.getName().endsWith(".kt")) out.add(k);
        }
    }

    // ============================================================ 安装 APK

    /** 把当前工程构建出来的 APK 交给系统安装器（菜单「安装 APK」/ 欢迎页按钮） */
    private void installBuiltApk() {
        File dir = projectRoot();
        if (dir == null) {
            toast("先打开一个工程");
            return;
        }
        final List<File> apks = new ArrayList<>();
        collectApks(new File(dir, "app/build/outputs/apk"), apks, 0);
        if (apks.isEmpty()) {
            toast("还没有 APK，先点 ▶ 构建一次");
            return;
        }
        java.util.Collections.sort(apks, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        if (apks.size() == 1) {
            startApkInstaller(apks.get(0));
            return;
        }
        String[] items = new String[apks.size()];
        for (int i = 0; i < apks.size(); i++) {
            File f = apks.get(i);
            items[i] = f.getName() + "  ·  " + (f.length() / 1024 / 1024) + " MB";
        }
        new AlertDialog.Builder(this)
                .setTitle("选择要安装的 APK")
                .setItems(items, (d, w) -> startApkInstaller(apks.get(w)))
                .show();
    }

    private void collectApks(File dir, List<File> out, int depth) {
        if (dir == null || depth > 6) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) collectApks(k, out, depth + 1);
            else if (k.getName().endsWith(".apk")) out.add(k);
        }
    }

    private void startApkInstaller(File apk) {
        if (apk == null || !apk.isFile()) {
            toast("APK 不存在：" + (apk == null ? "?" : apk.getName()));
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apk.getAbsolutePath();
            new AlertDialog.Builder(this)
                    .setTitle("允许安装应用")
                    .setMessage("系统要求先允许「APK Builder Studio」安装未知应用。\n"
                            + "点「去设置」打开开关，返回后会自动继续安装。")
                    .setPositiveButton("去设置", (d, w) -> {
                        try {
                            startActivityForResult(new Intent(
                                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            android.net.Uri.parse("package:" + getPackageName())),
                                    REQ_INSTALL);
                        } catch (Exception e) {
                            toast("打不开设置页：" + e.getMessage());
                        }
                    })
                    .setNegativeButton("取消", (d, w) -> pendingInstallApk = null)
                    .show();
            return;
        }
        android.net.Uri uri = ApkProvider.uriFor(apk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, ApkProvider.MIME_APK);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        i.setClipData(android.content.ClipData.newRawUri("apk", uri));
        try {
            startActivity(i);
            toast("已交给系统安装器：" + apk.getName());
        } catch (Exception e) {
            toast("无法启动安装器：" + e.getMessage());
        }
    }

    // ============================================================ 工具链设置

    private void openToolchain() {
        startActivity(new Intent(this, ToolchainActivity.class));
    }

    /** 工具链切换后：收掉旧会话、重新跑 Bootstrap（重建软链与环境变量）再起新会话 */
    private void reloadToolchain() {
        if (session != null) {
            session.hangup();
            session.close();
            session = null;
        }
        emu.appendText("\r\n\u001b[38;5;39m工具链已切换，重新加载环境…\u001b[0m\r\n");
        term.postUpdate();
        startBootstrap();
    }

    // ============================================================ 杂项

    /** 关闭当前工程回到项目列表；终端会话一并收掉，避免后台留着一个 bash */
    private void backToProjects() {
        if (session != null) {
            session.hangup();
            session.close();
            session = null;
        }
        Intent i = new Intent(this, ProjectListActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
        finish();
    }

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
        /* 从项目列表 / 新建向导进来的：根界面再按返回就是回项目列表，而不是退出 App */
        if (openedProject != null) {
            backToProjects();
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
        stopBuildWatch();
        if (isFinishing() && session != null) {
            session.hangup();
            session.close();
            session = null;
        }
    }
}
