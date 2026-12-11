/*
 * pty.c —— 伪终端（pseudo terminal）JNI 层
 *
 * 为什么一定要 pty：
 *   普通 ProcessBuilder 把命令塞给管道，子进程的 stdin/stdout 不是 tty，
 *   于是 bash 不进入交互模式（没有提示符、没有补全、没有行编辑），
 *   Ctrl-C 只是往管道里写一个 0x03 字节，没有人把它变成 SIGINT。
 *   pty 让子进程相信自己就在终端里：bash 自动开交互模式，^C 由内核转成
 *   SIGINT 发给前台进程组，vim / top / less 这些全屏程序也能正常工作。
 *
 * 标准调用顺序：
 *   posix_openpt → grantpt → unlockpt → ptsname 拿到从设备路径
 *   → fork → 子进程 setsid 自立会话、打开从设备、TIOCSCTTY 抢控制终端
 *   → dup2 三路 → chdir → execve
 *
 * 铁律：fork 之后、execve 之前只能调 async-signal-safe 的系统调用。
 * 那时父进程可能正持有 libc 的 malloc 锁，子进程里任何 malloc/printf 都可能死锁。
 * 所以 argv/envp 全部在 fork 之前准备好，子进程里只做 syscall。
 */
#include <jni.h>

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

/* ============================ 工具 ============================ */

static void throw_io(JNIEnv *env, const char *what) {
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls == NULL) return;  /* FindClass 已经抛过异常 */
    char msg[256];
    snprintf(msg, sizeof msg, "%s: %s", what, strerror(errno));
    (*env)->ThrowNew(env, cls, msg);
}

/* String[] → malloc 的 char**，末尾补 NULL */
static char **to_c_array(JNIEnv *env, jobjectArray array) {
    if (array == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, array);
    char **out = (char **) calloc((size_t) n + 1, sizeof(char *));
    if (out == NULL) return NULL;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, array, i);
        if (s != NULL) {
            const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
            if (utf != NULL) {
                out[i] = strdup(utf);
                (*env)->ReleaseStringUTFChars(env, s, utf);
            }
            (*env)->DeleteLocalRef(env, s);
        }
    }
    return out;
}

static void free_c_array(char **a) {
    if (a == NULL) return;
    for (char **p = a; *p != NULL; p++) free(*p);
    free(a);
}

/*
 * 起一个 pty 会话。成功返回 master fd 并写 *pid_out；
 * 失败返回 -1，errno 说明原因。
 */
static int start_pty(char *const argv[], char *const envp[], const char *cwd,
                     int rows, int cols, pid_t *pid_out) {
    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0) return -1;

    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        int e = errno;
        close(master);
        errno = e;
        return -1;
    }

    /* 从设备路径要在 fork 之前拿到（ptsname 不是 async-signal-safe） */
    char slave_name[128];
    if (ptsname_r(master, slave_name, sizeof slave_name) != 0) {
        int e = errno;
        close(master);
        errno = e;
        return -1;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof ws);
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    ioctl(master, TIOCSWINSZ, &ws);

    pid_t pid = fork();
    if (pid < 0) {
        int e = errno;
        close(master);
        errno = e;
        return -1;
    }

    if (pid == 0) {
        /* ---------------- 子进程：只碰 syscall ---------------- */
        setsid();  /* 脱离父进程的会话，成为新会话首进程（否则 TIOCSCTTY 会失败） */
        int slave = open(slave_name, O_RDWR);
        if (slave < 0) _exit(126);
        ioctl(slave, TIOCSCTTY, 0);  /* 抢下控制终端，作业控制才成立 */
        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);
        close(master);
        if (cwd != NULL && cwd[0] != '\0') chdir(cwd);

        execve(argv[0], argv, envp != NULL ? envp : environ);

        /* execve 失败：把原因写到终端上，别让用户面对一片空白 */
        const char *m1 = "termide: 无法启动 ";
        const char *m2 = "（execve 失败，检查路径与可执行权限）\n";
        write(STDERR_FILENO, m1, strlen(m1));
        write(STDERR_FILENO, argv[0], strlen(argv[0]));
        write(STDERR_FILENO, m2, strlen(m2));
        _exit(127);
    }

    *pid_out = pid;
    return master;
}

/* ============================ JNI ============================ */

/* 返回 int[]{ masterFd, pid } */
JNIEXPORT jintArray JNICALL
Java_com_apkbuilder_studio_terminal_Pty_createSubprocess(JNIEnv *env, jclass clazz,
                                               jobjectArray argv, jobjectArray envp,
                                               jstring cwd, jint rows, jint cols) {
    (void) clazz;

    char **c_argv = to_c_array(env, argv);
    char **c_envp = to_c_array(env, envp);
    const char *c_cwd = (cwd != NULL) ? (*env)->GetStringUTFChars(env, cwd, NULL) : NULL;

    jintArray result = NULL;
    pid_t pid = -1;
    int master = -1;

    if (c_argv == NULL || c_argv[0] == NULL) {
        errno = EINVAL;
        throw_io(env, "空的 argv");
        goto done;
    }

    master = start_pty(c_argv, c_envp, c_cwd, (int) rows, (int) cols, &pid);
    if (master < 0) {
        throw_io(env, "创建 pty 失败");
        goto done;
    }

    result = (*env)->NewIntArray(env, 2);
    if (result != NULL) {
        jint values[2] = { (jint) master, (jint) pid };
        (*env)->SetIntArrayRegion(env, result, 0, 2, values);
    } else {
        close(master);  /* OOM，别漏 fd */
    }

done:
    if (cwd != NULL) (*env)->ReleaseStringUTFChars(env, cwd, c_cwd);
    free_c_array(c_envp);
    free_c_array(c_argv);
    return result;
}

/* 尺寸变化：内核据此给前台进程组发 SIGWINCH，全屏程序重绘 */
JNIEXPORT void JNICALL
Java_com_apkbuilder_studio_terminal_Pty_setWindowSize(JNIEnv *env, jclass clazz,
                                            jint fd, jint rows, jint cols) {
    (void) env; (void) clazz;
    if (fd < 0 || rows <= 0 || cols <= 0) return;
    struct winsize ws;
    memset(&ws, 0, sizeof ws);
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    ioctl(fd, TIOCSWINSZ, &ws);
}

/* 阻塞等子进程结束，返回退出码（被信号杀死时 128 + signal） */
JNIEXPORT jint JNICALL
Java_com_apkbuilder_studio_terminal_Pty_waitFor(JNIEnv *env, jclass clazz, jint pid) {
    (void) env; (void) clazz;
    int status = 0;
    for (;;) {
        pid_t r = waitpid((pid_t) pid, &status, 0);
        if (r < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        break;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

/* 让子进程组收到指定信号（比如从菜单里"强制结束"时发 SIGHUP） */
JNIEXPORT void JNICALL
Java_com_apkbuilder_studio_terminal_Pty_killProcessGroup(JNIEnv *env, jclass clazz, jint pid, jint sig) {
    (void) env; (void) clazz;
    if (pid > 0) kill(-(pid_t) pid, sig);
}

/* ============================ 注册 ============================ */

/*
 * 上面四个符号名里写死了包名（Java_<包名>_<类名>_<方法名>）。改包名忘了改它们，
 * 症状就是「一点终端图标就闪退」：
 *
 *   UnsatisfiedLinkError: No implementation found for int[]
 *       com.apkbuilder.studio.terminal.Pty.createSubprocess(...)
 *
 * 所以这里再用 RegisterNatives 兜一层：类名只出现在下面这一个字符串里，
 * 以后换包名改这一行就够。注册失败（比如签名写错）不返回 JNI_ERR，
 * 让 VM 退回按符号名查找，至少不会整个库加载失败。
 */
static const JNINativeMethod PTY_METHODS[] = {
        {"createSubprocess", "([Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;II)[I",
                (void *) Java_com_apkbuilder_studio_terminal_Pty_createSubprocess},
        {"setWindowSize", "(III)V",
                (void *) Java_com_apkbuilder_studio_terminal_Pty_setWindowSize},
        {"waitFor", "(I)I",
                (void *) Java_com_apkbuilder_studio_terminal_Pty_waitFor},
        {"killProcessGroup", "(II)V",
                (void *) Java_com_apkbuilder_studio_terminal_Pty_killProcessGroup},
};

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) return JNI_VERSION_1_6;

    jclass cls = (*env)->FindClass(env, "com/apkbuilder/studio/terminal/Pty");
    if (cls != NULL) {
        (*env)->RegisterNatives(env, cls, PTY_METHODS,
                                (jint) (sizeof(PTY_METHODS) / sizeof(PTY_METHODS[0])));
        (*env)->DeleteLocalRef(env, cls);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return JNI_VERSION_1_6;
}
