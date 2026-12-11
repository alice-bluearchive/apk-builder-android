package com.termide.ui;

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
        String n = fileName == null ? "" : fileName.toLowerCase();
        String letter;
        int color;

        if (n.endsWith(".java")) {
            letter = "J";
            color = 0xFF4A7DB5;
        } else if (n.endsWith(".kt") || n.endsWith(".kts")) {
            letter = "K";
            color = 0xFF9B7BD4;
        } else if (n.endsWith(".xml")) {
            letter = "X";
            color = 0xFFC77D3E;
        } else if (n.endsWith(".gradle")) {
            letter = "G";
            color = 0xFF4C8B5C;
        } else if (n.endsWith(".properties")) {
            letter = "P";
            color = 0xFF7C8188;
        } else if (n.endsWith(".md") || n.endsWith(".markdown")) {
            letter = "M";
            color = 0xFF6E9ED8;
        } else if (n.endsWith(".json")) {
            letter = "J";
            color = 0xFFB8A44A;
        } else if (n.endsWith(".sh") || n.endsWith(".bash") || n.endsWith(".zsh")) {
            letter = ">";
            color = 0xFF7C8188;
        } else if (n.endsWith(".apk")) {
            letter = "A";
            color = 0xFFC9A227;
        } else if (n.endsWith(".jar")) {
            letter = "J";
            color = 0xFFC9A227;
        } else if (n.endsWith(".zip") || n.endsWith(".gz") || n.endsWith(".tar")) {
            letter = "Z";
            color = 0xFFC9A227;
        } else if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".webp") || n.endsWith(".svg")) {
            letter = "I";
            color = 0xFF7FA66A;
        } else if (n.endsWith(".so") || n.endsWith(".a")) {
            letter = "L";
            color = 0xFF8E7CC3;
        } else if (n.endsWith(".txt") || n.endsWith(".log")) {
            letter = "T";
            color = 0xFF7C8188;
        } else {
            letter = "\u00B7";
            color = 0xFF6F737A;
        }

        setText(letter);
        bg.setColor(color);
    }

    /** 不跟随文件名、直接指定（目录等） */
    public void setBadge(String letter, int color) {
        setText(letter);
        bg.setColor(color);
    }
}
