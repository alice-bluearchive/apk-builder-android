package com.apkbuilder.studio.project;

/**
 * 项目模板（项目类型）与主题色调色板。
 *
 * 模板只用 framework API（Activity / View / Canvas），不引 appcompat / material，
 * 保证生成的工程在离线仓库里一定能编过 —— 内置 m2 只有 AGP 和少量 androidx，
 * 多带一个依赖就可能「新建完编不过」，那比模板朴素得多糟糕。
 */
public final class Templates {

    private Templates() {
    }

    public static final class Template {
        public final String id;
        public final String title;
        public final String desc;

        public Template(String id, String title, String desc) {
            this.id = id;
            this.title = title;
            this.desc = desc;
        }
    }

    /** 新建项目向导里可选的项目类型，第一个是默认 */
    public static final Template[] ALL = {
            new Template("empty", "空活动", "一个 Activity 加一行欢迎文字，最简界面起步"),
            new Template("counter", "计数器", "带应用栏、计数显示和按钮的交互示例"),
            new Template("login", "登录页", "用户名 / 密码输入框与登录按钮"),
            new Template("blank", "空白工程", "只有工程与模块配置，不含界面代码"),
    };

    public static Template get(String id) {
        if (id != null) {
            for (Template t : ALL) {
                if (t.id.equals(id)) return t;
            }
        }
        return ALL[0];
    }

    /** Android Studio 新建向导里那排主题色，去掉了过亮的颜色（白字在浅色上看不清） */
    public static final int[] COLORS = {
            0xFF3F51B5, 0xFF2196F3, 0xFF0288D1, 0xFF00ACC1,
            0xFF009688, 0xFF43A047, 0xFF689F38, 0xFFF9A825,
            0xFFEF6C00, 0xFFE64A19, 0xFFE53935, 0xFFD81B60,
            0xFF8E24AA, 0xFF5E35B1, 0xFF546E7A, 0xFF6D4C41,
    };

    public static final String[] COLOR_NAMES = {
            "靛蓝", "蓝", "深天蓝", "青",
            "青绿", "绿", "橄榄绿", "琥珀",
            "橙", "深橙", "红", "玫红",
            "紫", "深紫", "蓝灰", "棕",
    };

    public static int colorIndex(int color) {
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i] == color) return i;
        }
        return 0;
    }

    public static String colorName(int color) {
        return COLOR_NAMES[colorIndex(color)];
    }

    public static String hex(int color) {
        return String.format("#%06X", color & 0xFFFFFF);
    }

    /** 按比例调暗 RGB，alpha 保持 FF */
    public static int darken(int color, float factor) {
        int r = Math.round(((color >> 16) & 0xFF) * factor);
        int g = Math.round(((color >> 8) & 0xFF) * factor);
        int b = Math.round((color & 0xFF) * factor);
        return 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
    }

    /** a 与 b 线性混合，t=0 取 a，t=1 取 b */
    public static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(bl);
    }

    /** 主题色上的前景色：浅色主题色上用深字，深色主题色上用白字 */
    public static int onColor(int color) {
        double lum = (0.299 * ((color >> 16) & 0xFF)
                + 0.587 * ((color >> 8) & 0xFF)
                + 0.114 * (color & 0xFF)) / 255.0;
        return lum > 0.62 ? 0xFF1F2329 : 0xFFFFFFFF;
    }

    /** 生成工程里的浅色背景（带一点主题色调） */
    public static int surface(int color) {
        return mix(color, 0xFFF7F8FC, 0.93f);
    }

    /** 生成工程里的主色暗色（状态栏 / 按压态） */
    public static int primaryDark(int color) {
        return darken(color, 0.72f);
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
