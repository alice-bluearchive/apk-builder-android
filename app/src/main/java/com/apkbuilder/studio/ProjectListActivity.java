package com.apkbuilder.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.apkbuilder.studio.project.ProjectInfo;
import com.apkbuilder.studio.project.ProjectStore;
import com.apkbuilder.studio.ui.ProjectPreviewView;
import com.apkbuilder.studio.ui.Theme;
import com.apkbuilder.studio.ui.ToolIcon;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 启动页 / 项目列表，照 Android Studio 的 Welcome 屏做：
 *
 * - 第一次进来先显示「正在准备构建环境」的进度页（解压 JDK / Gradle / SDK / 离线仓库），
 *   解完自动切到项目列表；以后启动工具链已就绪，直接进列表。
 * - 列表里每张卡片带一个迷你手机示意图（模板 + 主题色），点一下带着工程路径进编辑器。
 * - 「新建项目」进向导选类型和主题色；「打开项目…」填路径打开已有的 Gradle 工程。
 */
public final class ProjectListActivity extends Activity {

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    /* 项目列表 */
    private LinearLayout content;
    private LinearLayout listBox;
    private TextView countLabel;
    private TextView storageText;
    private TextView verText;

    /* 准备环境页 */
    private LinearLayout setupView;
    private TextView setupStep;
    private TextView setupPct;
    private TextView setupLog;
    private TextView setupErr;
    private TextView setupRetry;
    private ProgressBar setupBar;
    private final List<String> logs = new ArrayList<>();

    private boolean ready;
    private boolean booting;
    private boolean pendingStorage;
    private long lastBack;
    private List<ProjectInfo> projects = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);

        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(Theme.BG);

        content = buildContent();
        content.setVisibility(View.GONE);
        shell.addView(content, new FrameLayout.LayoutParams(MP, MP));

        setupView = buildSetup();
        setupView.setVisibility(View.GONE);
        shell.addView(setupView, new FrameLayout.LayoutParams(MP, MP));

        setContentView(shell);
        applyInsets(content);
        applyInsets(setupView);

        if (Bootstrap.isReady(this)) {
            showList();
        } else {
            startSetup();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (ready) refreshProjects();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ready) refreshProjects();
        if (pendingStorage && Storage.hasAccess(this)) {
            pendingStorage = false;
            onStorageGranted();
        }
    }

    @Override
    public void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == Storage.REQ_MANAGE && pendingStorage && Storage.hasAccess(this)) {
            pendingStorage = false;
            onStorageGranted();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == Storage.REQ_LEGACY && Storage.hasAccess(this)) {
            pendingStorage = false;
            onStorageGranted();
        }
    }

    // ============================================================ 项目列表界面

    private LinearLayout buildContent() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Theme.BG);

        /* ---- 头部：Logo + 名字 + 状态胶囊 ---- */
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(22), dp(20), dp(4));

        TextView logo = new TextView(this);
        logo.setText(">_");
        logo.setTextSize(16f);
        logo.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        logo.setTextColor(0xFFFFFFFF);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(round(Theme.ACCENT, dp(11)));
        header.addView(logo, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText("APK Builder Studio");
        t1.setTextSize(18f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(Theme.TEXT);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText("Android 终端 IDE · 离线构建");
        t2.setTextSize(11f);
        t2.setTextColor(Theme.TEXT_DIM);
        LinearLayout.LayoutParams t2lp = new LinearLayout.LayoutParams(WC, WC);
        t2lp.topMargin = dp(3);
        titles.addView(t2, t2lp);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, WC, 1f);
        tlp.leftMargin = dp(12);
        header.addView(titles, tlp);

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(round(Theme.SURFACE_2, dp(20)));
        pill.setPadding(dp(9), dp(5), dp(10), dp(5));
        View dot = new View(this);
        dot.setBackground(round(Theme.OK_BRIGHT, dp(4)));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.rightMargin = dp(5);
        pill.addView(dot, dlp);
        TextView pt = new TextView(this);
        pt.setText("就绪");
        pt.setTextSize(9.5f);
        pt.setTextColor(Theme.TEXT_DIM);
        pill.addView(pt);
        header.addView(pill);

        col.addView(header, lp(MP, WC));

        /* ---- 两个大按钮：新建项目 / 打开项目 ---- */
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(20), dp(16), dp(20), dp(4));

        View newBtn = actionButton(true, "新建项目", v ->
                startActivity(new Intent(this, NewProjectActivity.class)));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        nlp.rightMargin = dp(10);
        actions.addView(newBtn, nlp);

        actions.addView(actionButton(false, "打开项目…", v -> showOpenDialog()),
                new LinearLayout.LayoutParams(dp(114), dp(44)));

        col.addView(actions, lp(MP, WC));

        /* ---- 标题行 ---- */
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.HORIZONTAL);
        sec.setGravity(Gravity.CENTER_VERTICAL);
        sec.setPadding(dp(20), dp(20), dp(20), dp(10));

        TextView st = new TextView(this);
        st.setText("最近项目");
        st.setTextSize(13f);
        st.setTypeface(Typeface.DEFAULT_BOLD);
        st.setTextColor(Theme.TEXT);
        sec.addView(st);

        countLabel = new TextView(this);
        countLabel.setTextSize(11f);
        countLabel.setTextColor(Theme.TEXT_FAINT);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(WC, WC);
        clp.leftMargin = dp(8);
        sec.addView(countLabel, clp);
        col.addView(sec, lp(MP, WC));

        /* ---- 列表 ---- */
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(20), 0, dp(20), dp(14));
        sv.addView(listBox, new FrameLayout.LayoutParams(MP, WC));
        col.addView(sv, new LinearLayout.LayoutParams(MP, 0, 1f));

        /* ---- 页脚：工作区状态 + 版本 ---- */
        View line = new View(this);
        line.setBackgroundColor(Theme.LINE_SOFT);
        col.addView(line, lp(MP, 1));

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setPadding(dp(20), dp(10), dp(20), dp(12));

        storageText = new TextView(this);
        storageText.setTextSize(10.5f);
        storageText.setLineSpacing(dp(2), 1f);
        storageText.setOnClickListener(v -> onStorageClick());
        foot.addView(storageText, lp(MP, WC));

        verText = new TextView(this);
        verText.setTextSize(9.5f);
        verText.setTypeface(Typeface.MONOSPACE);
        verText.setTextColor(Theme.TEXT_FAINT);
        verText.setOnClickListener(v -> startActivity(new Intent(this, ToolchainActivity.class)));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(WC, WC);
        vlp.topMargin = dp(5);
        foot.addView(verText, vlp);

        col.addView(foot, lp(MP, WC));
        return col;
    }

    private View actionButton(boolean primary, String label, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setClickable(true);
        b.setContentDescription(label);

        if (primary) {
            b.setBackground(stateBg(Theme.ACCENT, 0xFF2F63D9, dp(9), 0, 0));
            ToolIcon plus = new ToolIcon(this, ToolIcon.PLUS, 12);
            plus.setColor(0xFFFFFFFF);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(12), dp(12));
            plp.rightMargin = dp(7);
            b.addView(plus, plp);

            TextView t = new TextView(this);
            t.setText(label);
            t.setTextSize(13.5f);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(0xFFFFFFFF);
            b.addView(t);
        } else {
            b.setBackground(stateBg(Theme.SURFACE, Theme.SURFACE_2, dp(9), dp(1), Theme.LINE));
            TextView t = new TextView(this);
            t.setText(label);
            t.setTextSize(13f);
            t.setTextColor(Theme.TEXT);
            b.addView(t);
        }
        b.setOnClickListener(l);
        return b;
    }

    private void refreshProjects() {
        projects = ProjectStore.list(this);
        countLabel.setText(projects.isEmpty() ? "" : projects.size() + " 个");
        listBox.removeAllViews();

        if (projects.isEmpty()) {
            listBox.addView(buildEmpty());
        } else {
            for (ProjectInfo p : projects) {
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(MP, WC);
                clp.bottomMargin = dp(10);
                listBox.addView(projectCard(p), clp);
            }
        }
        updateStorageText();
    }

    private View buildEmpty() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(10), dp(46), dp(10), dp(30));

        FrameLayout iconBox = new FrameLayout(this);
        ToolIcon ic = new ToolIcon(this, ToolIcon.FOLDER, 32);
        ic.setColor(Theme.TEXT_FAINT);
        iconBox.addView(ic, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
        box.addView(iconBox, new LinearLayout.LayoutParams(dp(56), dp(56)));

        TextView title = new TextView(this);
        title.setText("还没有项目");
        title.setTextSize(14f);
        title.setTextColor(Theme.TEXT);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(WC, WC);
        tlp.topMargin = dp(14);
        box.addView(title, tlp);

        TextView desc = new TextView(this);
        desc.setText("点上面的「新建项目」，选一个项目类型和主题色就能开始");
        desc.setTextSize(11.5f);
        desc.setTextColor(Theme.TEXT_FAINT);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(WC, WC);
        dlp.topMargin = dp(8);
        box.addView(desc, dlp);
        return box;
    }

    private View projectCard(ProjectInfo p) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(12), dp(10), dp(12));
        card.setClickable(true);
        card.setBackground(stateBg(Theme.SURFACE, Theme.SURFACE_2, dp(12), dp(1), Theme.LINE_SOFT));
        card.setOnClickListener(v -> openProject(p));

        ProjectPreviewView pv = new ProjectPreviewView(this);
        pv.set(p.typeId, p.color);
        LinearLayout.LayoutParams pvlp = new LinearLayout.LayoutParams(dp(44), dp(58));
        pvlp.rightMargin = dp(14);
        card.addView(pv, pvlp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView name = new TextView(this);
        name.setText(p.name);
        name.setTextSize(15f);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(Theme.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name, lp(MP, WC));

        TextView sub = new TextView(this);
        sub.setText(p.pkg.isEmpty() ? p.dir.getAbsolutePath() : p.pkg);
        sub.setTextSize(10.5f);
        sub.setTypeface(Typeface.MONOSPACE);
        sub.setTextColor(Theme.TEXT_DIM);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MP, WC);
        slp.topMargin = dp(3);
        col.addView(sub, slp);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(MP, WC);
        mlp.topMargin = dp(7);

        TextView badge = new TextView(this);
        badge.setText(p.typeName);
        badge.setTextSize(9.5f);
        badge.setTextColor(Theme.ACCENT);
        badge.setPadding(dp(6), dp(2), dp(6), dp(2));
        badge.setBackground(round(Theme.ACCENT_SOFT, dp(4)));
        meta.addView(badge);

        TextView time = new TextView(this);
        time.setText(ago(p.lastOpened));
        time.setTextSize(9.5f);
        time.setTextColor(Theme.TEXT_FAINT);
        LinearLayout.LayoutParams tmplp = new LinearLayout.LayoutParams(WC, WC);
        tmplp.leftMargin = dp(8);
        meta.addView(time, tmplp);

        col.addView(meta, mlp);
        card.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));

        ToolIcon chev = new ToolIcon(this, ToolIcon.CHEVRON, 10);
        chev.setColor(Theme.TEXT_FAINT);
        chev.setRotation(-90f);
        LinearLayout.LayoutParams chelp = new LinearLayout.LayoutParams(dp(20), dp(20));
        chelp.leftMargin = dp(4);
        card.addView(chev, chelp);
        return card;
    }

    private static String ago(long t) {
        if (t <= 0) return "未打开";
        long d = System.currentTimeMillis() - t;
        if (d < 60_000L) return "刚刚";
        if (d < 3_600_000L) return (d / 60_000L) + " 分钟前";
        if (d < 86_400_000L) return (d / 3_600_000L) + " 小时前";
        if (d < 2 * 86_400_000L) return "昨天";
        return new SimpleDateFormat("MM-dd", Locale.getDefault()).format(new Date(t));
    }

    private void updateStorageText() {
        if (Storage.hasAccess(this)) {
            storageText.setText("工作区  " + Storage.workspace().getAbsolutePath());
            storageText.setTextColor(Theme.TEXT_FAINT);
        } else {
            storageText.setText("未授权「所有文件访问权限」· 新项目先存在应用私有目录，点此授权");
            storageText.setTextColor(Theme.WARN);
        }
        if (verText != null) {
            verText.setText("v" + versionName() + " · "
                    + com.apkbuilder.studio.toolchain.ToolchainManager.jdkLabel(this) + " · "
                    + com.apkbuilder.studio.toolchain.ToolchainManager.gradleLabel(this)
                    + " · SDK 35 · 点此配置工具链");
        }
    }

    // ============================================================ 打开项目

    private void openProject(ProjectInfo p) {
        openDir(p.dir);
    }

    private void openDir(File dir) {
        ProjectStore.markOpened(this, dir);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra(MainActivity.EXTRA_PROJECT, dir.getAbsolutePath());
        startActivity(i);
    }

    private void showOpenDialog() {
        final File base = ProjectStore.defaultBase(this);
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setTextSize(13f);
        et.setTypeface(Typeface.MONOSPACE);
        et.setHint(base.getAbsolutePath() + "/MyApplication");
        et.setTextColor(Theme.TEXT);
        et.setHintTextColor(Theme.TEXT_FAINT);
        et.setPadding(dp(20), dp(8), dp(20), dp(8));

        new AlertDialog.Builder(this)
                .setTitle("打开项目")
                .setMessage("输入工程文件夹的路径（也可以只写相对 " + base.getName()
                        + " 的目录名），里面要有 settings.gradle")
                .setView(et)
                .setPositiveButton("打开", (d, w) -> {
                    String s = et.getText().toString().trim();
                    if (s.isEmpty()) return;
                    File dir = new File(s);
                    if (!dir.isAbsolute()) dir = new File(base, s);
                    if (!ProjectStore.isProject(dir)) {
                        toast("这里没有 settings.gradle，不是 Gradle 工程");
                        return;
                    }
                    openDir(dir);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ============================================================ 准备环境页

    private LinearLayout buildSetup() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER);
        outer.setBackgroundColor(Theme.BG);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(32), dp(10), dp(32), dp(10));

        TextView logo = new TextView(this);
        logo.setText(">_");
        logo.setTextSize(26f);
        logo.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        logo.setTextColor(0xFFFFFFFF);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(round(Theme.ACCENT, dp(18)));
        box.addView(logo, new LinearLayout.LayoutParams(dp(72), dp(72)));

        TextView title = new TextView(this);
        title.setText("APK Builder Studio");
        title.setTextSize(21f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.TEXT);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(WC, WC);
        tlp.topMargin = dp(22);
        box.addView(title, tlp);

        TextView subtitle = new TextView(this);
        subtitle.setText("正在准备构建环境…");
        subtitle.setTextSize(13f);
        subtitle.setTextColor(Theme.TEXT_DIM);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WC, WC);
        slp.topMargin = dp(8);
        box.addView(subtitle, slp);

        setupBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        setupBar.setMax(100);
        setupBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.ACCENT));
        setupBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme.SURFACE_2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(MP, dp(6));
        blp.topMargin = dp(30);
        box.addView(setupBar, blp);

        setupPct = new TextView(this);
        setupPct.setText("0%");
        setupPct.setTextSize(12f);
        setupPct.setTypeface(Typeface.MONOSPACE);
        setupPct.setTextColor(Theme.TEXT_DIM);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(WC, WC);
        plp.topMargin = dp(10);
        box.addView(setupPct, plp);

        setupStep = new TextView(this);
        setupStep.setText("检查工具链");
        setupStep.setTextSize(11.5f);
        setupStep.setTextColor(Theme.TEXT_DIM);
        setupStep.setSingleLine(true);
        setupStep.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(MP, WC);
        stlp.topMargin = dp(6);
        box.addView(setupStep, stlp);

        setupLog = new TextView(this);
        setupLog.setTextSize(9.5f);
        setupLog.setTypeface(Typeface.MONOSPACE);
        setupLog.setTextColor(Theme.TEXT_FAINT);
        setupLog.setGravity(Gravity.CENTER);
        setupLog.setMaxLines(3);
        setupLog.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams lglp = new LinearLayout.LayoutParams(MP, WC);
        lglp.topMargin = dp(18);
        box.addView(setupLog, lglp);

        setupErr = new TextView(this);
        setupErr.setTextSize(11f);
        setupErr.setTextColor(Theme.ERR);
        setupErr.setGravity(Gravity.CENTER);
        setupErr.setLineSpacing(dp(2), 1f);
        setupErr.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(MP, WC);
        elp.topMargin = dp(14);
        box.addView(setupErr, elp);

        setupRetry = new TextView(this);
        setupRetry.setText("重试");
        setupRetry.setTextSize(13f);
        setupRetry.setTypeface(Typeface.DEFAULT_BOLD);
        setupRetry.setTextColor(0xFFFFFFFF);
        setupRetry.setGravity(Gravity.CENTER);
        setupRetry.setBackground(stateBg(Theme.ACCENT, 0xFF2F63D9, dp(8), 0, 0));
        setupRetry.setPadding(dp(26), dp(10), dp(26), dp(10));
        setupRetry.setVisibility(View.GONE);
        setupRetry.setOnClickListener(v -> startSetup());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(WC, WC);
        rlp.topMargin = dp(16);
        box.addView(setupRetry, rlp);

        TextView hint = new TextView(this);
        hint.setText("首次启动需要解压约 350 MB 工具链，仅此一次\nJDK 17 · Gradle 8.11.1 · Android SDK · 离线 Maven 仓库");
        hint.setTextSize(10.5f);
        hint.setTextColor(Theme.TEXT_FAINT);
        hint.setGravity(Gravity.CENTER);
        hint.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(MP, WC);
        hlp.topMargin = dp(22);
        box.addView(hint, hlp);

        outer.addView(box, new LinearLayout.LayoutParams(MP, WC));
        return outer;
    }

    private void startSetup() {
        if (booting) return;
        booting = true;
        logs.clear();
        setupLog.setText("");
        setupErr.setVisibility(View.GONE);
        setupRetry.setVisibility(View.GONE);
        setupStep.setTextColor(Theme.TEXT_DIM);
        setupStep.setText("检查工具链");
        setupPct.setText("0%");
        setupBar.setProgress(0);
        content.setVisibility(View.GONE);
        setupView.setVisibility(View.VISIBLE);

        final Bootstrap bs = new Bootstrap(this);
        final Bootstrap.Progress prog = new Bootstrap.Progress() {
            @Override
            public void line(String text) {
                runOnUiThread(() -> appendLog(text));
            }

            @Override
            public void progress(int percent, String label) {
                runOnUiThread(() -> {
                    setupBar.setProgress(percent);
                    setupPct.setText(percent + "%");
                    if (label != null && !label.isEmpty()) setupStep.setText(label);
                });
            }
        };

        new Thread(() -> {
            final String err = bs.run(prog);
            runOnUiThread(() -> {
                booting = false;
                if (err != null) {
                    showSetupError(err);
                    return;
                }
                showList();
            });
        }, "bootstrap").start();
    }

    private void appendLog(String raw) {
        if (raw == null) return;
        String text = raw.replaceAll("\u001B\\[[;\\d]*m", "").trim();
        if (text.isEmpty()) return;
        if (logs.size() >= 3) logs.remove(0);
        logs.add(text);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < logs.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(logs.get(i));
        }
        setupLog.setText(sb.toString());
    }

    private void showSetupError(String err) {
        setupErr.setVisibility(View.VISIBLE);
        setupErr.setText("准备环境失败：" + err + "\n请清理存储空间后点「重试」。");
        setupStep.setText("准备失败");
        setupStep.setTextColor(Theme.ERR);
        setupRetry.setVisibility(View.VISIBLE);
    }

    private void showList() {
        ready = true;
        setupView.setVisibility(View.GONE);
        if (content.getVisibility() != View.VISIBLE) {
            content.setVisibility(View.VISIBLE);
            content.setAlpha(0f);
            content.animate().alpha(1f).setDuration(220).start();
        }
        refreshProjects();
        content.requestApplyInsets();
    }

    // ============================================================ 存储权限

    private void onStorageClick() {
        if (Storage.hasAccess(this)) {
            toast("已授权，工作区 " + Storage.workspace().getAbsolutePath());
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

    private void onStorageGranted() {
        toast("存储权限已授权");
        if (ready) {
            new Thread(() -> {
                try {
                    new Bootstrap(this).ensureWorkspace();
                } catch (Exception ignored) {
                }
                runOnUiThread(this::refreshProjects);
            }, "workspace").start();
        }
    }

    // ============================================================ 杂项

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public void onBackPressed() {
        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) {
            super.onBackPressed();
            return;
        }
        lastBack = now;
        toast("再按一次退出");
    }

    @SuppressWarnings("deprecation")
    private static void applyInsets(View v) {
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets in = insets.getInsets(WindowInsets.Type.systemBars());
                top = in.top;
                bottom = in.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(view.getPaddingLeft(), top, view.getPaddingRight(), bottom);
            return insets;
        });
    }

    private GradientDrawable round(int fill, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        return d;
    }

    private StateListDrawable stateBg(int fill, int pressed, int radiusPx, int strokePx, int strokeColor) {
        StateListDrawable d = new StateListDrawable();
        GradientDrawable p = new GradientDrawable();
        p.setColor(pressed);
        p.setCornerRadius(radiusPx);
        if (strokePx > 0) p.setStroke(strokePx, strokeColor);
        d.addState(new int[]{android.R.attr.state_pressed}, p);

        GradientDrawable n = new GradientDrawable();
        n.setColor(fill);
        n.setCornerRadius(radiusPx);
        if (strokePx > 0) n.setStroke(strokePx, strokeColor);
        d.addState(new int[]{}, n);
        return d;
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
}
