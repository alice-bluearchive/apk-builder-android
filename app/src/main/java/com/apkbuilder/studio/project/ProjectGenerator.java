package com.apkbuilder.studio.project;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 新建项目：按「模板 + 主题色」生成一个能直接 gradle assembleDebug 的工程。
 *
 * 生成物和内置示例 hello 同构（settings.gradle + app 模块 + AGP 8.7.2），
 * 仓库仍然交给 $GRADLE_USER_HOME/init.d 里的离线脚本注入；主题色落到
 * res/values/colors.xml 与 themes.xml，界面代码只引用 R.color.*，改色不用改 Java。
 */
public final class ProjectGenerator {

    private ProjectGenerator() {
    }

    /** 生成工程用的 Kotlin Gradle 插件版本（与离线仓库里 seed 的版本一致） */
    public static final String KOTLIN_VERSION = "2.0.21";

    public static final class Spec {
        public String name;
        public String pkg;
        public String template;
        public int color;
        /** "java"（默认）或 "kotlin" */
        public String lang = "java";
    }

    private static final Set<String> JAVA_KEYWORDS = new HashSet<>(Arrays.asList(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
            "class", "const", "continue", "default", "do", "double", "else", "enum",
            "extends", "final", "finally", "float", "for", "goto", "if", "implements",
            "import", "instanceof", "int", "interface", "long", "native", "new",
            "package", "private", "protected", "public", "return", "short", "static",
            "strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
            "transient", "try", "void", "volatile", "while", "true", "false", "null"));

    /** 目录名：不能为空，不能含路径分隔符 / 系统保留字符，也不能是 . / .. */
    public static boolean isValidName(String s) {
        if (s == null) return false;
        String v = s.trim();
        if (v.isEmpty() || v.length() > 40) return false;
        if (v.startsWith(".") || v.equals(".") || v.equals("..")) return false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < 0x20 || "/\\:*?\"<>|".indexOf(c) >= 0) return false;
        }
        return true;
    }

    /** Java 包名：至少两段，每段小写字母开头（允许数字/下划线），不能是关键字 */
    public static boolean isValidPackage(String s) {
        if (s == null) return false;
        String v = s.trim();
        if (v.isEmpty() || v.length() > 80) return false;
        String[] parts = v.split("\\.", -1);
        if (parts.length < 2) return false;
        for (String p : parts) {
            if (p.isEmpty()) return false;
            char c0 = p.charAt(0);
            if (!((c0 >= 'a' && c0 <= 'z') || (c0 >= 'A' && c0 <= 'Z'))) return false;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '_';
                if (!ok) return false;
            }
            if (JAVA_KEYWORDS.contains(p)) return false;
        }
        return true;
    }

    /** 按项目名猜一个包名：My Application -> com.example.myapplication */
    public static String suggestPackage(String name) {
        String base = slug(name);
        if (base.isEmpty()) base = "myapplication";
        if (Character.isDigit(base.charAt(0))) base = "app" + base;
        if (JAVA_KEYWORDS.contains(base)) base = base + "app";
        return "com.example." + base;
    }

    private static String slug(String name) {
        StringBuilder sb = new StringBuilder();
        if (name != null) {
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
                else if (c >= 'A' && c <= 'Z') sb.append((char) (c - 'A' + 'a'));
            }
        }
        return sb.toString();
    }

    /** 生成工程；dir 必须还不存在或者为空目录 */
    public static void generate(File dir, Spec spec) throws IOException {
        String name = spec.name.trim();
        String pkg = spec.pkg.trim();
        String template = spec.template == null ? "empty" : spec.template;
        boolean kotlin = "kotlin".equalsIgnoreCase(spec.lang);
        int color = spec.color;

        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建目录 " + dir.getAbsolutePath());
        }

        write(dir, "settings.gradle",
                "rootProject.name = '" + groovy(name) + "'\ninclude ':app'\n");
        write(dir, "build.gradle",
                "plugins {\n"
                        + "    id 'com.android.application' version '8.7.2' apply false\n"
                        + (kotlin ? "    id 'org.jetbrains.kotlin.android' version '" + KOTLIN_VERSION + "' apply false\n" : "")
                        + "}\n");
        write(dir, "gradle.properties",
                "android.useAndroidX=true\n"
                        + (kotlin ? "kotlin.code.style=official\n" : ""));
        write(dir, "app/build.gradle", appGradle(pkg, kotlin));

        String style = styleName(name);
        write(dir, "app/src/main/res/values/colors.xml", colorsXml(color));
        write(dir, "app/src/main/res/values/themes.xml", themesXml(style));
        write(dir, "app/src/main/res/values/strings.xml", stringsXml(name));
        write(dir, "app/src/main/res/drawable/ic_launcher.xml", ICON);
        write(dir, "app/src/main/AndroidManifest.xml", manifestXml(style, template));

        if (!"blank".equals(template)) {
            String dirPath = "app/src/main/java/" + pkg.replace('.', '/') + "/";
            if (kotlin) {
                write(dir, dirPath + "MainActivity.kt", kotlinSource(template, name, pkg));
            } else {
                write(dir, dirPath + "MainActivity.java", javaSource(template, name, pkg));
            }
        }

        try {
            JSONObject meta = new JSONObject();
            meta.put("name", name);
            meta.put("package", pkg);
            meta.put("template", template);
            meta.put("color", Templates.hex(color));
            meta.put("language", kotlin ? "kotlin" : "java");
            meta.put("createdAt", System.currentTimeMillis());
            write(dir, ".termide/project.json", meta.toString(2) + "\n");
        } catch (Exception e) {
            throw new IOException("写项目元数据失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 配置模板

    private static String appGradle(String pkg, boolean kotlin) {
        String p = groovy(pkg);
        return "plugins {\n"
                + "    id 'com.android.application'\n"
                + (kotlin ? "    id 'org.jetbrains.kotlin.android'\n" : "")
                + "}\n"
                + "\n"
                + "android {\n"
                + "    namespace '" + p + "'\n"
                + "    compileSdk 35\n"
                + "    buildToolsVersion '34.0.0'\n"
                + "\n"
                + "    defaultConfig {\n"
                + "        applicationId '" + p + "'\n"
                + "        minSdk 24\n"
                + "        targetSdk 35\n"
                + "        versionCode 1\n"
                + "        versionName '1.0'\n"
                + "    }\n"
                + "\n"
                + "    compileOptions {\n"
                + "        sourceCompatibility JavaVersion.VERSION_17\n"
                + "        targetCompatibility JavaVersion.VERSION_17\n"
                + "    }\n"
                + (kotlin
                ? "\n    kotlinOptions {\n"
                + "        jvmTarget = '17'\n"
                + "    }\n"
                : "")
                + "}\n";
    }

    private static String colorsXml(int color) {
        int dark = Templates.primaryDark(color);
        int accent = Templates.mix(color, 0xFFFFFFFF, 0.18f);
        int on = Templates.onColor(color);
        int surface = Templates.surface(color);
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<resources>\n"
                + "    <color name=\"colorPrimary\">" + argb(color) + "</color>\n"
                + "    <color name=\"colorPrimaryDark\">" + argb(dark) + "</color>\n"
                + "    <color name=\"colorAccent\">" + argb(accent) + "</color>\n"
                + "    <color name=\"colorOnPrimary\">" + argb(on) + "</color>\n"
                + "    <color name=\"colorSurface\">" + argb(surface) + "</color>\n"
                + "    <color name=\"colorText\">#FF1F2329</color>\n"
                + "    <color name=\"colorTextDim\">#FF6B7280</color>\n"
                + "</resources>\n";
    }

    private static String themesXml(String style) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<resources>\n"
                + "    <!-- 由 APK Builder Studio 新建项目向导生成；主题色在 colors.xml 里改 -->\n"
                + "    <style name=\"" + style + "\" parent=\"android:Theme.Material.Light.NoActionBar\">\n"
                + "        <item name=\"android:colorPrimary\">@color/colorPrimary</item>\n"
                + "        <item name=\"android:colorPrimaryDark\">@color/colorPrimaryDark</item>\n"
                + "        <item name=\"android:colorAccent\">@color/colorAccent</item>\n"
                + "        <item name=\"android:colorControlActivated\">@color/colorPrimary</item>\n"
                + "        <item name=\"android:statusBarColor\">@color/colorPrimaryDark</item>\n"
                + "        <item name=\"android:windowBackground\">@color/colorSurface</item>\n"
                + "    </style>\n"
                + "</resources>\n";
    }

    private static String stringsXml(String name) {
        String n = androidString(name);
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<resources>\n"
                + "    <string name=\"app_name\">" + n + "</string>\n"
                + "</resources>\n";
    }

    /**
     * Android 字符串资源（strings.xml）的转义：单引号、双引号、反斜杠要写成 \' \" \\ ，
     * 否则 aapt2 直接报 "unescaped apostrophe in string"；&amp; &lt; &gt; 按 XML 转义。
     */
    private static String androidString(String s) {
        String t = s.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "");
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String manifestXml(String style, String template) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n\n");
        sb.append("    <application\n");
        sb.append("        android:allowBackup=\"true\"\n");
        sb.append("        android:icon=\"@drawable/ic_launcher\"\n");
        sb.append("        android:label=\"@string/app_name\"\n");
        sb.append("        android:theme=\"@style/").append(style).append("\"");
        if ("blank".equals(template)) {
            sb.append(" />\n");
        } else {
            sb.append(">\n");
            sb.append("        <activity\n");
            sb.append("            android:name=\".MainActivity\"\n");
            sb.append("            android:exported=\"true\">\n");
            sb.append("            <intent-filter>\n");
            sb.append("                <action android:name=\"android.intent.action.MAIN\" />\n");
            sb.append("                <category android:name=\"android.intent.category.LAUNCHER\" />\n");
            sb.append("            </intent-filter>\n");
            sb.append("        </activity>\n");
            sb.append("    </application>\n");
        }
        sb.append("</manifest>\n");
        return sb.toString();
    }

    /** 启动图标：主题色圆角方块 + 白色 >_ 终端符号 */
    private static final String ICON =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                    + "    android:width=\"48dp\"\n"
                    + "    android:height=\"48dp\"\n"
                    + "    android:viewportWidth=\"48\"\n"
                    + "    android:viewportHeight=\"48\">\n"
                    + "    <path\n"
                    + "        android:fillColor=\"@color/colorPrimary\"\n"
                    + "        android:pathData=\"M10,2 L38,2 C42.4,2 46,5.6 46,10 L46,38 C46,42.4 42.4,46 38,46 L10,46 C5.6,46 2,42.4 2,38 L2,10 C2,5.6 5.6,2 10,2 Z\" />\n"
                    + "    <path\n"
                    + "        android:fillColor=\"#00000000\"\n"
                    + "        android:strokeColor=\"@color/colorOnPrimary\"\n"
                    + "        android:strokeWidth=\"3.4\"\n"
                    + "        android:strokeLineCap=\"round\"\n"
                    + "        android:strokeLineJoin=\"round\"\n"
                    + "        android:pathData=\"M14,17 L22,24 L14,31\" />\n"
                    + "    <path\n"
                    + "        android:fillColor=\"#00000000\"\n"
                    + "        android:strokeColor=\"@color/colorOnPrimary\"\n"
                    + "        android:strokeWidth=\"3.4\"\n"
                    + "        android:strokeLineCap=\"round\"\n"
                    + "        android:pathData=\"M25,32 L34,32\" />\n"
                    + "</vector>\n";

    // ------------------------------------------------------------ 界面代码模板

    private static String kotlinSource(String template, String name, String pkg) {
        String src;
        switch (template) {
            case "counter":
                src = KT_TEMPLATE_COUNTER;
                break;
            case "login":
                src = KT_TEMPLATE_LOGIN;
                break;
            case "blank":
                return "";
            case "empty":
            default:
                src = KT_TEMPLATE_EMPTY;
                break;
        }
        return src.replace("{{PKG}}", pkg);
    }

    private static String javaSource(String template, String name, String pkg) {
        String src;
        switch (template) {
            case "counter":
                src = TEMPLATE_COUNTER;
                break;
            case "login":
                src = TEMPLATE_LOGIN;
                break;
            case "blank":
                return "";
            case "empty":
            default:
                src = TEMPLATE_EMPTY;
                break;
        }
        return src.replace("{{PKG}}", pkg).replace("{{NAME}}", javaString(name));
    }

    private static final String TEMPLATE_EMPTY =
            "package {{PKG}};\n"
                    + "\n"
                    + "import android.app.Activity;\n"
                    + "import android.graphics.drawable.GradientDrawable;\n"
                    + "import android.os.Bundle;\n"
                    + "import android.view.Gravity;\n"
                    + "import android.view.ViewGroup;\n"
                    + "import android.widget.LinearLayout;\n"
                    + "import android.widget.TextView;\n"
                    + "\n"
                    + "public class MainActivity extends Activity {\n"
                    + "\n"
                    + "    @Override\n"
                    + "    protected void onCreate(Bundle savedInstanceState) {\n"
                    + "        super.onCreate(savedInstanceState);\n"
                    + "\n"
                    + "        LinearLayout root = new LinearLayout(this);\n"
                    + "        root.setOrientation(LinearLayout.VERTICAL);\n"
                    + "        root.setGravity(Gravity.CENTER);\n"
                    + "        root.setBackgroundColor(getColor(R.color.colorSurface));\n"
                    + "\n"
                    + "        TextView badge = new TextView(this);\n"
                    + "        badge.setText(\"Hello\");\n"
                    + "        badge.setTextSize(13);\n"
                    + "        badge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);\n"
                    + "        badge.setTextColor(getColor(R.color.colorOnPrimary));\n"
                    + "        GradientDrawable bg = new GradientDrawable();\n"
                    + "        bg.setColor(getColor(R.color.colorPrimary));\n"
                    + "        bg.setCornerRadius(dp(18));\n"
                    + "        badge.setBackground(bg);\n"
                    + "        badge.setPadding(dp(16), dp(8), dp(16), dp(8));\n"
                    + "        root.addView(badge);\n"
                    + "\n"
                    + "        TextView title = new TextView(this);\n"
                    + "        title.setText(R.string.app_name);\n"
                    + "        title.setTextSize(26);\n"
                    + "        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);\n"
                    + "        title.setTextColor(getColor(R.color.colorPrimary));\n"
                    + "        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n"
                    + "        tp.topMargin = dp(18);\n"
                    + "        root.addView(title, tp);\n"
                    + "\n"
                    + "        TextView sub = new TextView(this);\n"
                    + "        sub.setText(\"在 MainActivity.java 里开始写你的界面\");\n"
                    + "        sub.setTextSize(14);\n"
                    + "        sub.setTextColor(getColor(R.color.colorTextDim));\n"
                    + "        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n"
                    + "        sp.topMargin = dp(8);\n"
                    + "        root.addView(sub, sp);\n"
                    + "\n"
                    + "        setContentView(root);\n"
                    + "    }\n"
                    + "\n"
                    + "    private int dp(int v) {\n"
                    + "        return Math.round(v * getResources().getDisplayMetrics().density);\n"
                    + "    }\n"
                    + "}\n";

    private static final String TEMPLATE_COUNTER =
            "package {{PKG}};\n"
                    + "\n"
                    + "import android.app.Activity;\n"
                    + "import android.graphics.Typeface;\n"
                    + "import android.graphics.drawable.GradientDrawable;\n"
                    + "import android.os.Bundle;\n"
                    + "import android.view.Gravity;\n"
                    + "import android.view.View;\n"
                    + "import android.view.ViewGroup;\n"
                    + "import android.widget.Button;\n"
                    + "import android.widget.FrameLayout;\n"
                    + "import android.widget.LinearLayout;\n"
                    + "import android.widget.TextView;\n"
                    + "\n"
                    + "public class MainActivity extends Activity {\n"
                    + "\n"
                    + "    private int count;\n"
                    + "    private TextView value;\n"
                    + "\n"
                    + "    @Override\n"
                    + "    protected void onCreate(Bundle savedInstanceState) {\n"
                    + "        super.onCreate(savedInstanceState);\n"
                    + "        if (savedInstanceState != null) {\n"
                    + "            count = savedInstanceState.getInt(\"count\", 0);\n"
                    + "        }\n"
                    + "\n"
                    + "        LinearLayout root = new LinearLayout(this);\n"
                    + "        root.setOrientation(LinearLayout.VERTICAL);\n"
                    + "        root.setBackgroundColor(getColor(R.color.colorSurface));\n"
                    + "\n"
                    + "        FrameLayout bar = new FrameLayout(this);\n"
                    + "        bar.setBackgroundColor(getColor(R.color.colorPrimary));\n"
                    + "        TextView title = new TextView(this);\n"
                    + "        title.setText(R.string.app_name);\n"
                    + "        title.setTextSize(18);\n"
                    + "        title.setTypeface(Typeface.DEFAULT_BOLD);\n"
                    + "        title.setTextColor(getColor(R.color.colorOnPrimary));\n"
                    + "        title.setGravity(Gravity.CENTER_VERTICAL);\n"
                    + "        title.setPadding(dp(16), 0, dp(16), 0);\n"
                    + "        bar.addView(title, new FrameLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));\n"
                    + "        root.addView(bar, new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));\n"
                    + "\n"
                    + "        LinearLayout body = new LinearLayout(this);\n"
                    + "        body.setOrientation(LinearLayout.VERTICAL);\n"
                    + "        body.setGravity(Gravity.CENTER);\n"
                    + "        root.addView(body, new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));\n"
                    + "\n"
                    + "        value = new TextView(this);\n"
                    + "        value.setTextSize(72);\n"
                    + "        value.setTypeface(Typeface.DEFAULT_BOLD);\n"
                    + "        value.setTextColor(getColor(R.color.colorPrimary));\n"
                    + "        value.setText(String.valueOf(count));\n"
                    + "        body.addView(value);\n"
                    + "\n"
                    + "        Button add = new Button(this);\n"
                    + "        add.setText(\"加一\");\n"
                    + "        add.setTextSize(16);\n"
                    + "        add.setAllCaps(false);\n"
                    + "        add.setTextColor(getColor(R.color.colorOnPrimary));\n"
                    + "        GradientDrawable bg = new GradientDrawable();\n"
                    + "        bg.setColor(getColor(R.color.colorPrimary));\n"
                    + "        bg.setCornerRadius(dp(24));\n"
                    + "        add.setBackground(bg);\n"
                    + "        add.setPadding(dp(32), dp(8), dp(32), dp(8));\n"
                    + "        add.setOnClickListener(new View.OnClickListener() {\n"
                    + "            @Override\n"
                    + "            public void onClick(View v) {\n"
                    + "                count++;\n"
                    + "                value.setText(String.valueOf(count));\n"
                    + "            }\n"
                    + "        });\n"
                    + "        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n"
                    + "        ap.topMargin = dp(20);\n"
                    + "        body.addView(add, ap);\n"
                    + "\n"
                    + "        setContentView(root);\n"
                    + "    }\n"
                    + "\n"
                    + "    @Override\n"
                    + "    protected void onSaveInstanceState(Bundle outState) {\n"
                    + "        super.onSaveInstanceState(outState);\n"
                    + "        outState.putInt(\"count\", count);\n"
                    + "    }\n"
                    + "\n"
                    + "    private int dp(int v) {\n"
                    + "        return Math.round(v * getResources().getDisplayMetrics().density);\n"
                    + "    }\n"
                    + "}\n";

    private static final String TEMPLATE_LOGIN =
            "package {{PKG}};\n"
                    + "\n"
                    + "import android.app.Activity;\n"
                    + "import android.graphics.Typeface;\n"
                    + "import android.graphics.drawable.GradientDrawable;\n"
                    + "import android.os.Bundle;\n"
                    + "import android.text.InputType;\n"
                    + "import android.view.Gravity;\n"
                    + "import android.view.View;\n"
                    + "import android.view.ViewGroup;\n"
                    + "import android.widget.Button;\n"
                    + "import android.widget.EditText;\n"
                    + "import android.widget.LinearLayout;\n"
                    + "import android.widget.TextView;\n"
                    + "import android.widget.Toast;\n"
                    + "\n"
                    + "public class MainActivity extends Activity {\n"
                    + "\n"
                    + "    @Override\n"
                    + "    protected void onCreate(Bundle savedInstanceState) {\n"
                    + "        super.onCreate(savedInstanceState);\n"
                    + "\n"
                    + "        LinearLayout root = new LinearLayout(this);\n"
                    + "        root.setOrientation(LinearLayout.VERTICAL);\n"
                    + "        root.setGravity(Gravity.CENTER);\n"
                    + "        root.setPadding(dp(28), 0, dp(28), 0);\n"
                    + "        root.setBackgroundColor(getColor(R.color.colorSurface));\n"
                    + "\n"
                    + "        TextView logo = new TextView(this);\n"
                    + "        logo.setText(R.string.app_name);\n"
                    + "        logo.setTextSize(24);\n"
                    + "        logo.setTypeface(Typeface.DEFAULT_BOLD);\n"
                    + "        logo.setTextColor(getColor(R.color.colorPrimary));\n"
                    + "        root.addView(logo);\n"
                    + "\n"
                    + "        TextView hint = new TextView(this);\n"
                    + "        hint.setText(\"登录后开始使用\");\n"
                    + "        hint.setTextSize(14);\n"
                    + "        hint.setTextColor(getColor(R.color.colorTextDim));\n"
                    + "        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n"
                    + "        hp.topMargin = dp(6);\n"
                    + "        hp.bottomMargin = dp(28);\n"
                    + "        root.addView(hint, hp);\n"
                    + "\n"
                    + "        final EditText user = new EditText(this);\n"
                    + "        user.setHint(\"用户名\");\n"
                    + "        user.setSingleLine(true);\n"
                    + "        user.setTextSize(15);\n"
                    + "        user.setTextColor(getColor(R.color.colorText));\n"
                    + "        user.setHintTextColor(getColor(R.color.colorTextDim));\n"
                    + "        root.addView(user, new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));\n"
                    + "\n"
                    + "        final EditText pass = new EditText(this);\n"
                    + "        pass.setHint(\"密码\");\n"
                    + "        pass.setSingleLine(true);\n"
                    + "        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);\n"
                    + "        pass.setTextSize(15);\n"
                    + "        pass.setTextColor(getColor(R.color.colorText));\n"
                    + "        pass.setHintTextColor(getColor(R.color.colorTextDim));\n"
                    + "        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n"
                    + "        pp.topMargin = dp(12);\n"
                    + "        root.addView(pass, pp);\n"
                    + "\n"
                    + "        Button login = new Button(this);\n"
                    + "        login.setText(\"登录\");\n"
                    + "        login.setTextSize(16);\n"
                    + "        login.setAllCaps(false);\n"
                    + "        login.setTextColor(getColor(R.color.colorOnPrimary));\n"
                    + "        GradientDrawable bg = new GradientDrawable();\n"
                    + "        bg.setColor(getColor(R.color.colorPrimary));\n"
                    + "        bg.setCornerRadius(dp(24));\n"
                    + "        login.setBackground(bg);\n"
                    + "        login.setOnClickListener(new View.OnClickListener() {\n"
                    + "            @Override\n"
                    + "            public void onClick(View v) {\n"
                    + "                String name = user.getText().toString().trim();\n"
                    + "                if (name.isEmpty()) {\n"
                    + "                    name = \"朋友\";\n"
                    + "                }\n"
                    + "                Toast.makeText(MainActivity.this, \"欢迎，\" + name, Toast.LENGTH_SHORT).show();\n"
                    + "            }\n"
                    + "        });\n"
                    + "        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(\n"
                    + "                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));\n"
                    + "        lp.topMargin = dp(24);\n"
                    + "        root.addView(login, lp);\n"
                    + "\n"
                    + "        setContentView(root);\n"
                    + "    }\n"
                    + "\n"
                    + "    private int dp(int v) {\n"
                    + "        return Math.round(v * getResources().getDisplayMetrics().density);\n"
                    + "    }\n"
                    + "}\n";

    // ------------------------------------------------------------ Kotlin 模板

    private static final String KT_TEMPLATE_EMPTY =
            "package {{PKG}}\n"
                    + "\n"
                    + "import android.app.Activity\n"
                    + "import android.graphics.Typeface\n"
                    + "import android.graphics.drawable.GradientDrawable\n"
                    + "import android.os.Bundle\n"
                    + "import android.view.Gravity\n"
                    + "import android.view.ViewGroup\n"
                    + "import android.widget.LinearLayout\n"
                    + "import android.widget.TextView\n"
                    + "\n"
                    + "class MainActivity : Activity() {\n"
                    + "\n"
                    + "    override fun onCreate(savedInstanceState: Bundle?) {\n"
                    + "        super.onCreate(savedInstanceState)\n"
                    + "\n"
                    + "        val root = LinearLayout(this)\n"
                    + "        root.orientation = LinearLayout.VERTICAL\n"
                    + "        root.gravity = Gravity.CENTER\n"
                    + "        root.setBackgroundColor(getColor(R.color.colorSurface))\n"
                    + "\n"
                    + "        val badge = TextView(this)\n"
                    + "        badge.text = \"Hello\"\n"
                    + "        badge.textSize = 13f\n"
                    + "        badge.typeface = Typeface.DEFAULT_BOLD\n"
                    + "        badge.setTextColor(getColor(R.color.colorOnPrimary))\n"
                    + "        val bg = GradientDrawable()\n"
                    + "        bg.setColor(getColor(R.color.colorPrimary))\n"
                    + "        bg.cornerRadius = dp(18).toFloat()\n"
                    + "        badge.background = bg\n"
                    + "        badge.setPadding(dp(16), dp(8), dp(16), dp(8))\n"
                    + "        root.addView(badge)\n"
                    + "\n"
                    + "        val title = TextView(this)\n"
                    + "        title.setText(R.string.app_name)\n"
                    + "        title.textSize = 26f\n"
                    + "        title.typeface = Typeface.DEFAULT_BOLD\n"
                    + "        title.setTextColor(getColor(R.color.colorPrimary))\n"
                    + "        val tp = LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)\n"
                    + "        tp.topMargin = dp(18)\n"
                    + "        root.addView(title, tp)\n"
                    + "\n"
                    + "        val sub = TextView(this)\n"
                    + "        sub.text = \"在 MainActivity.kt 里开始写你的界面\"\n"
                    + "        sub.textSize = 14f\n"
                    + "        sub.setTextColor(getColor(R.color.colorTextDim))\n"
                    + "        val sp = LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)\n"
                    + "        sp.topMargin = dp(8)\n"
                    + "        root.addView(sub, sp)\n"
                    + "\n"
                    + "        setContentView(root)\n"
                    + "    }\n"
                    + "\n"
                    + "    private fun dp(v: Int): Int = Math.round(v * resources.displayMetrics.density)\n"
                    + "}\n";

    private static final String KT_TEMPLATE_COUNTER =
            "package {{PKG}}\n"
                    + "\n"
                    + "import android.app.Activity\n"
                    + "import android.graphics.Typeface\n"
                    + "import android.graphics.drawable.GradientDrawable\n"
                    + "import android.os.Bundle\n"
                    + "import android.view.Gravity\n"
                    + "import android.view.ViewGroup\n"
                    + "import android.widget.Button\n"
                    + "import android.widget.FrameLayout\n"
                    + "import android.widget.LinearLayout\n"
                    + "import android.widget.TextView\n"
                    + "\n"
                    + "class MainActivity : Activity() {\n"
                    + "\n"
                    + "    private var count = 0\n"
                    + "    private lateinit var value: TextView\n"
                    + "\n"
                    + "    override fun onCreate(savedInstanceState: Bundle?) {\n"
                    + "        super.onCreate(savedInstanceState)\n"
                    + "        count = savedInstanceState?.getInt(\"count\", 0) ?: 0\n"
                    + "\n"
                    + "        val root = LinearLayout(this)\n"
                    + "        root.orientation = LinearLayout.VERTICAL\n"
                    + "        root.setBackgroundColor(getColor(R.color.colorSurface))\n"
                    + "\n"
                    + "        val bar = FrameLayout(this)\n"
                    + "        bar.setBackgroundColor(getColor(R.color.colorPrimary))\n"
                    + "        val title = TextView(this)\n"
                    + "        title.setText(R.string.app_name)\n"
                    + "        title.textSize = 18f\n"
                    + "        title.typeface = Typeface.DEFAULT_BOLD\n"
                    + "        title.setTextColor(getColor(R.color.colorOnPrimary))\n"
                    + "        title.gravity = Gravity.CENTER_VERTICAL\n"
                    + "        title.setPadding(dp(16), 0, dp(16), 0)\n"
                    + "        bar.addView(title, FrameLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))\n"
                    + "        root.addView(bar, LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))\n"
                    + "\n"
                    + "        val body = LinearLayout(this)\n"
                    + "        body.orientation = LinearLayout.VERTICAL\n"
                    + "        body.gravity = Gravity.CENTER\n"
                    + "        root.addView(body, LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))\n"
                    + "\n"
                    + "        value = TextView(this)\n"
                    + "        value.textSize = 72f\n"
                    + "        value.typeface = Typeface.DEFAULT_BOLD\n"
                    + "        value.setTextColor(getColor(R.color.colorPrimary))\n"
                    + "        value.text = count.toString()\n"
                    + "        body.addView(value)\n"
                    + "\n"
                    + "        val add = Button(this)\n"
                    + "        add.text = \"加一\"\n"
                    + "        add.textSize = 16f\n"
                    + "        add.isAllCaps = false\n"
                    + "        add.setTextColor(getColor(R.color.colorOnPrimary))\n"
                    + "        val bg = GradientDrawable()\n"
                    + "        bg.setColor(getColor(R.color.colorPrimary))\n"
                    + "        bg.cornerRadius = dp(24).toFloat()\n"
                    + "        add.background = bg\n"
                    + "        add.setPadding(dp(32), dp(8), dp(32), dp(8))\n"
                    + "        add.setOnClickListener {\n"
                    + "            count++\n"
                    + "            value.text = count.toString()\n"
                    + "        }\n"
                    + "        val ap = LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)\n"
                    + "        ap.topMargin = dp(20)\n"
                    + "        body.addView(add, ap)\n"
                    + "\n"
                    + "        setContentView(root)\n"
                    + "    }\n"
                    + "\n"
                    + "    override fun onSaveInstanceState(outState: Bundle) {\n"
                    + "        super.onSaveInstanceState(outState)\n"
                    + "        outState.putInt(\"count\", count)\n"
                    + "    }\n"
                    + "\n"
                    + "    private fun dp(v: Int): Int = Math.round(v * resources.displayMetrics.density)\n"
                    + "}\n";

    private static final String KT_TEMPLATE_LOGIN =
            "package {{PKG}}\n"
                    + "\n"
                    + "import android.app.Activity\n"
                    + "import android.graphics.Typeface\n"
                    + "import android.graphics.drawable.GradientDrawable\n"
                    + "import android.os.Bundle\n"
                    + "import android.text.InputType\n"
                    + "import android.view.Gravity\n"
                    + "import android.view.ViewGroup\n"
                    + "import android.widget.Button\n"
                    + "import android.widget.EditText\n"
                    + "import android.widget.LinearLayout\n"
                    + "import android.widget.TextView\n"
                    + "import android.widget.Toast\n"
                    + "\n"
                    + "class MainActivity : Activity() {\n"
                    + "\n"
                    + "    override fun onCreate(savedInstanceState: Bundle?) {\n"
                    + "        super.onCreate(savedInstanceState)\n"
                    + "\n"
                    + "        val root = LinearLayout(this)\n"
                    + "        root.orientation = LinearLayout.VERTICAL\n"
                    + "        root.gravity = Gravity.CENTER\n"
                    + "        root.setPadding(dp(28), 0, dp(28), 0)\n"
                    + "        root.setBackgroundColor(getColor(R.color.colorSurface))\n"
                    + "\n"
                    + "        val logo = TextView(this)\n"
                    + "        logo.setText(R.string.app_name)\n"
                    + "        logo.textSize = 24f\n"
                    + "        logo.typeface = Typeface.DEFAULT_BOLD\n"
                    + "        logo.setTextColor(getColor(R.color.colorPrimary))\n"
                    + "        root.addView(logo)\n"
                    + "\n"
                    + "        val hint = TextView(this)\n"
                    + "        hint.text = \"登录后开始使用\"\n"
                    + "        hint.textSize = 14f\n"
                    + "        hint.setTextColor(getColor(R.color.colorTextDim))\n"
                    + "        val hp = LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)\n"
                    + "        hp.topMargin = dp(6)\n"
                    + "        hp.bottomMargin = dp(28)\n"
                    + "        root.addView(hint, hp)\n"
                    + "\n"
                    + "        val user = EditText(this)\n"
                    + "        user.hint = \"用户名\"\n"
                    + "        user.isSingleLine = true\n"
                    + "        user.textSize = 15f\n"
                    + "        user.setTextColor(getColor(R.color.colorText))\n"
                    + "        user.setHintTextColor(getColor(R.color.colorTextDim))\n"
                    + "        root.addView(user, LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))\n"
                    + "\n"
                    + "        val pass = EditText(this)\n"
                    + "        pass.hint = \"密码\"\n"
                    + "        pass.isSingleLine = true\n"
                    + "        pass.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD\n"
                    + "        pass.textSize = 15f\n"
                    + "        pass.setTextColor(getColor(R.color.colorText))\n"
                    + "        pass.setHintTextColor(getColor(R.color.colorTextDim))\n"
                    + "        val pp = LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)\n"
                    + "        pp.topMargin = dp(12)\n"
                    + "        root.addView(pass, pp)\n"
                    + "\n"
                    + "        val login = Button(this)\n"
                    + "        login.text = \"登录\"\n"
                    + "        login.textSize = 16f\n"
                    + "        login.isAllCaps = false\n"
                    + "        login.setTextColor(getColor(R.color.colorOnPrimary))\n"
                    + "        val bg = GradientDrawable()\n"
                    + "        bg.setColor(getColor(R.color.colorPrimary))\n"
                    + "        bg.cornerRadius = dp(24).toFloat()\n"
                    + "        login.background = bg\n"
                    + "        login.setOnClickListener {\n"
                    + "            var name = user.text.toString().trim()\n"
                    + "            if (name.isEmpty()) name = \"朋友\"\n"
                    + "            Toast.makeText(this, \"欢迎，$name\", Toast.LENGTH_SHORT).show()\n"
                    + "        }\n"
                    + "        val lp = LinearLayout.LayoutParams(\n"
                    + "            ViewGroup.LayoutParams.MATCH_PARENT, dp(48))\n"
                    + "        lp.topMargin = dp(24)\n"
                    + "        root.addView(login, lp)\n"
                    + "\n"
                    + "        setContentView(root)\n"
                    + "    }\n"
                    + "\n"
                    + "    private fun dp(v: Int): Int = Math.round(v * resources.displayMetrics.density)\n"
                    + "}\n";

    // ------------------------------------------------------------ 小工具

    /** 主题样式名：My Application -> Theme.MyApplication；纯中文名退化成 Theme.App */
    private static String styleName(String name) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (int i = 0; i < name.length() && sb.length() < 24; i++) {
            char c = name.charAt(i);
            if (c >= 'a' && c <= 'z') {
                sb.append(upper ? (char) (c - 'a' + 'A') : c);
                upper = false;
            } else if (c >= 'A' && c <= 'Z') {
                sb.append(c);
                upper = false;
            } else if (c >= '0' && c <= '9') {
                sb.append(c);
                upper = true;
            } else {
                upper = true;
            }
        }
        String base = sb.toString();
        if (base.isEmpty() || Character.isDigit(base.charAt(0))) base = "App" + base;
        return "Theme." + base;
    }

    private static String argb(int color) {
        return String.format("#%08X", color);
    }

    private static String groovy(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String javaString(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    private static void write(File dir, String rel, String content) throws IOException {
        File f = new File(dir, rel);
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建目录 " + parent.getAbsolutePath());
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
