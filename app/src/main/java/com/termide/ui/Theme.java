package com.termide.ui;

import android.content.Context;

/**
 * 一套深色配色，和终端里的 ANSI 调色板同源（背景 #101216、绿 #66D9A6）。
 * 整个 App 不引入任何资源主题，全部在这里集中，改一处就够了。
 */
public final class Theme {

    private Theme() {
    }

    /* ---------------- 界面 ---------------- */

    public static final int BG = 0xFF0F1115;
    public static final int SURFACE = 0xFF161A20;
    public static final int SURFACE_2 = 0xFF1D222B;
    public static final int SURFACE_3 = 0xFF262D38;
    public static final int LINE = 0xFF232932;

    public static final int TEXT = 0xFFD7DCE4;
    public static final int TEXT_DIM = 0xFF7C8695;
    public static final int TEXT_FAINT = 0xFF59616E;

    public static final int ACCENT = 0xFF4FA8FF;
    public static final int OK = 0xFF66D9A6;
    public static final int WARN = 0xFFE5C07B;
    public static final int ERR = 0xFFE06C75;

    /* ---------------- 编辑器 ---------------- */

    public static final int ED_BG = 0xFF0F1115;
    public static final int ED_GUTTER_BG = 0xFF14181E;
    public static final int ED_GUTTER_FG = 0xFF4A5260;
    public static final int ED_GUTTER_CUR = 0xFFA8B3C4;
    public static final int ED_CARET = 0xFF66D9A6;
    public static final int ED_SELECT = 0x553B6EA8;

    /* 语法着色（One Dark 系） */
    public static final int SYN_COMMENT = 0xFF69717F;
    public static final int SYN_STRING = 0xFF98C379;
    public static final int SYN_KEYWORD = 0xFFC678DD;
    public static final int SYN_NUMBER = 0xFFD19A66;
    public static final int SYN_TYPE = 0xFFE5C07B;
    public static final int SYN_ANNOT = 0xFF56B6C2;
    public static final int SYN_TAG = 0xFFE06C75;
    public static final int SYN_ATTR = 0xFFD19A66;

    /* ---------------- 尺寸 ---------------- */

    public static final int TOOLBAR_H = 46;
    public static final int TABBAR_H = 38;
    public static final int KEYROW_H = 40;
    public static final int ROW_H = 44;
    public static final int DRAWER_W = 300;

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }
}
