package com.apkbuilder.studio.git;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 跑内置用户态里的 {@code bin/git}。
 *
 * 为什么不是 JGit：这个 App 的构建链是「零第三方依赖 + 手机上离线 gradle」，
 * 多一个 jar 就要往 m2.zip 里塞一份闭包，还会和 Android 的 java.nio 打架。
 * 而用户态里本来就带着 Termux 官方的 git 包（libgit.so），功能完整、行为和桌面一致，
 * 解析它的 --porcelain 输出比自己去实现 pack/index 靠谱得多。
 *
 * https:// 走的是同一个包里自带的 git-remote-http（libgit_remote_http.so）——
 * 它自带 libcurl + openssl 4，所以 clone/push 直接能用；exec 路径靠
 * Bootstrap 里的 GIT_EXEC_PATH 指到 $PREFIX/libexec/git-core。
 */
public final class GitRunner {

    public static final class Result {
        public final int code;
        public final String out;
        public final String err;

        Result(int code, String out, String err) {
            this.code = code;
            this.out = out;
            this.err = err;
        }

        public boolean ok() {
            return code == 0;
        }

        /** 出错时给用户看的一句话 */
        public String message() {
            String s = err != null && !err.trim().isEmpty() ? err.trim() : out.trim();
            if (s.isEmpty()) s = "git 退出码 " + code;
            return s;
        }
    }

    private final File cwd;
    private final String gitBin;
    private final Map<String, String> env;
    private final String userName;
    private final String userEmail;

    public GitRunner(File cwd, String gitBin, String[] baseEnv, String userName, String userEmail) {
        this.cwd = cwd;
        this.gitBin = gitBin;
        this.userName = userName;
        this.userEmail = userEmail;
        this.env = new HashMap<>();
        if (baseEnv != null) {
            for (String kv : baseEnv) {
                int i = kv.indexOf('=');
                if (i > 0) env.put(kv.substring(0, i), kv.substring(i + 1));
            }
        }
        /* 没有终端可问，任何凭据交互都直接失败，别把 UI 卡死 */
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_ASKPASS", "echo");
        env.put("GIT_PAGER", "cat");
        env.put("PAGER", "cat");
        /* 英文输出，便于解析 "nothing to commit" 之类；提交信息本身是 UTF-8 不受影响 */
        env.put("LC_ALL", "C");
        env.put("LANG", "C");
        /* 别让 git 去读系统级配置（用户态里也没有） */
        env.put("GIT_CONFIG_NOSYSTEM", "1");
    }

    public File cwd() {
        return cwd;
    }

    public Result run(String... args) {
        return run(30, args);
    }

    public Result run(int timeoutSec, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(gitBin);
        cmd.add("--no-pager");
        cmd.add("-C");
        cmd.add(cwd.getAbsolutePath());
        cmd.add("-c");
        cmd.add("core.quotepath=false");
        cmd.add("-c");
        cmd.add("color.ui=false");
        cmd.add("-c");
        cmd.add("advice.detachedHead=false");
        /*
         * /sdcard 走 FUSE，文件的 uid 和 App 不一定对得上；git 2.35+ 会因此报
         * "detected dubious ownership in repository" 直接罢工。工程目录是用户自己
         * 挑的，这里放开所有权检查。
         */
        cmd.add("-c");
        cmd.add("safe.directory=*");
        if (userName != null && !userName.isEmpty()) {
            cmd.add("-c");
            cmd.add("user.name=" + userName);
        }
        if (userEmail != null && !userEmail.isEmpty()) {
            cmd.add("-c");
            cmd.add("user.email=" + userEmail);
        }
        cmd.addAll(Arrays.asList(args));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(cwd);
        pb.environment().clear();
        pb.environment().putAll(env);

        Process p = null;
        try {
            p = pb.start();
            p.getOutputStream().close();

            final Process proc = p;
            final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            Thread errReader = new Thread(() -> copy(proc.getErrorStream(), errBuf), "git-err");
            errReader.setDaemon(true);
            errReader.start();

            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            copy(p.getInputStream(), outBuf);

            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroy();
                return new Result(-1, outBuf.toString("UTF-8"), "git 超时（" + timeoutSec + "s）");
            }
            errReader.join(1000);
            return new Result(p.exitValue(), outBuf.toString("UTF-8"),
                    errBuf.toString("UTF-8"));
        } catch (Exception e) {
            if (p != null) p.destroy();
            return new Result(-1, "", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) {
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (IOException ignored) {
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** 从任意子目录往上找 .git（目录或文件，兼容 worktree） */
    public static File findRepoRoot(File start) {
        File d = start;
        for (int i = 0; i < 24 && d != null; i++) {
            if (new File(d, ".git").exists()) return d;
            d = d.getParentFile();
        }
        return null;
    }
}
