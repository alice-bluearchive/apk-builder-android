package com.apkbuilder.studio.terminal;

/**
 * 伪终端 JNI 的 Java 侧入口。
 * 实现在 app/src/main/cpp/pty.c。
 */
public final class Pty {

    static {
        System.loadLibrary("pty");
    }

    private Pty() {
    }

    /**
     * 起一个 pty 会话。
     *
     * @return int[]{ masterFd, pid }
     */
    public static native int[] createSubprocess(String[] argv, String[] envp,
                                               String cwd, int rows, int cols) throws java.io.IOException;

    /** 视口尺寸变化：内核会给前台进程组发 SIGWINCH */
    public static native void setWindowSize(int fd, int rows, int cols);

    /** 阻塞等子进程退出，返回退出码（被信号杀死时为 128 + signal） */
    public static native int waitFor(int pid);

    /** 给整个前台进程组发信号（SIGHUP=1, SIGTERM=15, SIGKILL=9） */
    public static native void killProcessGroup(int pid, int sig);
}
