package com.apkbuilder.studio.git;

import java.util.ArrayList;
import java.util.List;

/** 提交日志的一行 */
public final class GitCommit {

    public final String hash;
    public final String author;
    public final String time;
    public final String subject;

    public GitCommit(String hash, String author, String time, String subject) {
        this.hash = hash;
        this.author = author;
        this.time = time;
        this.subject = subject;
    }

    /**
     * 解析 {@code log --pretty=format:%h%x1f%an%x1f%ad%x1f%s%x1e}。
     * 用 0x1f 分隔字段、0x1e 分隔记录，提交信息里出现任何常见字符都不会串行。
     */
    public static List<GitCommit> parse(String out) {
        List<GitCommit> list = new ArrayList<>();
        if (out == null || out.isEmpty()) return list;
        for (String rec : out.split("\u001e")) {
            String s = rec.trim();
            if (s.isEmpty()) continue;
            String[] f = s.split("\u001f");
            if (f.length < 4) continue;
            list.add(new GitCommit(f[0], f[1], f[2], f[3]));
        }
        return list;
    }
}
