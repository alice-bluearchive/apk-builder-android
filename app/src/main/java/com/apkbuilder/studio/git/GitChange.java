package com.apkbuilder.studio.git;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 一条工作区变更。
 *
 * {@code code} 是给 UI 显示的单字母：M 改 / A 加 / D 删 / R 改名 / ? 未跟踪 / U 冲突。
 * 同一个文件既可能有一条 staged 又有一条 unstaged（"MM"），列表里就出现两次 ——
 * 和 Android Studio 的 Local Changes 一致。
 */
public final class GitChange {

    public final String path;
    public final char code;
    public final boolean staged;

    public GitChange(String path, char code, boolean staged) {
        this.path = path;
        this.code = code;
        this.staged = staged;
    }

    public String name() {
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }

    public String dir() {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    /** git status --porcelain=v1 -z 的解析 */
    public static List<GitChange> parse(String out) {
        List<GitChange> list = new ArrayList<>();
        if (out == null || out.isEmpty()) return list;
        String[] parts = out.split("\u0000");
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i];
            if (s.length() < 4) continue;
            char x = s.charAt(0);
            char y = s.charAt(1);
            String path = s.substring(3);
            /* 改名/复制在 -z 下把原路径放在下一个 token 里，得跳掉 */
            if (x == 'R' || x == 'C' || y == 'R' || y == 'C') i++;

            if (x == '?') {
                list.add(new GitChange(path, '?', false));
                continue;
            }
            if (x == '!') continue;
            if (isUnmerged(x, y)) {
                list.add(new GitChange(path, 'U', false));
                continue;
            }
            if (x != ' ' && x != 0) list.add(new GitChange(path, letter(x), true));
            if (y != ' ' && y != 0) list.add(new GitChange(path, letter(y), false));
        }
        return list;
    }

    private static boolean isUnmerged(char x, char y) {
        return x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D');
    }

    private static char letter(char c) {
        switch (c) {
            case 'M':
                return 'M';
            case 'A':
                return 'A';
            case 'D':
                return 'D';
            case 'R':
                return 'R';
            case 'C':
                return 'C';
            case 'T':
                return 'T';
            default:
                return 'M';
        }
    }

    public static int colorOf(char code) {
        switch (code) {
            case 'A':
                return com.apkbuilder.studio.ui.Theme.GIT_ADD;
            case 'D':
                return com.apkbuilder.studio.ui.Theme.GIT_DEL;
            case '?':
                return com.apkbuilder.studio.ui.Theme.GIT_UNTRACKED;
            case 'U':
                return com.apkbuilder.studio.ui.Theme.GIT_CONFLICT;
            case 'R':
                return com.apkbuilder.studio.ui.Theme.GIT_RENAME;
            default:
                return com.apkbuilder.studio.ui.Theme.GIT_MOD;
        }
    }

    public static String labelOf(char code) {
        switch (code) {
            case 'A':
                return "新增";
            case 'D':
                return "删除";
            case '?':
                return "未跟踪";
            case 'U':
                return "冲突";
            case 'R':
                return "改名";
            default:
                return "修改";
        }
    }

    public static File fileOf(File repo, String path) {
        return new File(repo, path);
    }
}
