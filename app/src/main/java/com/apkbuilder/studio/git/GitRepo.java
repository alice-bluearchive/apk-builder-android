package com.apkbuilder.studio.git;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Git 仓库上的一层薄封装：只负责拼命令、解析结果，不碰 UI */
public final class GitRepo {

    private final GitRunner git;

    public GitRepo(GitRunner git) {
        this.git = git;
    }

    public File root() {
        return git.cwd();
    }

    public boolean isRepo() {
        return new File(git.cwd(), ".git").exists();
    }

    public GitRunner.Result init() {
        GitRunner.Result r = git.run("init", "-b", "main");
        if (!r.ok()) r = git.run("init");
        return r;
    }

    /** 当前分支名；空仓库（还没提交）也能拿到，detached 时退回短 hash */
    public String branch() {
        GitRunner.Result r = git.run("symbolic-ref", "--short", "-q", "HEAD");
        if (r.ok() && !r.out.trim().isEmpty()) return r.out.trim();
        r = git.run("rev-parse", "--short", "HEAD");
        return r.ok() ? r.out.trim() : "";
    }

    public boolean hasCommits() {
        return git.run("rev-parse", "--verify", "-q", "HEAD").ok();
    }

    public List<GitChange> changes() {
        GitRunner.Result r = git.run("status", "--porcelain=v1", "-z",
                "--untracked-files=all");
        if (!r.ok()) return new ArrayList<>();
        return GitChange.parse(r.out);
    }

    public List<GitCommit> log(int n) {
        GitRunner.Result r = git.run("log", "-n", String.valueOf(n),
                "--date=format:%m-%d %H:%M",
                "--pretty=format:%h\u001f%an\u001f%ad\u001f%s\u001e");
        if (!r.ok()) return new ArrayList<>();
        return GitCommit.parse(r.out);
    }

    /** 工作区 vs 暂存区 / 暂存区 vs HEAD 的 unified diff */
    public String diff(GitChange c) {
        if (c.code == '?') return untrackedDiff(new File(root(), c.path));
        GitRunner.Result r = c.staged
                ? git.run("diff", "--cached", "--no-color", "--", c.path)
                : git.run("diff", "--no-color", "--", c.path);
        if (!r.ok()) return r.message();
        if (r.out.trim().isEmpty()) {
            return c.staged ? "（暂存区与 HEAD 没有差异）" : "（工作区与暂存区没有差异）";
        }
        return r.out;
    }

    /** 未跟踪文件没有 diff 可看，把它整个当成「新增」渲染 */
    private static String untrackedDiff(File f) {
        if (!f.isFile()) return "（不是普通文件，无法预览）";
        StringBuilder sb = new StringBuilder();
        sb.append("新文件：").append(f.getName()).append('\n');
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                if (n++ >= 2000) {
                    sb.append("…（文件太长，只显示前 2000 行）\n");
                    break;
                }
                sb.append('+').append(line).append('\n');
            }
        } catch (Exception e) {
            return "（读取失败：" + e.getMessage() + "）";
        }
        return sb.toString();
    }

    public GitRunner.Result addAll() {
        return git.run("add", "-A");
    }

    public GitRunner.Result add(String path) {
        return git.run("add", "--", path);
    }

    public GitRunner.Result unstage(String path) {
        return git.run("reset", "-q", "--", path);
    }

    /** 丢弃工作区修改（已跟踪文件） */
    public GitRunner.Result checkoutFile(String path) {
        return git.run("checkout", "--", path);
    }

    public GitRunner.Result commit(String message) {
        return git.run("commit", "-m", message);
    }

    public List<String> branches() {
        List<String> out = new ArrayList<>();
        GitRunner.Result r = git.run("branch", "--format=%(refname:short)");
        if (!r.ok()) return out;
        for (String s : r.out.split("\n")) {
            s = s.trim();
            if (!s.isEmpty() && !s.startsWith("(")) out.add(s);
        }
        return out;
    }

    public GitRunner.Result checkout(String branch) {
        return git.run("checkout", branch);
    }

    public GitRunner.Result createBranch(String branch) {
        return git.run("checkout", "-b", branch);
    }

    public GitRunner.Result deleteBranch(String branch) {
        return git.run("branch", "-d", branch);
    }

    public String remote() {
        GitRunner.Result r = git.run("remote", "get-url", "origin");
        return r.ok() ? r.out.trim() : "";
    }

    public GitRunner.Result setRemote(String url) {
        if (url == null || url.trim().isEmpty()) {
            return git.run("remote", "remove", "origin");
        }
        String u = url.trim();
        if (!remote().isEmpty()) return git.run("remote", "set-url", "origin", u);
        return git.run("remote", "add", "origin", u);
    }

    /** 提交数，用于「还没有任何提交」的提示 */
    public int commitCount() {
        GitRunner.Result r = git.run("rev-list", "--count", "HEAD");
        if (!r.ok()) return 0;
        try {
            return Integer.parseInt(r.out.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
