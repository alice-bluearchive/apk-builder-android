package com.apkbuilder.studio.ui;

import android.content.Context;

/**
 * Android Studio 新 UI（New UI Dark）配色。
 *
 * 取色对齐 IntelliJ 2023+ 默认深色主题：编辑器 #1E1F22、工具栏/面板 #2B2D30、
 * 强调蓝 #3574F0；语法色是 Darcula 的更新版（关键字橙、字符串绿、数字青）。
 * 整个 App 不引入资源主题，全部集中在这里。
 */
public final class Theme {

    private Theme() {
    }

    /* ---------------- 窗口 ---------------- */

    /** 编辑器 / 主背景 */
    public static final int BG = 0xFF1E1F22;
    /** 工具栏、工具窗口标题、标签栏 */
    public static final int SURFACE = 0xFF2B2D30;
    /** hover / 次级面板 */
    public static final int SURFACE_2 = 0xFF393B40;
    /** 再亮一级 */
    public static final int SURFACE_3 = 0xFF43454A;

    public static final int LINE = 0xFF393B40;
    public static final int LINE_SOFT = 0xFF2F3135;

    public static final int TEXT = 0xFFDFE1E5;
    public static final int TEXT_DIM = 0xFF9DA0A8;
    public static final int TEXT_FAINT = 0xFF6F737A;

    /** AS 强调蓝（选中标签线、工具窗口指示条） */
    public static final int ACCENT = 0xFF3574F0;
    /** 列表选中背景 */
    public static final int ACCENT_SOFT = 0xFF2E436E;

    public static final int OK = 0xFF57965C;
    public static final int OK_BRIGHT = 0xFF5FB865;
    public static final int WARN = 0xFFE1A24C;
    public static final int ERR = 0xFFDB5C5C;

    /* ---------------- Git ---------------- */

    /** 修改 */
    public static final int GIT_MOD = 0xFF4C9AEA;
    /** 新增 / 未跟踪 */
    public static final int GIT_ADD = 0xFF5FB865;
    public static final int GIT_DEL = 0xFFDB5C5C;
    public static final int GIT_UNTRACKED = 0xFF9DA0A8;
    public static final int GIT_CONFLICT = 0xFFE1A24C;
    public static final int GIT_RENAME = 0xFFB180D7;

    /* diff 视图 */
    public static final int DIFF_ADD_BG = 0xFF21361F;
    public static final int DIFF_ADD_FG = 0xFF9DD68A;
    public static final int DIFF_DEL_BG = 0xFF3A2124;
    public static final int DIFF_DEL_FG = 0xFFE28A8A;
    public static final int DIFF_HUNK_BG = 0xFF1E2A44;
    public static final int DIFF_HUNK_FG = 0xFF7FA6E8;

    /* ---------------- 编辑器 ---------------- */

    public static final int ED_BG = 0xFF1E1F22;
    /** AS 里行号栏和编辑器同色，只靠一条细线分隔 */
    public static final int ED_GUTTER_BG = 0xFF1E1F22;
    public static final int ED_GUTTER_FG = 0xFF4B5059;
    public static final int ED_GUTTER_CUR = 0xFFA1A3A7;
    public static final int ED_CARET = 0xFFDFE1E5;
    public static final int ED_SELECT = 0xFF214283;
    /** 当前行底色，比编辑器背景略亮一点点 */
    public static final int ED_CURRENT_LINE = 0xFF26282E;

    /* 语法着色（Darcula 新版） */
    public static final int SYN_COMMENT = 0xFF7A7E85;
    public static final int SYN_STRING = 0xFF6AAB73;
    public static final int SYN_KEYWORD = 0xFFCF8E6D;
    public static final int SYN_NUMBER = 0xFF2AACB8;
    public static final int SYN_TYPE = 0xFFD5D8DE;
    public static final int SYN_ANNOT = 0xFFB3AE60;
    public static final int SYN_TAG = 0xFFE8BF6A;
    public static final int SYN_ATTR = 0xFFC8CCD4;

    /* ---------------- 尺寸 ---------------- */

    public static final int TOOLBAR_H = 40;
    public static final int TOOLBAR_W = 40;
    public static final int TABBAR_H = 34;
    public static final int TW_HEAD_H = 28;
    public static final int KEYROW_H = 38;
    public static final int STATUS_H = 22;
    public static final int ROW_H = 34;
    public static final int DRAWER_W = 280;

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }
}
