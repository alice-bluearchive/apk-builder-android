package com.apkbuilder.studio.ui;

import android.text.Editable;
import android.text.Spannable;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 手写的语法着色器。
 *
 * 没有用正则表 —— 正则要处理"注释里的引号"这类优先级问题很难写对，而且每次
 * 全文匹配的开销比逐字符扫描大。这里就是一个顺序扫描器：遇到注释/字符串就整段
 * 吃掉并上色，剩下的按标识符切词，再查关键字表。
 *
 * 着色用自定义的 {@link SynSpan}（继承 ForegroundColorSpan），这样重着色时能
 * 只清掉自己的 span，不碰光标和选择区。
 */
public final class SyntaxHighlighter {

    private SyntaxHighlighter() {
    }

    /** 超过这个长度就不着色了，免得滚动卡顿 */
    private static final int MAX_LEN = 300_000;

    public enum Lang {
        JAVA, KOTLIN, XML, GRADLE, SHELL, JSON, PROPS, MARKDOWN, PLAIN
    }

    private static final class SynSpan extends ForegroundColorSpan {
        SynSpan(int color) {
            super(color);
        }
    }

    /* ============================ 语言判定 ============================ */

    public static Lang detect(String name) {
        if (name == null) return Lang.PLAIN;
        String n = name.toLowerCase();
        int dot = n.lastIndexOf('.');
        String ext = dot < 0 ? "" : n.substring(dot + 1);

        switch (ext) {
            case "java":
                return Lang.JAVA;
            case "kt":
            case "kts":
                return Lang.KOTLIN;
            case "xml":
            case "html":
            case "htm":
                return Lang.XML;
            case "gradle":
                return Lang.GRADLE;
            case "sh":
            case "bash":
            case "zsh":
                return Lang.SHELL;
            case "json":
                return Lang.JSON;
            case "properties":
            case "prop":
            case "cfg":
            case "ini":
            case "toml":
                return Lang.PROPS;
            case "md":
            case "markdown":
                return Lang.MARKDOWN;
            default:
                break;
        }
        if (n.equals("gradlew") || n.equals("settings.gradle") || n.equals("build.gradle")) {
            return Lang.GRADLE;
        }
        return Lang.PLAIN;
    }

    /* ============================ 关键字表 ============================ */

    private static Set<String> set(String... words) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(words)));
    }

    private static final Set<String> JAVA_KW = set(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "var", "record",
            "yield", "sealed", "permits", "non-sealed", "true", "false", "null");

    private static final Set<String> KOTLIN_KW = set(
            "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in",
            "interface", "is", "null", "object", "package", "return", "super", "this", "throw",
            "true", "try", "typealias", "typeof", "val", "var", "when", "while", "by", "catch",
            "constructor", "delegate", "dynamic", "field", "file", "finally", "get", "import",
            "init", "param", "property", "receiver", "set", "setparam", "where", "actual",
            "abstract", "annotation", "companion", "const", "crossinline", "data", "enum",
            "expect", "external", "final", "infix", "inline", "inner", "internal", "lateinit",
            "noinline", "open", "operator", "out", "override", "private", "protected", "public",
            "reified", "sealed", "suspend", "tailrec", "vararg");

    private static final Set<String> GRADLE_KW = set(
            "apply", "buildscript", "dependencies", "repositories", "plugins", "android",
            "task", "tasks", "project", "rootProject", "subprojects", "allprojects", "ext",
            "def", "if", "else", "for", "while", "return", "new", "true", "false", "null",
            "import", "package", "class", "interface", "void", "int", "long", "boolean",
            "String", "include", "namespace", "compileSdk", "minSdk", "targetSdk",
            "versionCode", "versionName", "defaultConfig", "buildTypes", "compileOptions");

    private static final Set<String> SHELL_KW = set(
            "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case",
            "esac", "function", "return", "in", "select", "time", "local", "export", "readonly",
            "declare", "typeset", "unset", "shift", "source", "alias", "unalias", "set", "unset",
            "trap", "eval", "exec", "exit", "break", "continue", "true", "false");

    private static final Set<String> JSON_KW = set("true", "false", "null");

    /* ============================ 入口 ============================ */

    public static void apply(Editable e, Lang lang) {
        int n = e.length();
        SynSpan[] old = e.getSpans(0, n, SynSpan.class);
        for (SynSpan s : old) e.removeSpan(s);
        if (lang == Lang.PLAIN || n == 0 || n > MAX_LEN) return;

        String s = e.toString();
        switch (lang) {
            case XML:
                scanXml(e, s, n);
                break;
            case MARKDOWN:
                scanMarkdown(e, s, n);
                break;
            case SHELL:
                scanShell(e, s, n);
                break;
            case PROPS:
                scanProps(e, s, n);
                break;
            case JSON:
                scanCLike(e, s, n, JSON_KW);
                break;
            case KOTLIN:
                scanCLike(e, s, n, KOTLIN_KW);
                break;
            case GRADLE:
                scanCLike(e, s, n, GRADLE_KW);
                break;
            case JAVA:
            default:
                scanCLike(e, s, n, JAVA_KW);
                break;
        }
    }

    /* ============================ C 系（Java / Kotlin / Gradle / JSON） ============================ */

    private static void scanCLike(Spannable e, String s, int n, Set<String> kw) {
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);

            if (c == '/' && i + 1 < n) {
                char d = s.charAt(i + 1);
                if (d == '/') {
                    int end = s.indexOf('\n', i);
                    if (end < 0) end = n;
                    mark(e, i, end, Theme.SYN_COMMENT);
                    i = end;
                    continue;
                }
                if (d == '*') {
                    int end = s.indexOf("*/", i + 2);
                    end = end < 0 ? n : end + 2;
                    mark(e, i, end, Theme.SYN_COMMENT);
                    i = end;
                    continue;
                }
            }

            if (c == '"' || c == '\'') {
                int end = quotedEnd(s, i, n);
                mark(e, i, end, Theme.SYN_STRING);
                i = end;
                continue;
            }

            if (c == '@' && i + 1 < n && Character.isJavaIdentifierStart(s.charAt(i + 1))) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(s.charAt(j))) j++;
                mark(e, i, j, Theme.SYN_ANNOT);
                i = j;
                continue;
            }

            if (c >= '0' && c <= '9') {
                int j = i + 1;
                while (j < n) {
                    char d = s.charAt(j);
                    if (Character.isLetterOrDigit(d) || d == '.' || d == '_') j++;
                    else break;
                }
                mark(e, i, j, Theme.SYN_NUMBER);
                i = j;
                continue;
            }

            if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(s.charAt(j))) j++;
                if (kw.contains(s.substring(i, j))) {
                    mark(e, i, j, Theme.SYN_KEYWORD);
                } else if (Character.isUpperCase(c) && j - i >= 2) {
                    mark(e, i, j, Theme.SYN_TYPE);
                }
                i = j;
                continue;
            }

            i++;
        }
    }

    /* ============================ XML ============================ */

    private static boolean isXmlName(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == ':' || c == '.';
    }

    private static void scanXml(Spannable e, String s, int n) {
        int i = 0;
        while (i < n) {
            if (s.startsWith("<!--", i)) {
                int end = s.indexOf("-->", i + 4);
                end = end < 0 ? n : end + 3;
                mark(e, i, end, Theme.SYN_COMMENT);
                i = end;
                continue;
            }
            if (s.charAt(i) != '<') {
                i++;
                continue;
            }

            int gt = s.indexOf('>', i);
            if (gt < 0) gt = n;

            int j = i + 1;
            if (j < gt && (s.charAt(j) == '/' || s.charAt(j) == '?' || s.charAt(j) == '!')) j++;
            int nameStart = j;
            while (j < gt && isXmlName(s.charAt(j))) j++;
            if (j > nameStart) mark(e, nameStart, j, Theme.SYN_TAG);

            while (j < gt) {
                char c = s.charAt(j);
                if (c == '"' || c == '\'') {
                    int q = s.indexOf(c, j + 1);
                    if (q < 0 || q > gt) q = gt - 1;
                    mark(e, j, q + 1, Theme.SYN_STRING);
                    j = q + 1;
                } else if (isXmlName(c)) {
                    int a = j;
                    while (j < gt && isXmlName(s.charAt(j))) j++;
                    int k = j;
                    while (k < gt && Character.isWhitespace(s.charAt(k))) k++;
                    if (k < gt && s.charAt(k) == '=') mark(e, a, j, Theme.SYN_ATTR);
                } else {
                    j++;
                }
            }
            i = gt + 1;
        }
    }

    /* ============================ Shell ============================ */

    private static void scanShell(Spannable e, String s, int n) {
        int i = 0;
        boolean lineStart = true;
        while (i < n) {
            char c = s.charAt(i);

            if (c == '\n') {
                lineStart = true;
                i++;
                continue;
            }
            if (lineStart && (c == ' ' || c == '\t')) {
                i++;
                continue;
            }

            /* # 只有出现在词首才是注释 */
            if (c == '#' && lineStart) {
                int end = s.indexOf('\n', i);
                if (end < 0) end = n;
                mark(e, i, end, Theme.SYN_COMMENT);
                i = end;
                continue;
            }
            lineStart = false;

            if (c == '"' || c == '\'') {
                int end = quotedEnd(s, i, n);
                mark(e, i, end, Theme.SYN_STRING);
                i = end;
                continue;
            }

            if (c == '$') {
                int j = i + 1;
                if (j < n && s.charAt(j) == '{') {
                    int close = s.indexOf('}', j);
                    j = close < 0 ? n : close + 1;
                } else {
                    while (j < n && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                }
                if (j > i + 1) mark(e, i, j, Theme.SYN_ANNOT);
                i = j;
                continue;
            }

            if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(s.charAt(j))) j++;
                if (SHELL_KW.contains(s.substring(i, j))) mark(e, i, j, Theme.SYN_KEYWORD);
                i = j;
                continue;
            }

            i++;
        }
    }

    /* ============================ properties ============================ */

    private static void scanProps(Spannable e, String s, int n) {
        int i = 0;
        boolean lineStart = true;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                lineStart = true;
                i++;
                continue;
            }
            if (lineStart && (c == ' ' || c == '\t')) {
                i++;
                continue;
            }
            if (lineStart && (c == '#' || c == '!')) {
                int end = s.indexOf('\n', i);
                if (end < 0) end = n;
                mark(e, i, end, Theme.SYN_COMMENT);
                i = end;
                continue;
            }
            if (lineStart) {
                int eq = i;
                while (eq < n && s.charAt(eq) != '=' && s.charAt(eq) != '\n' && s.charAt(eq) != ':') eq++;
                mark(e, i, eq, Theme.SYN_ATTR);
                lineStart = false;
                i = eq;
                continue;
            }
            i++;
        }
    }

    /* ============================ Markdown ============================ */

    private static void scanMarkdown(Spannable e, String s, int n) {
        int i = 0;
        boolean fence = false;
        while (i < n) {
            int nl = s.indexOf('\n', i);
            int lineEnd = nl < 0 ? n : nl;
            String line = s.substring(i, lineEnd);
            String t = line.trim();

            if (t.startsWith("```")) {
                mark(e, i, lineEnd, Theme.SYN_COMMENT);
                fence = !fence;
            } else if (fence) {
                mark(e, i, lineEnd, Theme.SYN_STRING);
            } else if (t.startsWith("#")) {
                mark(e, i, lineEnd, Theme.SYN_KEYWORD);
            } else if (t.startsWith(">")) {
                mark(e, i, lineEnd, Theme.SYN_COMMENT);
            } else {
                /* 行内 `code` 与 **粗体** */
                int k = i;
                while (k < lineEnd) {
                    char c = s.charAt(k);
                    if (c == '`') {
                        int close = s.indexOf('`', k + 1);
                        if (close > 0 && close < lineEnd) {
                            mark(e, k, close + 1, Theme.SYN_STRING);
                            k = close + 1;
                            continue;
                        }
                    }
                    k++;
                }
            }
            i = lineEnd + 1;
        }
    }

    /* ============================ 工具 ============================ */

    private static void mark(Spannable e, int start, int end, int color) {
        if (end <= start || start < 0) return;
        e.setSpan(new SynSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** 从 i 处的引号扫到闭合引号之后；支持 \ 转义，遇到换行就停（不跨行） */
    private static int quotedEnd(String s, int i, int n) {
        char q = s.charAt(i);
        int j = i + 1;
        while (j < n) {
            char c = s.charAt(j);
            if (c == '\\') {
                j += 2;
                continue;
            }
            if (c == q) return j + 1;
            if (c == '\n') return j;
            j++;
        }
        return n;
    }
}
