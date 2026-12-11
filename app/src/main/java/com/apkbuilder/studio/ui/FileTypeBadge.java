package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

/**
 * 文件类型小方块。
 *
 * Android Studio 的 Project 树和编辑器标签靠彩色图标区分文件类型（Java 的杯子、
 * XML 的尖括号、Gradle 的大象）。那些多色图标画不出来，这里用「圆角方块 + 单字母」
 * 近似：形状和位置一致，颜色取自各自品牌色的近似值，扫一眼就能认出是哪类文件。
 */
public final class FileTypeBadge extends TextView {

    private final GradientDrawable bg = new GradientDrawable();
    private final int sizePx;

    public FileTypeBadge(Context c, float sizeDp) {
        super(c);
        sizePx = Theme.dp(c, sizeDp);
        setGravity(Gravity.CENTER);
        setTypeface(Typeface.DEFAULT_BOLD);
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeDp * 0.62f);
        setTextColor(0xFFF0F2F5);
        setIncludeFontPadding(false);
        bg.setCornerRadius(Theme.dpf(c, 2.5f));
        bg.setColor(0xFF6F737A);
        setBackground(bg);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(
                MeasureSpec.makeMeasureSpec(sizePx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(sizePx, MeasureSpec.EXACTLY));
    }

    /** 按文件名决定字母和底色 */
    public void bind(String fileName) {
        setText(letterOf(fileName));
        bg.setColor(colorOf(fileName));
    }

    /**
     * 文件类型字母。
     * 抽成静态方法是因为文件树的行现在是一块画布直接画的 —— 那里没有 View，
     * 但必须和标签栏用同一套字母/配色，否则同一个文件在两处长得不一样。
     */
    public static String letterOf(String fileName) {
        String n = fileName == null ? "" : fileName.toLowerCase();
        if (n.endsWith(".java")) return "J";
        if (n.endsWith(".kt") || n.endsWith(".kts")) return "K";
        if (n.endsWith(".xml")) return "X";
        if (n.endsWith(".gradle")) return "G";
        if (n.endsWith(".properties")) return "P";
        if (n.endsWith(".md") || n.endsWith(".markdown")) return "M";
        if (n.endsWith(".json")) return "J";
        if (n.endsWith(".sh") || n.endsWith(".bash") || n.endsWith(".zsh")) return ">";
        if (n.endsWith(".apk") || n.endsWith(".jar")) return "J";
        if (n.endsWith(".zip") || n.endsWith(".gz") || n.endsWith(".tar")) return "Z";
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".webp") || n.endsWith(".svg")) return "I";
        if (n.endsWith(".so") || n.endsWith(".a")) return "L";
        if (n.endsWith(".txt") || n.endsWith(".log")) return "T";
        return "\u00B7";
    }

    /** 文件类型底色（品牌色近似值） */
    public static int colorOf(String fileName) {
        String n = fileName == null ? "" : fileName.toLowerCase();
        if (n.endsWith(".java")) return 0xFF4A7DB5;
        if (n.endsWith(".kt") || n.endsWith(".kts")) return 0xFF9B7BD4;
        if (n.endsWith(".xml")) return 0xFFC77D3E;
        if (n.endsWith(".gradle")) return 0xFF4C8B5C;
        if (n.endsWith(".properties")) return 0xFF7C8188;
        if (n.endsWith(".md") || n.endsWith(".markdown")) return 0xFF6E9ED8;
        if (n.endsWith(".json")) return 0xFFB8A44A;
        if (n.endsWith(".sh") || n.endsWith(".bash") || n.endsWith(".zsh")) return 0xFF7C8188;
        if (n.endsWith(".apk")) return 0xFFC9A227;
        if (n.endsWith(".jar")) return 0xFFC9A227;
        if (n.endsWith(".zip") || n.endsWith(".gz") || n.endsWith(".tar")) return 0xFFC9A227;
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".webp") || n.endsWith(".svg")) return 0xFF7FA66A;
        if (n.endsWith(".so") || n.endsWith(".a")) return 0xFF8E7CC3;
        if (n.endsWith(".txt") || n.endsWith(".log")) return 0xFF7C8188;
        return 0xFF6F737A;
    }

    /** 不跟随文件名、直接指定（目录等） */
    public void setBadge(String letter, int color) {
        setText(letter);
        bg.setColor(color);
    }
}
