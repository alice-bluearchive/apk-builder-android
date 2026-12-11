package com.apkbuilder.studio.terminal;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;

/**
 * 一条终端会话：pty 主设备 + 读写线程 + 退出监听。
 *
 * 读线程把 master fd 上的字节流喂给 {@link TerminalEmulator}，
 * 写线程（其实是调用方线程直接 write，pty 是线程安全的）把按键送进去。
 */
public final class TerminalSession {

    public interface Listener {
        /** 有新输出，UI 该重绘了（在读线程里被调用） */
        void onOutput();

        /** 子进程结束 */
        void onExit(int exitCode);
    }

    private final int fd;
    private final ParcelFileDescriptor pfd;
    private final FileDescriptor fdesc;
    private final int pid;
    private final TerminalEmulator emu;
    private volatile Listener listener;
    private volatile boolean closed;

    private TerminalSession(int fd, int pid, TerminalEmulator emu) {
        this.fd = fd;
        /* Os.read/write 要的是 FileDescriptor，adoptFd 把这个裸 fd 接管过来 */
        this.pfd = ParcelFileDescriptor.adoptFd(fd);
        this.fdesc = pfd.getFileDescriptor();
        this.pid = pid;
        this.emu = emu;
    }

    public static TerminalSession start(String[] argv, String[] envp, String cwd,
                                        TerminalEmulator emu) throws IOException {
        int[] pair = Pty.createSubprocess(argv, envp, cwd, emu.getRows(), emu.getCols());
        if (pair == null || pair.length != 2) throw new IOException("创建 pty 失败");

        final TerminalSession s = new TerminalSession(pair[0], pair[1], emu);
        emu.setResponder(s::write);  /* DSR 之类的查询要回话，比如 \e[6n */

        Thread reader = new Thread(s::readLoop, "term-reader");
        reader.setDaemon(true);
        reader.start();

        Thread waiter = new Thread(s::waitLoop, "term-waiter");
        waiter.setDaemon(true);
        waiter.start();
        return s;
    }

    public int getPid() {
        return pid;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    private void readLoop() {
        byte[] buf = new byte[16384];
        try {
            while (!closed) {
                int n = Os.read(fdesc, buf, 0, buf.length);
                if (n <= 0) break;
                emu.append(buf, n);
                Listener l = listener;
                if (l != null) l.onOutput();
            }
        } catch (InterruptedIOException e) {
            /* 被信号打断：读线程继续等 */
        } catch (ErrnoException e) {
            /* EIO 是 pty 主设备在子进程全部退出后的正常表现，不当错误 */
        }
    }

    private void waitLoop() {
        int code = Pty.waitFor(pid);
        closed = true;
        Listener l = listener;
        if (l != null) l.onExit(code);
    }

    public void write(String s) {
        if (s == null || s.isEmpty()) return;
        write(s.getBytes(StandardCharsets.UTF_8));
    }

    public void write(byte[] data) {
        if (closed || data == null || data.length == 0) return;
        /* pty 的 write 不保证一次写完（缓冲区满会少写），必须循环 */
        int off = 0;
        try {
            while (off < data.length) {
                int n = Os.write(fdesc, data, off, data.length - off);
                if (n <= 0) break;
                off += n;
            }
        } catch (ErrnoException | InterruptedIOException e) {
            /* 子进程已死，忽略 */
        }
    }

    public void resize(int rows, int cols) {
        if (!closed) Pty.setWindowSize(fd, rows, cols);
    }

    /** shell 还活着吗（用户敲 exit 或者被终止之后就是 false） */
    public boolean isAlive() {
        return !closed;
    }

    /** 主动结束：先 SIGHUP，进程组里的前台进程一起收 */
    public void hangup() {
        if (!closed) Pty.killProcessGroup(pid, 1);
    }

    public void close() {
        closed = true;
        try {
            pfd.close();
        } catch (IOException ignored) {
        }
    }
}
