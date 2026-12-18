package com.apkbuilder.studio;

import android.app.Activity;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.apkbuilder.studio.toolchain.ToolchainManager;
import com.apkbuilder.studio.ui.Theme;
import com.apkbuilder.studio.ui.ToolIcon;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * 工具链设置：看当前用的 JDK / Gradle，也可以下载别的版本切换。
 *
 * 默认内置 JDK 17 + Gradle 8.11.1；这里允许：
 *   - JDK：从 Termux 镜像源（默认清华 TUNA，可改）按包名 openjdk-<版本> 下载 aarch64 deb，
 *     或者填一个自定义 URL（deb 或 zip）；
 *   - Gradle：填版本号从镜像下 gradle-<版本>-bin.zip，或者填自定义 URL。
 * 下载解压在后台线程做，进度条实时更新；切换后写 SharedPreferences，
 * 回到编辑器时 MainActivity 发现 generation 变了会自动重跑 Bootstrap 并重启会话。
 */
public final class ToolchainActivity extends Activity {

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private TextView curJdk;
    private TextView curGradle;
    private LinearLayout installedBox;
    private ProgressBar taskBar;
    private TextView taskText;

    private EditText jdkVer;
    private EditText jdkMirror;
    private EditText jdkUrl;
    private EditText gradleVer;
    private EditText gradleUrl;
    private TextView jdkBtn;
    private TextView gradleBtn;

    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);

        root.addView(buildTopBar(), lp(MP, dp(52)));
        root.addView(divider(), lp(MP, 1));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(16), dp(18), dp(28));

        /* ---- 当前使用 ---- */
        content.addView(sectionRow("当前使用", null));
        LinearLayout cur = card();
        curJdk = valueLine();
        curGradle = valueLine();
        cur.addView(curJdk);
        cur.addView(curGradle);
        content.addView(cur, lp(MP, WC));

        /* ---- 任务进度 ---- */
        LinearLayout task = card();
        taskText = new TextView(this);
        taskText.setText("空闲");
        taskText.setTextSize(11.5f);
        taskText.setTextColor(Theme.TEXT_DIM);
        task.addView(taskText, lp(MP, WC));
        taskBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        taskBar.setMax(1000);
        taskBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.ACCENT));
        taskBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme.SURFACE_2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(MP, dp(6));
        blp.topMargin = dp(10);
        task.addView(taskBar, blp);
        LinearLayout.LayoutParams tasklp = new LinearLayout.LayoutParams(MP, WC);
        tasklp.topMargin = dp(10);
        content.addView(task, tasklp);

        /* ---- JDK ---- */
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MP, WC);
        slp.topMargin = dp(20);
        content.addView(sectionRow("Java（JDK）", null), slp);

        LinearLayout jdkCard = card();
        jdkCard.addView(note("默认从 Termux 镜像源下载 openjdk-<版本> 的 aarch64 deb（可用 17 / 21 / 25）。"
                + "填了自定义 URL 就跳过镜像源，支持 .deb 或 JDK .zip。"));
        jdkCard.addView(fieldLabel("JDK 版本（主版本号）", true));
        jdkVer = input("21", false);
        jdkVer.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        jdkCard.addView(jdkVer, lp(MP, WC));
        jdkCard.addView(fieldLabel("Termux 镜像源", true));
        jdkMirror = input(ToolchainManager.DEFAULT_TERMUX_MIRROR, true);
        jdkCard.addView(jdkMirror, lp(MP, WC));
        jdkCard.addView(note("官方源： " + ToolchainManager.OFFICIAL_TERMUX_MIRROR));
        jdkCard.addView(fieldLabel("自定义 URL（可选）", true));
        jdkUrl = input("", true);
        jdkUrl.setHint("留空 = 走上面的镜像源");
        jdkCard.addView(jdkUrl, lp(MP, WC));
        jdkBtn = actionButton("下载并切换 JDK", v -> startJdk());
        LinearLayout.LayoutParams btnlp = new LinearLayout.LayoutParams(WC, dp(42));
        btnlp.topMargin = dp(14);
        jdkCard.addView(jdkBtn, btnlp);
        LinearLayout.LayoutParams jclp = new LinearLayout.LayoutParams(MP, WC);
        jclp.topMargin = dp(10);
        content.addView(jdkCard, jclp);

        /* ---- Gradle ---- */
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(MP, WC);
        slp2.topMargin = dp(20);
        content.addView(sectionRow("Gradle", null), slp2);

        LinearLayout gCard = card();
        gCard.addView(note("默认从腾讯云 Gradle 镜像下载 gradle-<版本>-bin.zip；"
                + "官方地址是 " + String.format(Locale.US, ToolchainManager.OFFICIAL_GRADLE_URL, "<版本>")
                + "，也可以在下面填自定义 URL。"));
        gCard.addView(fieldLabel("Gradle 版本", true));
        gradleVer = input("8.14.3", false);
        gCard.addView(gradleVer, lp(MP, WC));
        gCard.addView(fieldLabel("自定义 URL（可选）", true));
        gradleUrl = input("", true);
        gradleUrl.setHint("留空 = gradle-<版本>-bin.zip（镜像）");
        gCard.addView(gradleUrl, lp(MP, WC));
        gradleBtn = actionButton("下载并切换 Gradle", v -> startGradle());
        LinearLayout.LayoutParams btnlp2 = new LinearLayout.LayoutParams(WC, dp(42));
        btnlp2.topMargin = dp(14);
        gCard.addView(gradleBtn, btnlp2);
        LinearLayout.LayoutParams gclp = new LinearLayout.LayoutParams(MP, WC);
        gclp.topMargin = dp(10);
        content.addView(gCard, gclp);

        /* ---- 已安装 / 切换 ---- */
        LinearLayout.LayoutParams slp3 = new LinearLayout.LayoutParams(MP, WC);
        slp3.topMargin = dp(20);
        content.addView(sectionRow("已安装（点一行切换）", null), slp3);
        installedBox = new LinearLayout(this);
        installedBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(installedBox, lp(MP, WC));

        content.addView(note("切换后回到编辑器会自动重启终端会话。Gradle 9 与 AGP 8.7.2 不兼容，建议用 8.x；JDK 21 最稳。"), lp(MP, WC));

        sv.addView(content, new FrameLayout.LayoutParams(MP, WC));
        root.addView(sv, new LinearLayout.LayoutParams(MP, 0, 1f));
        setContentView(root);
        applyInsets(root);
        refresh();
    }

    // ============================================================ 动作

    private void startJdk() {
        if (busy) return;
        hideIme();
        final String ver = jdkVer.getText().toString().trim();
        final String mirror = jdkMirror.getText().toString().trim();
        final String url = jdkUrl.getText().toString().trim();
        runTask("准备下载 JDK…", () -> ToolchainManager.installJdk(getApplicationContext(), ver, mirror, url,
                (done, total, label) -> runOnUiThread(() -> showProgress(done, total, label))));
    }

    private void startGradle() {
        if (busy) return;
        hideIme();
        final String ver = gradleVer.getText().toString().trim();
        final String url = gradleUrl.getText().toString().trim();
        runTask("准备下载 Gradle…", () -> ToolchainManager.installGradle(getApplicationContext(), ver, url,
                (done, total, label) -> runOnUiThread(() -> showProgress(done, total, label))));
    }

    private interface Task {
        void run() throws Exception;
    }

    private void runTask(String initial, Task task) {
        busy = true;
        updateButtons();
        taskBar.setIndeterminate(true);
        taskBar.setProgress(0);
        taskText.setTextColor(Theme.TEXT_DIM);
        taskText.setText(initial);
        new Thread(() -> {
            try {
                task.run();
                runOnUiThread(() -> {
                    busy = false;
                    updateButtons();
                    taskBar.setIndeterminate(false);
                    taskBar.setProgress(1000);
                    taskText.setTextColor(Theme.OK_BRIGHT);
                    taskText.setText("完成，已切换。回到编辑器会自动重启会话。");
                    refresh();
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    busy = false;
                    updateButtons();
                    taskBar.setIndeterminate(false);
                    taskBar.setProgress(0);
                    taskText.setTextColor(Theme.ERR);
                    taskText.setText("失败：" + e.getMessage());
                    toast("失败：" + e.getMessage());
                });
            }
        }, "toolchain").start();
    }

    private void showProgress(long done, long total, String label) {
        if (label != null) taskText.setText(label);
        if (total > 0) {
            taskBar.setIndeterminate(false);
            taskBar.setProgress((int) Math.min(1000, done * 1000 / total));
            taskText.setText(String.format(Locale.US, "%s  %.1f / %.1f MB",
                    label == null ? "" : label, done / 1048576.0, total / 1048576.0));
        } else {
            taskBar.setIndeterminate(true);
            taskText.setText(label == null ? "处理中…" : label);
        }
    }

    private void updateButtons() {
        float a = busy ? 0.5f : 1f;
        jdkBtn.setAlpha(a);
        gradleBtn.setAlpha(a);
    }

    private void refresh() {
        curJdk.setText("JDK    " + ToolchainManager.jdkLabel(this)
                + "\n       " + ToolchainManager.jdkDir(this).getAbsolutePath());
        curGradle.setText("Gradle  " + ToolchainManager.gradleLabel(this)
                + "\n       " + ToolchainManager.gradleHome(this).getAbsolutePath());

        installedBox.removeAllViews();
        File curJ = ToolchainManager.jdkDir(this);
        File curG = ToolchainManager.gradleHome(this);

        addRow("JDK 17（内置）", ToolchainManager.embeddedJdk(this), curJ, true, () -> {
            ToolchainManager.useEmbeddedJdk(getApplicationContext());
            refresh();
            toast("已切回内置 JDK 17");
        });
        List<File> jdks = ToolchainManager.installedJdks(this);
        for (File f : jdks) {
            addRow("JDK " + f.getName().substring("jdk-".length()) + "（Termux）", f, curJ, false, () -> {
                ToolchainManager.setJdk(getApplicationContext(), f,
                        "JDK " + f.getName().substring("jdk-".length()) + "（Termux）");
                refresh();
                toast("已切换到 " + f.getName());
            });
        }
        addRow("Gradle 8.11.1（内置）", ToolchainManager.embeddedGradle(this), curG, true, () -> {
            ToolchainManager.useEmbeddedGradle(getApplicationContext());
            refresh();
            toast("已切回内置 Gradle 8.11.1");
        });
        List<File> grads = ToolchainManager.installedGradles(this);
        for (File f : grads) {
            addRow("Gradle " + f.getName().substring("gradle-".length()), f, curG, false, () -> {
                ToolchainManager.setGradle(getApplicationContext(), f,
                        "Gradle " + f.getName().substring("gradle-".length()));
                refresh();
                toast("已切换到 " + f.getName());
            });
        }
    }

    private void addRow(String title, File dir, File current, boolean embedded, Runnable onUse) {
        boolean active = dir.getAbsolutePath().equals(current.getAbsolutePath());
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(12), dp(11));
        row.setBackground(round(active ? Theme.ACCENT_SOFT : Theme.SURFACE, dp(10), dp(1),
                active ? Theme.ACCENT : Theme.LINE_SOFT));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(13f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Theme.TEXT);
        col.addView(t, lp(MP, WC));
        TextView p = new TextView(this);
        p.setText(dir.getAbsolutePath());
        p.setTextSize(9.5f);
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextColor(Theme.TEXT_FAINT);
        p.setSingleLine(true);
        p.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(p, lp(MP, WC));
        row.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));

        TextView tag = new TextView(this);
        tag.setText(active ? "使用中" : "切换");
        tag.setTextSize(11.5f);
        tag.setTypeface(Typeface.DEFAULT_BOLD);
        tag.setTextColor(active ? Theme.ACCENT : Theme.TEXT_DIM);
        tag.setPadding(dp(8), dp(4), dp(2), dp(4));
        row.addView(tag);

        if (!active) row.setOnClickListener(v -> onUse.run());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MP, WC);
        rlp.bottomMargin = dp(8);
        installedBox.addView(row, rlp);
    }

    // ============================================================ 界面小件

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(4), 0, dp(16), 0);

        FrameLayout back = new FrameLayout(this);
        back.setContentDescription("返回");
        back.setOnClickListener(v -> finish());
        ToolIcon ic = new ToolIcon(this, ToolIcon.BACK, 14);
        ic.setColor(Theme.TEXT_DIM);
        back.addView(ic, new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        bar.addView(back, lp(dp(44), dp(44)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(4), 0, 0, 0);
        TextView t1 = new TextView(this);
        t1.setText("工具链");
        t1.setTextSize(16f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(Theme.TEXT);
        titles.addView(t1);
        TextView t2 = new TextView(this);
        t2.setText("自定义 JDK / Gradle 版本");
        t2.setTextSize(10.5f);
        t2.setTextColor(Theme.TEXT_DIM);
        titles.addView(t2);
        bar.addView(titles, new LinearLayout.LayoutParams(0, WC, 1f));
        return bar;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        c.setBackground(round(Theme.SURFACE, dp(12), dp(1), Theme.LINE_SOFT));
        return c;
    }

    private TextView valueLine() {
        TextView t = new TextView(this);
        t.setTextSize(12f);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextColor(Theme.TEXT);
        t.setLineSpacing(dp(2), 1f);
        t.setPadding(0, dp(3), 0, dp(3));
        return t;
    }

    private TextView note(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(10.5f);
        t.setTextColor(Theme.TEXT_FAINT);
        t.setLineSpacing(dp(3), 1f);
        t.setPadding(0, dp(2), 0, dp(4));
        return t;
    }

    private TextView fieldLabel(String s, boolean top) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(10.5f);
        t.setTextColor(Theme.TEXT_DIM);
        if (top) t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private EditText input(String text, boolean mono) {
        EditText e = new EditText(this);
        e.setText(text);
        e.setTextSize(mono ? 11.5f : 13.5f);
        if (mono) e.setTypeface(Typeface.MONOSPACE);
        e.setSingleLine(true);
        e.setTextColor(Theme.TEXT);
        e.setHintTextColor(Theme.TEXT_FAINT);
        e.setPadding(0, dp(6), 0, dp(6));
        return e;
    }

    private TextView actionButton(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(13f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xFFFFFFFF);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(18), dp(9), dp(18), dp(9));
        b.setBackground(round(Theme.ACCENT, dp(8)));
        b.setOnClickListener(l);
        return b;
    }

    private View sectionRow(String label, TextView right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(2), 0, dp(8));
        View bar = new View(this);
        bar.setBackground(round(Theme.ACCENT, dp(2)));
        row.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(13)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Theme.TEXT);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(WC, WC);
        tlp.leftMargin = dp(7);
        row.addView(t, tlp);
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        if (right != null) row.addView(right);
        return row;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Theme.LINE);
        return v;
    }

    private GradientDrawable round(int fill, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        return d;
    }

    private GradientDrawable round(int fill, int radiusPx, int strokePx, int strokeColor) {
        GradientDrawable d = round(fill, radiusPx);
        d.setStroke(strokePx, strokeColor);
        return d;
    }

    private void hideIme() {
        android.view.inputmethod.InputMethodManager im =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
    }

    @SuppressWarnings("deprecation")
    private static void applyInsets(View v) {
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom;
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
