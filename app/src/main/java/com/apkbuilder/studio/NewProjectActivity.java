package com.apkbuilder.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.apkbuilder.studio.project.ProjectGenerator;
import com.apkbuilder.studio.project.ProjectInfo;
import com.apkbuilder.studio.project.ProjectStore;
import com.apkbuilder.studio.project.Templates;
import com.apkbuilder.studio.ui.ColorSwatchView;
import com.apkbuilder.studio.ui.ProjectPreviewView;
import com.apkbuilder.studio.ui.Theme;
import com.apkbuilder.studio.ui.ToolIcon;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 新建项目向导，照 Android Studio 的 New Project 窗口做：
 *
 * 1. 选项目类型（空活动 / 计数器 / 登录页 / 空白工程），每张卡片带模板示意图；
 * 2. 填项目名、包名，保存位置自动跟着名字走；
 * 3. 选主题色（16 色色板），右侧预览实时变色；
 * 4. 点「创建」在后台生成完整工程，成功后直接进编辑器。
 */
public final class NewProjectActivity extends Activity {

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private EditText nameEt;
    private EditText pkgEt;
    private TextView pathText;
    private TextView colorLabel;
    private TextView authLink;
    private TextView previewTitle;
    private TextView previewDesc;
    private TextView createBtn;
    private ProjectPreviewView preview;

    private final List<TemplateHolder> holders = new ArrayList<>();
    private final List<ColorSwatchView> swatches = new ArrayList<>();

    private String templateId = "empty";
    private String lang = "java";
    private int color = Templates.COLORS[0];
    private TextView javaChip;
    private TextView kotlinChip;
    private TextView langNote;
    private boolean pkgEdited;
    private boolean syncingPkg;
    private boolean creating;
    private boolean pendingStorage;
    private File base;

    private static final class TemplateHolder {
        String id;
        LinearLayout card;
        View check;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);
        base = ProjectStore.defaultBase(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);

        root.addView(buildTopBar(), lp(MP, dp(52)));
        root.addView(divider(Theme.LINE), lp(MP, 1));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(16), dp(18), dp(26));

        /* ---- 项目类型 ---- */
        content.addView(sectionRow("项目类型", null));
        LinearLayout templateBox = new LinearLayout(this);
        templateBox.setOrientation(LinearLayout.VERTICAL);
        for (Templates.Template t : Templates.ALL) {
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(MP, WC);
            clp.bottomMargin = dp(8);
            templateBox.addView(templateCard(t), clp);
        }
        content.addView(templateBox, lp(MP, WC));

        /* ---- 项目配置 ---- */
        View sec2 = sectionRow("项目配置", null);
        LinearLayout.LayoutParams sec2lp = new LinearLayout.LayoutParams(MP, WC);
        sec2lp.topMargin = dp(18);
        content.addView(sec2, sec2lp);

        LinearLayout config = new LinearLayout(this);
        config.setOrientation(LinearLayout.VERTICAL);
        config.setPadding(dp(14), dp(12), dp(14), dp(14));
        config.setBackground(round(Theme.SURFACE, dp(12), dp(1), Theme.LINE_SOFT));

        config.addView(fieldLabel("项目名称"));
        nameEt = new EditText(this);
        nameEt.setText("My Application");
        nameEt.setHint("My Application");
        nameEt.setSingleLine(true);
        nameEt.setTextSize(14.5f);
        nameEt.setTextColor(Theme.TEXT);
        nameEt.setHintTextColor(Theme.TEXT_FAINT);
        nameEt.setPadding(0, dp(6), 0, dp(6));
        config.addView(nameEt, lp(MP, WC));

        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(MP, WC);
        flp.topMargin = dp(12);
        config.addView(fieldLabel("包名（applicationId）"), flp);

        pkgEt = new EditText(this);
        pkgEt.setHint("com.example.myapp");
        pkgEt.setSingleLine(true);
        pkgEt.setTypeface(Typeface.MONOSPACE);
        pkgEt.setTextSize(13f);
        pkgEt.setTextColor(Theme.TEXT);
        pkgEt.setHintTextColor(Theme.TEXT_FAINT);
        pkgEt.setPadding(0, dp(6), 0, dp(6));
        config.addView(pkgEt, lp(MP, WC));

        LinearLayout.LayoutParams flp2 = new LinearLayout.LayoutParams(MP, WC);
        flp2.topMargin = dp(12);
        config.addView(fieldLabel("保存位置"), flp2);

        LinearLayout pathRow = new LinearLayout(this);
        pathRow.setOrientation(LinearLayout.HORIZONTAL);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);
        pathText = new TextView(this);
        pathText.setTextSize(10.5f);
        pathText.setTypeface(Typeface.MONOSPACE);
        pathText.setTextColor(Theme.TEXT_DIM);
        pathText.setSingleLine(true);
        pathText.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pathRow.addView(pathText, new LinearLayout.LayoutParams(0, WC, 1f));

        authLink = new TextView(this);
        authLink.setText("授权存储");
        authLink.setTextSize(11f);
        authLink.setTextColor(Theme.ACCENT);
        authLink.setPadding(dp(10), dp(4), 0, dp(4));
        authLink.setOnClickListener(v -> askStorage());
        pathRow.addView(authLink);

        config.addView(pathRow, lp(MP, WC));
        content.addView(config, lp(MP, WC));

        /* ---- 语言 ---- */
        View sec3 = sectionRow("开发语言", null);
        LinearLayout.LayoutParams sec3lp = new LinearLayout.LayoutParams(MP, WC);
        sec3lp.topMargin = dp(18);
        content.addView(sec3, sec3lp);

        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        langRow.setGravity(Gravity.CENTER_VERTICAL);
        javaChip = langChip("Java", v -> selectLang("java"));
        langRow.addView(javaChip);
        LinearLayout.LayoutParams kclp = new LinearLayout.LayoutParams(WC, WC);
        kclp.leftMargin = dp(8);
        kotlinChip = langChip("Kotlin", v -> selectLang("kotlin"));
        langRow.addView(kotlinChip, kclp);

        langNote = new TextView(this);
        langNote.setTextSize(10.5f);
        langNote.setTextColor(Theme.TEXT_FAINT);
        langNote.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, WC, 1f);
        nlp.leftMargin = dp(10);
        langRow.addView(langNote, nlp);
        content.addView(langRow, lp(MP, WC));
        updateLangChips();

        /* ---- 主题色 ---- */
        colorLabel = new TextView(this);
        colorLabel.setTextSize(11f);
        colorLabel.setTypeface(Typeface.MONOSPACE);
        colorLabel.setTextColor(Theme.TEXT_DIM);
        View sec4 = sectionRow("主题色", colorLabel);
        LinearLayout.LayoutParams sec4lp = new LinearLayout.LayoutParams(MP, WC);
        sec4lp.topMargin = dp(18);
        content.addView(sec4, sec4lp);

        LinearLayout swatchBox = new LinearLayout(this);
        swatchBox.setOrientation(LinearLayout.VERTICAL);
        for (int row = 0; row * 8 < Templates.COLORS.length; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = row * 8; i < Math.min(row * 8 + 8, Templates.COLORS.length); i++) {
                final int c = Templates.COLORS[i];
                ColorSwatchView sw = new ColorSwatchView(this, c);
                sw.setSelected(c == color);
                swatches.add(sw);
                FrameLayout cell = new FrameLayout(this);
                cell.addView(sw, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
                cell.setClickable(true);
                cell.setOnClickListener(v -> selectColor(c));
                r.addView(cell, new LinearLayout.LayoutParams(0, dp(40), 1f));
            }
            swatchBox.addView(r, lp(MP, WC));
        }
        content.addView(swatchBox, lp(MP, WC));

        /* ---- 预览 ---- */
        View sec5 = sectionRow("预览", null);
        LinearLayout.LayoutParams sec5lp = new LinearLayout.LayoutParams(MP, WC);
        sec5lp.topMargin = dp(14);
        content.addView(sec5, sec5lp);

        LinearLayout previewCard = new LinearLayout(this);
        previewCard.setOrientation(LinearLayout.HORIZONTAL);
        previewCard.setGravity(Gravity.CENTER_VERTICAL);
        previewCard.setPadding(dp(16), dp(16), dp(14), dp(16));
        previewCard.setBackground(round(Theme.SURFACE, dp(12), dp(1), Theme.LINE_SOFT));

        preview = new ProjectPreviewView(this);
        preview.set(templateId, color);
        LinearLayout.LayoutParams pvlp = new LinearLayout.LayoutParams(dp(112), dp(150));
        pvlp.rightMargin = dp(16);
        previewCard.addView(preview, pvlp);

        LinearLayout pcol = new LinearLayout(this);
        pcol.setOrientation(LinearLayout.VERTICAL);
        previewTitle = new TextView(this);
        previewTitle.setTextSize(15f);
        previewTitle.setTypeface(Typeface.DEFAULT_BOLD);
        previewTitle.setTextColor(Theme.TEXT);
        pcol.addView(previewTitle, lp(MP, WC));

        previewDesc = new TextView(this);
        previewDesc.setTextSize(11f);
        previewDesc.setTextColor(Theme.TEXT_DIM);
        previewDesc.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams pdlp = new LinearLayout.LayoutParams(MP, WC);
        pdlp.topMargin = dp(8);
        pcol.addView(previewDesc, pdlp);
        previewCard.addView(pcol, new LinearLayout.LayoutParams(0, WC, 1f));

        content.addView(previewCard, lp(MP, WC));

        sv.addView(content, new FrameLayout.LayoutParams(MP, WC));
        root.addView(sv, new LinearLayout.LayoutParams(MP, 0, 1f));

        root.addView(divider(Theme.LINE), lp(MP, 1));
        root.addView(buildBottomBar(), lp(MP, WC));
        setContentView(root);
        applyInsets(root);

        /* ---- 输入联动 ---- */
        nameEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!pkgEdited) {
                    syncingPkg = true;
                    pkgEt.setText(ProjectGenerator.suggestPackage(s.toString().trim()));
                    syncingPkg = false;
                }
                updatePreview();
            }
        });
        pkgEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!syncingPkg) pkgEdited = true;
                updatePreview();
            }
        });

        /* 初始包名由名字推出来（用户没改过包名时跟着名字走） */
        syncingPkg = true;
        pkgEt.setText(ProjectGenerator.suggestPackage(nameEt.getText().toString().trim()));
        syncingPkg = false;
        pkgEdited = false;

        updateTemplates();
        updatePreview();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingStorage && Storage.hasAccess(this)) {
            pendingStorage = false;
            base = ProjectStore.defaultBase(this);
            toast("存储权限已授权，项目会保存到 " + base.getAbsolutePath());
            updatePreview();
        }
    }

    // ============================================================ 顶部 / 底部

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(4), 0, dp(16), 0);

        FrameLayout close = new FrameLayout(this);
        close.setContentDescription("取消");
        close.setBackground(pressBg(0));
        ToolIcon x = new ToolIcon(this, ToolIcon.CLOSE, 14);
        x.setColor(Theme.TEXT_DIM);
        close.addView(x, new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        close.setOnClickListener(v -> finish());
        bar.addView(close, lp(dp(44), dp(44)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(4), 0, 0, 0);
        TextView t1 = new TextView(this);
        t1.setText("新建项目");
        t1.setTextSize(16f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(Theme.TEXT);
        titles.addView(t1);
        TextView t2 = new TextView(this);
        t2.setText("选择项目类型和主题色");
        t2.setTextSize(10.5f);
        t2.setTextColor(Theme.TEXT_DIM);
        titles.addView(t2);
        bar.addView(titles, new LinearLayout.LayoutParams(0, WC, 1f));
        return bar;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(13f);
        cancel.setTextColor(Theme.TEXT_DIM);
        cancel.setPadding(dp(12), dp(10), dp(12), dp(10));
        cancel.setBackground(pressBg(dp(8)));
        cancel.setOnClickListener(v -> finish());
        bar.addView(cancel);

        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        createBtn = new TextView(this);
        createBtn.setText("创建");
        createBtn.setTextSize(13.5f);
        createBtn.setTypeface(Typeface.DEFAULT_BOLD);
        createBtn.setTextColor(0xFFFFFFFF);
        createBtn.setGravity(Gravity.CENTER);
        createBtn.setPadding(dp(30), dp(10), dp(30), dp(10));
        createBtn.setBackground(stateBg(Theme.ACCENT, 0xFF2F63D9, dp(8), 0, 0));
        createBtn.setOnClickListener(v -> create());
        bar.addView(createBtn, lp(WC, dp(42)));
        return bar;
    }

    // ============================================================ 模板卡片

    private View templateCard(Templates.Template t) {
        final TemplateHolder h = new TemplateHolder();
        h.id = t.id;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(10), dp(10), dp(12), dp(10));
        card.setClickable(true);
        card.setOnClickListener(v -> selectTemplate(t.id));

        ProjectPreviewView pv = new ProjectPreviewView(this);
        pv.set(t.id, color);
        LinearLayout.LayoutParams pvlp = new LinearLayout.LayoutParams(dp(36), dp(48));
        pvlp.rightMargin = dp(12);
        card.addView(pv, pvlp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(t.title);
        title.setTextSize(13.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.TEXT);
        col.addView(title, lp(MP, WC));
        TextView desc = new TextView(this);
        desc.setText(t.desc);
        desc.setTextSize(10.5f);
        desc.setTextColor(Theme.TEXT_DIM);
        desc.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(MP, WC);
        dlp.topMargin = dp(2);
        col.addView(desc, dlp);
        card.addView(col, new LinearLayout.LayoutParams(0, WC, 1f));

        /* 右侧单选圈：未选中是细描边空心圆，选中后出现蓝色对勾 */
        FrameLayout radio = new FrameLayout(this);
        View ring = new View(this);
        GradientDrawable rd = new GradientDrawable();
        rd.setShape(GradientDrawable.OVAL);
        rd.setColor(0x00000000);
        rd.setStroke(dp(1), Theme.TEXT_FAINT);
        ring.setBackground(rd);
        radio.addView(ring, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));

        ToolIcon check = new ToolIcon(this, ToolIcon.CHECK, 11);
        check.setColor(Theme.ACCENT);
        check.setVisibility(View.INVISIBLE);
        radio.addView(check, new FrameLayout.LayoutParams(dp(11), dp(11), Gravity.CENTER));

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(24), dp(24));
        rlp.leftMargin = dp(6);
        card.addView(radio, rlp);

        h.card = card;
        h.check = check;
        holders.add(h);
        return card;
    }

    private void selectTemplate(String id) {
        if (id.equals(templateId)) return;
        templateId = id;
        updateTemplates();
        updatePreview();
    }

    private void updateTemplates() {
        for (TemplateHolder h : holders) {
            boolean on = h.id.equals(templateId);
            h.card.setBackground(on
                    ? round(Theme.ACCENT_SOFT, dp(10), dp(1), Theme.ACCENT)
                    : stateBg(Theme.SURFACE, Theme.SURFACE_2, dp(10), dp(1), Theme.LINE_SOFT));
            h.check.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }
    }

    // ============================================================ 开发语言

    private TextView langChip(String label, View.OnClickListener l) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(12.5f);
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setPadding(dp(16), dp(7), dp(16), dp(7));
        chip.setOnClickListener(l);
        return chip;
    }

    private void selectLang(String id) {
        if (id.equals(lang)) return;
        lang = id;
        updateLangChips();
        updatePreview();
    }

    private void updateLangChips() {
        boolean isKt = "kotlin".equals(lang);
        javaChip.setTextColor(isKt ? Theme.TEXT_DIM : Theme.ACCENT);
        javaChip.setBackground(isKt
                ? round(Theme.SURFACE, dp(16), dp(1), Theme.LINE_SOFT)
                : round(Theme.ACCENT_SOFT, dp(16), dp(1), Theme.ACCENT));
        kotlinChip.setTextColor(isKt ? Theme.ACCENT : Theme.TEXT_DIM);
        kotlinChip.setBackground(isKt
                ? round(Theme.ACCENT_SOFT, dp(16), dp(1), Theme.ACCENT)
                : round(Theme.SURFACE, dp(16), dp(1), Theme.LINE_SOFT));
        langNote.setText(isKt
                ? "生成 MainActivity.kt，启用 Kotlin 2.0.21 插件（离线仓库已内置）"
                : "生成 MainActivity.java；也可以切到 Kotlin，模板会换成 .kt 写法");
    }

    // ============================================================ 主题色 / 预览

    private void selectColor(int c) {
        color = c;
        for (int i = 0; i < swatches.size(); i++) {
            swatches.get(i).setSelected(Templates.COLORS[i] == c);
        }
        /* 模板卡片上的小预览也跟着换色，右边大预览更直观 */
        for (int i = 0; i < holders.size(); i++) {
            View card = holders.get(i).card;
            View first = ((ViewGroup) card).getChildAt(0);
            if (first instanceof ProjectPreviewView) {
                ((ProjectPreviewView) first).set(holders.get(i).id, c);
            }
        }
        updatePreview();
    }

    private void updatePreview() {
        String name = nameEt.getText().toString().trim();
        String pkg = pkgEt.getText().toString().trim();
        Templates.Template t = Templates.get(templateId);

        preview.set(templateId, color);
        previewTitle.setText(t.title);
        previewDesc.setText(t.desc + "\n\n"
                + "语言  " + ("kotlin".equals(lang) ? "Kotlin" : "Java") + "\n"
                + "包名  " + (pkg.isEmpty() ? "—" : pkg) + "\n"
                + "主题  " + Templates.colorName(color) + " " + Templates.hex(color));
        colorLabel.setText(Templates.colorName(color) + " " + Templates.hex(color));

        pathText.setText(base.getAbsolutePath() + "/" + (name.isEmpty() ? "…" : name));
        authLink.setVisibility(Storage.hasAccess(this) ? View.GONE : View.VISIBLE);
        updateCreateButton();
    }

    private void updateCreateButton() {
        if (createBtn == null) return;
        boolean ok = ProjectGenerator.isValidName(nameEt.getText().toString().trim())
                && ProjectGenerator.isValidPackage(pkgEt.getText().toString().trim());
        createBtn.setAlpha(creating ? 0.6f : (ok ? 1f : 0.5f));
        if (!creating) createBtn.setText("创建");
    }

    // ============================================================ 创建

    private void create() {
        if (creating) return;
        hideIme();
        String name = nameEt.getText().toString().trim();
        String pkg = pkgEt.getText().toString().trim();
        if (!ProjectGenerator.isValidName(name)) {
            toast("项目名不合法：不能为空，也不能含 / \\ : * ? \" < > |");
            return;
        }
        if (!ProjectGenerator.isValidPackage(pkg)) {
            toast("包名不合法，例：com.example.myapp（至少两段，字母开头）");
            return;
        }

        final File b = base;
        final File dir = new File(b, name);
        if (dir.exists()) {
            String[] kids = dir.list();
            if (kids != null && kids.length > 0) {
                toast("已存在同名项目「" + name + "」，换个名字");
                return;
            }
        }

        creating = true;
        createBtn.setText("正在创建…");
        updateCreateButton();

        final ProjectGenerator.Spec spec = new ProjectGenerator.Spec();
        spec.name = name;
        spec.pkg = pkg;
        spec.template = templateId;
        spec.lang = lang;
        spec.color = color;

        new Thread(() -> {
            try {
                final ProjectInfo info = ProjectStore.create(this, b, spec);
                runOnUiThread(() -> {
                    creating = false;
                    toast("已创建 " + info.name);
                    Intent i = new Intent(this, MainActivity.class);
                    i.putExtra(MainActivity.EXTRA_PROJECT, info.dir.getAbsolutePath());
                    startActivity(i);
                    finish();
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    creating = false;
                    createBtn.setText("创建");
                    updateCreateButton();
                    toast("创建失败：" + e.getMessage());
                });
            }
        }, "new-project").start();
    }

    // ============================================================ 存储权限

    private void askStorage() {
        if (Storage.hasAccess(this)) {
            updatePreview();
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

    // ============================================================ 小工具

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

    private TextView fieldLabel(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(10.5f);
        t.setTextColor(Theme.TEXT_DIM);
        return t;
    }

    /**
     * 分隔线 View 必须带固定高度（1px）。
     * 注意：竖直 LinearLayout 给「没有自己 onMeasure 的 View」的默认规格是 AT_MOST + WRAP_CONTENT，
     * 而 View.getDefaultSize() 对 AT_MOST 会直接取满整个可用高度 —— 不写高度的话，
     * 一条分隔线会把 ScrollView 挤成 0 高、底部栏顶出屏幕（真机踩过）。
     */
    private View divider(int color) {
        View v = new View(this);
        v.setBackgroundColor(color);
        return v;
    }

    private void hideIme() {
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
    }

    private StateListDrawable pressBg(int radiusPx) {
        StateListDrawable d = new StateListDrawable();
        GradientDrawable p = new GradientDrawable();
        p.setColor(Theme.SURFACE_2);
        p.setCornerRadius(radiusPx);
        d.addState(new int[]{android.R.attr.state_pressed}, p);
        d.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
        return d;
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
