/*
 * java_shim.c —— App 内 JVM 启动器（替代 OpenJDK 自带的 bin/java launcher）
 *
 * 为什么需要它：
 *   Termux 的 bin/java 只是个 6KB 的 ELF 壳，真正的逻辑在 libjli.so 里，而 libjli
 *   用 readlink("/proc/self/exe") 推算 java.home（= exe 目录的上一级）。
 *   在 App 里只能从 nativeLibraryDir 执行 ELF，于是 /proc/self/exe 永远是
 *   /data/app/.../lib/arm64/xxx.so，推算出的 home 也就永远是错的 ——
 *   libjli 找不到 <home>/lib/jvm.cfg 和 <home>/lib/modules，JVM 起不来。
 *
 *   这里绕开 libjli：自己 dlopen libjvm.so，用 -Djava.home 显式告诉 HotSpot
 *   运行时位置，然后直接调 JNI_CreateJavaVM。
 *
 * 按 argv[0] 分发，usr/bin/{java,javac,gradle} 都指向这一个二进制：
 *   java   → 起 JVM 跑主类
 *   javac  → 起 JVM 跑 JavacMain（aptools.jar）
 *   gradle → exec bash <GRADLE_HOME>/bin/gradle
 *            （Gradle 的 shell 脚本在 data 目录，targetSdk>=29 不能直接 exec，
 *              只能交给 bash 读进来；脚本最后 exec "$JAVACMD" 又回到本程序的
 *              java 分支，环境变量一路继承）
 *
 * 编译：
 *   $NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang \
 *     --target=aarch64-linux-android21 -O2 -fPIE -pie \
 *     -o app/src/main/jniLibs/arm64-v8a/libjava_shim.so java_shim.c -ldl
 */

#include <jni.h>
#include <errno.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#ifdef _WIN32
/* 仅用于本机验证 shim 逻辑（Windows 上编译成 exe 跑一遍），APK 里用不到 */
#include <windows.h>
#define LIB_SUBDIR "bin"
#define JVM_REL    "bin/server/jvm.dll"
#define PATH_SEP   ';'
#else
#include <dlfcn.h>
#include <sys/wait.h>
#define LIB_SUBDIR "lib"
#define JVM_REL    "lib/server/libjvm.so"
#define PATH_SEP   ':'
#endif

#ifdef _WIN32
static void *shim_open(const char *path) { return (void *) LoadLibraryA(path); }
static void *shim_sym(void *h, const char *n) { return (void *) GetProcAddress((HMODULE) h, n); }
static const char *shim_err(void) { return "LoadLibrary failed"; }
#else
static void *shim_open(const char *path) { return dlopen(path, RTLD_NOW | RTLD_GLOBAL); }
static void *shim_sym(void *h, const char *n) { return dlsym(h, n); }
static const char *shim_err(void) { return dlerror(); }
#endif

#define MAX_OPTS 512

#ifndef DEFAULT_JAVA_HOME
#define DEFAULT_JAVA_HOME "/data/user/0/com.apkbuilder.studio/files/jre"
#endif

/*
 * JAVA_HOME 没设时的兜底：$HOME 是 <files>/home，往上一级就是 <files>，
 * 内置 JDK 在 <files>/jre。这么算不必把包名写死在 .so 里 —— 写死的话
 * 一换包名，路径就指到上一个 App 的私有目录去了。
 */
static const char *derive_java_home(void) {
    static char buf[512];
    const char *h = getenv("HOME");
    if (h == NULL || *h == '\0') return DEFAULT_JAVA_HOME;
    const char *slash = strrchr(h, '/');
    if (slash == NULL) return DEFAULT_JAVA_HOME;
    size_t n = (size_t) (slash - h);
    if (n + 5 > sizeof buf) return DEFAULT_JAVA_HOME;
    memcpy(buf, h, n);
    memcpy(buf + n, "/jre", 5);
    return buf;
}

static void logmsg(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
}

/* 定义在文件末尾（JNI 那块之后），main 与 launch_java 都要用 */
static void disable_heap_pointer_tagging(const char *where);

/* ---------------- 小工具 ---------------- */

typedef struct {
    char **v;
    int n, cap;
} StrVec;

static void sv_push(StrVec *s, char *x) {
    if (s->n == s->cap) {
        s->cap = s->cap ? s->cap * 2 : 64;
        s->v = realloc(s->v, sizeof(char *) * s->cap);
    }
    s->v[s->n++] = x;
}

static char *xstrdup(const char *s) {
    char *r = strdup(s);
    if (!r) { logmsg("java_shim: 内存不足"); exit(1); }
    return r;
}

static char *join_path(const char *a, const char *b) {
    size_t n = strlen(a) + strlen(b) + 2;
    char *r = malloc(n);
    snprintf(r, n, "%s/%s", a, b);
    return r;
}

/*
 * @argfile 按 JDK 的规范解析：空白分词、单/双引号包裹。
 * 兼容 Gradle 那种「一行一个 classpath entry」的写法（path 里没空格时结果一样）。
 */
static void expand_into(StrVec *out, const char *arg, int depth);

static void tokenize_into(StrVec *out, const char *s, int depth) {
    size_t cap = 256, len = 0;
    char *buf = malloc(cap);
    char quote = 0;
    for (const char *p = s; ; p++) {
        char ch = *p;
        int sep = (ch == '\0') || (!quote && (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'));
        if (sep) {
            if (len) {
                buf[len] = '\0';
                expand_into(out, xstrdup(buf), depth);
                len = 0;
            }
            if (ch == '\0') break;
            continue;
        }
        if (!quote && (ch == '"' || ch == '\'')) { quote = ch; continue; }
        if (quote && ch == quote) { quote = 0; continue; }
        if (len + 2 > cap) { cap *= 2; buf = realloc(buf, cap); }
        buf[len++] = ch;
    }
    free(buf);
}

static void expand_argfile(StrVec *out, const char *path, int depth) {
    if (depth > 4) return;
    FILE *f = fopen(path, "r");
    if (!f) {
        logmsg("java_shim: 打不开参数文件 %s，按原样当普通参数", path);
        return;
    }
    fseek(f, 0, SEEK_END);
    long len = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (len <= 0 || len > 16 * 1024 * 1024) { fclose(f); return; }
    char *buf = malloc((size_t) len + 1);
    size_t got = fread(buf, 1, (size_t) len, f);
    buf[got] = '\0';
    fclose(f);
    tokenize_into(out, buf, depth);
    free(buf);
}

static void expand_into(StrVec *out, const char *arg, int depth) {
    if (arg[0] == '@' && arg[1] != '\0') {
        expand_argfile(out, arg + 1, depth);
        return;
    }
    sv_push(out, (char *) arg);
}

/* ---------------- 参数解析 ---------------- */

typedef struct {
    JavaVMOption opts[MAX_OPTS];
    int n;
    char *classpath;
    char *mainClass;
    char **appArgs;
    int appArgc;
    int wantInfo;
    /* 非 NULL 时加 --add-modules：jlink/jmod 这些工具的类在具名模块里，
       不解析模块的话 Class.forName 根本看不到 */
    const char *addModule;
} Ctx;

static void add_opt(Ctx *c, char *s) {
    if (c->n >= MAX_OPTS) {
        logmsg("java_shim: VM 参数超过 %d 个", MAX_OPTS);
        exit(1);
    }
    c->opts[c->n].optionString = s;
    c->opts[c->n].extraInfo = NULL;
    c->n++;
}

static int is_flag(const char *s) { return s[0] == '-' && s[1] != '\0'; }

static void parse(Ctx *c, StrVec *args) {
    for (int i = 1; i < args->n; i++) {
        char *a = args->v[i];

        if (!strcmp(a, "-cp") || !strcmp(a, "-classpath") || !strcmp(a, "--class-path")) {
            if (i + 1 < args->n) c->classpath = args->v[++i];
            continue;
        }
        if (!strncmp(a, "-classpath=", 11) || !strncmp(a, "--class-path=", 13)) {
            c->classpath = strchr(a, '=') + 1;
            continue;
        }
        if (!strcmp(a, "-version") || !strcmp(a, "--version") || !strcmp(a, "-showversion")) {
            c->wantInfo = 1;
            continue;
        }
        if (!strcmp(a, "-help") || !strcmp(a, "--help") || !strcmp(a, "-?") || !strcmp(a, "-h")) {
            c->wantInfo = 1;
            continue;
        }
        if (!strcmp(a, "-jar") || !strcmp(a, "-m") || !strcmp(a, "--module")) {
            logmsg("java_shim: %s 暂不支持，请改用 -classpath + 主类", a);
            exit(2);
        }
        if (is_flag(a)) {
            add_opt(c, a);
            continue;
        }
        c->mainClass = a;
        c->appArgs = &args->v[i + 1];
        c->appArgc = args->n - i - 1;
        return;
    }
}

/* ---------------- JVM ---------------- */

typedef jint (*CreateJavaVM_t)(JavaVM **, void **, void *);

static const char *base_name(const char *p) {
    const char *s = strrchr(p, '/');
#ifdef _WIN32
    const char *b = strrchr(p, '\\');
    if (b && (!s || b > s)) s = b;
#endif
    return s ? s + 1 : p;
}

/* 拼 "-Dkey=value"：classpath 动辄几十 KB，绝不能用固定缓冲区 */
static char *opt_kv(const char *key, const char *val) {
    size_t n = strlen(key) + strlen(val) + 2;
    char *r = malloc(n);
    if (!r) { logmsg("java_shim: 内存不足"); exit(1); }
    snprintf(r, n, "%s=%s", key, val);
    return r;
}

static int launch_java(Ctx *c, const char *home) {
    add_opt(c, opt_kv("-Djava.home", home));
    add_opt(c, opt_kv("-Dsun.boot.library.path", join_path(home, LIB_SUBDIR)));
    add_opt(c, opt_kv("-Djava.library.path", join_path(home, LIB_SUBDIR)));
    if (c->classpath && *c->classpath) add_opt(c, opt_kv("-Djava.class.path", c->classpath));
    /*
     * --add-modules 是 HotSpot 自己解析的（libjvm 里能搜到这个字面量），
     * 所以走 JNI_CreateJavaVM 也能生效。jlink 的类在 jdk.jlink 里，
     * 而这个模块默认不在 boot layer 的根集合里，不加就 Class.forName 不到。
     *
     * --add-exports 是多余的保险：JNI 本来就不做访问检查，但加上之后
     * 「设备上跑的」和「桌面上验证过的」就是同一条路径了。
     */
    if (c->addModule && *c->addModule) {
        add_opt(c, opt_kv("--add-modules", c->addModule));
        if (c->mainClass) {
            /* 主类是点分名，包名就是最后一个点之前的部分 */
            const char *dot = strrchr(c->mainClass, '.');
            if (dot && dot != c->mainClass) {
                size_t pn = (size_t) (dot - c->mainClass);
                size_t n = strlen(c->addModule) + pn + 40;
                char *s = malloc(n);
                if (s) {
                    snprintf(s, n, "--add-exports=%s/%.*s=ALL-UNNAMED",
                             c->addModule, (int) pn, c->mainClass);
                    add_opt(c, s);
                }
            }
        }
    }

    const char *tmp = getenv("JAVA_IO_TMPDIR");
    if (tmp && *tmp) add_opt(c, opt_kv("-Djava.io.tmpdir", tmp));
    const char *uhome = getenv("HOME");
    if (uhome && *uhome) add_opt(c, opt_kv("-Duser.home", uhome));
    add_opt(c, "-Dfile.encoding=UTF-8");
#ifndef _WIN32
    /*
     * JDK 17 在 Linux 上默认用 posix_spawn，真正干活的是 <java.home>/lib/jspawnhelper，
     * 那是个 ELF。它在 data 目录里，targetSdk>=29 不让 exec —— 所有 ProcessBuilder
     * （Gradle 调 aapt2、fork javac）都会 126。FORK 模式直接 fork+exec 目标程序，绕过它。
     */
    add_opt(c, "-Djdk.lang.Process.launchMechanism=FORK");
#endif

    /*
     * 这里不要 preload libandroid-shmem / libandroid-spawn。
     * 它们没有 DT_SONAME，Android linker 会把「加载时的完整路径」当注册名，
     * 于是 libjvm.so 的 NEEDED（裸名 libandroid-shmem.so）照样匹配不上，
     * 只会白白多映射一份。由 LD_LIBRARY_PATH 包含 $JAVA_HOME/lib 来解析才是对的。
     */

    char *jvmpath = join_path(home, JVM_REL);
    void *h = shim_open(jvmpath);
    if (!h) {
        logmsg("java_shim: 加载 %s 失败: %s", jvmpath, shim_err());
        return 3;
    }
    CreateJavaVM_t create = (CreateJavaVM_t) shim_sym(h, "JNI_CreateJavaVM");
    if (!create) {
        logmsg("java_shim: libjvm.so 没导出 JNI_CreateJavaVM");
        return 3;
    }

    JavaVMInitArgs vm;
    /* NDK 的 jni.h 不一定定义 1_8，HotSpot 也接受 1_6（JNI 调用语义本来就一样） */
#ifdef JNI_VERSION_1_8
    vm.version = JNI_VERSION_1_8;
#else
    vm.version = JNI_VERSION_1_6;
#endif
    vm.nOptions = c->n;
    vm.options = c->opts;
    vm.ignoreUnrecognized = JNI_FALSE;

    JavaVM *jvm = NULL;
    JNIEnv *env = NULL;
    /* dlopen/参数解析已经分配过一批内存，这里再关一次：若 main 那次因初始化顺序
       空转，这一次一定生效（level 已从 TBI 变过来，改回 NONE 是合法方向）。 */
    disable_heap_pointer_tagging("before CreateJavaVM");
    jint rc = create(&jvm, (void **) &env, &vm);
    if (rc != JNI_OK || !env) {
        logmsg("java_shim: JNI_CreateJavaVM 失败 (rc=%d)", (int) rc);
        return 3;
    }

    if (!c->mainClass) {
        /* Gradle 探测 JVM 时会跑 java -version，这里给出同样格式的输出 */
        jclass sys = (*env)->FindClass(env, "java/lang/System");
        jmethodID getProp = (*env)->GetStaticMethodID(env, sys, "getProperty",
                                                      "(Ljava/lang/String;)Ljava/lang/String;");
        const char *keys[]   = {"java.version", "java.vendor", "java.home", "java.vm.name", "os.arch"};
        const char *labels[] = {"java version", "Java vendor", "java.home", "Java VM", "os.arch"};
        for (int i = 0; i < 5; i++) {
            jstring k = (*env)->NewStringUTF(env, keys[i]);
            jstring v = (jstring) (*env)->CallStaticObjectMethod(env, sys, getProp, k);
            const char *s = v ? (*env)->GetStringUTFChars(env, v, NULL) : "";
            fprintf(stderr, "%-14s %s\n", labels[i], s ? s : "");
            if (v && s) (*env)->ReleaseStringUTFChars(env, v, s);
            if (v) (*env)->DeleteLocalRef(env, v);
            (*env)->DeleteLocalRef(env, k);
        }
        fflush(stderr);
        (*jvm)->DestroyJavaVM(jvm);
        return 0;
    }

    /*
     * 从原生主线程调 FindClass 用的是 bootstrap loader，会无视 -Djava.class.path，
     * GradleMain 这种「只存在于 classpath 上」的类必然 NoClassDefFoundError。
     * 必须显式走 Class.forName(name, false, ClassLoader.getSystemClassLoader())。
     */
    jclass classCls = (*env)->FindClass(env, "java/lang/Class");
    jclass loaderCls = (*env)->FindClass(env, "java/lang/ClassLoader");
    jmethodID forName = (*env)->GetStaticMethodID(env, classCls, "forName",
            "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
    jmethodID getSysLoader = (*env)->GetStaticMethodID(env, loaderCls, "getSystemClassLoader",
            "()Ljava/lang/ClassLoader;");
    jobject sysLoader = (*env)->CallStaticObjectMethod(env, loaderCls, getSysLoader);
    jstring jname = (*env)->NewStringUTF(env, c->mainClass);
    jclass mainCls = (jclass) (*env)->CallStaticObjectMethod(env, classCls, forName,
            jname, JNI_FALSE, sysLoader);
    if (!mainCls || (*env)->ExceptionCheck(env)) {
        jclass sys = (*env)->FindClass(env, "java/lang/System");
        jmethodID gp = (*env)->GetStaticMethodID(env, sys, "getProperty",
                "(Ljava/lang/String;)Ljava/lang/String;");
        jstring k = (*env)->NewStringUTF(env, "java.class.path");
        jstring v = (jstring) (*env)->CallStaticObjectMethod(env, sys, gp, k);
        const char *cpv = v ? (*env)->GetStringUTFChars(env, v, NULL) : "(null)";
        logmsg("java_shim: 找不到主类 %s（classpath 长度 %d，JVM 实际 java.class.path 长度 %d）",
               c->mainClass,
               c->classpath ? (int) strlen(c->classpath) : 0,
               cpv ? (int) strlen(cpv) : -1);
        if (cpv) logmsg("  前 200 字符: %.200s", cpv);
        (*env)->ExceptionDescribe(env);
        return 4;
    }
    jmethodID mainM = (*env)->GetStaticMethodID(env, mainCls, "main", "([Ljava/lang/String;)V");
    if (!mainM) {
        logmsg("java_shim: %s 没有 main(String[])", c->mainClass);
        (*env)->ExceptionDescribe(env);
        return 4;
    }

    jclass strCls = (*env)->FindClass(env, "java/lang/String");
    jobjectArray jargs = (*env)->NewObjectArray(env, c->appArgc, strCls, NULL);
    for (int i = 0; i < c->appArgc; i++) {
        jstring s = (*env)->NewStringUTF(env, c->appArgs[i]);
        (*env)->SetObjectArrayElement(env, jargs, i, s);
        (*env)->DeleteLocalRef(env, s);
    }

    (*env)->CallStaticVoidMethod(env, mainCls, mainM, jargs);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*jvm)->DestroyJavaVM(jvm);
        return 1;
    }
    (*jvm)->DestroyJavaVM(jvm);
    return 0;
}

/* ---------------- 关掉堆指针标记 ---------------- */

/*
 * 关掉 Android 的原生堆指针标记（native heap pointer tagging / TBI）。
 *
 * Android 11 起，64 位进程 malloc 出来的指针最高字节会被打上一个固定 tag，
 * free() 时 bionic 检查 tag 有没有被截断，一旦不符就 async_safe_fatal 直接 abort，
 * 用户能看到的只有一行：
 *     Pointer tag for 0x7c5a4c86f0 was truncated.
 *
 * 内嵌的 JDK 17 与 Termux 用户态是按 targetSdk 28 的 Termux 环境编的，指针运算
 * （把指针塞进 32 位字段、做偏移、当 double 转手……）会顺手丢掉最高字节的 tag，
 * 于是第一次 free 这种指针就整进程 abort。App 自己 targetSdk 是 36，于是这套
 * 检查默认开着，JVM 还没跑出第一条日志就死了。
 *
 * 处理办法就是系统给 targetSdk < 30 应用做的那件事：把堆标记等级设为 NONE。
 * bionic 的 SetHeapTaggingLevel 从 TBI 切到 NONE 时会保留 untag 掩码、只清掉
 * fixed tag 和检查掩码，所以带 tag 的指针照样会被正确 untag 再交给分配器，
 * 只是不再做那个一刀切的检查（见 malloc_tagged_pointers.h 里的注释）。
 *
 * 常量在 bionic <malloc.h>：M_BIONIC_SET_HEAP_TAGGING_LEVEL = -204、
 * M_HEAP_TAGGING_LEVEL_NONE = 0。但这两个是 API 31 才导出的声明，本文件按
 * android24 编译，所以符号走 dlsym、数值就地写死；老系统上 mallopt 不认识
 * 这个参数，只会返回 0，没有副作用。必须在 dlopen(libjvm) 之前调用。
 */
static void disable_heap_pointer_tagging(const char *where) {
    (void) where;
#ifndef _WIN32
    int (*set_level)(int, int) = (int (*)(int, int)) shim_sym(RTLD_DEFAULT, "mallopt");
    if (set_level == NULL) return;

    /*
     * SetHeapTaggingLevel 第一句是 `if (tag_level == heap_tagging_level) return true;`，
     * 若在分配器初始化之前调用，这次调用等于没做。先碰一次分配器再关。
     */
    void *probe = malloc(16);
    if (probe) free(probe);

    set_level(-204 /* M_BIONIC_SET_HEAP_TAGGING_LEVEL */,
              0    /* M_HEAP_TAGGING_LEVEL_NONE */);

    /*
     * 注意：部分设备（实测 Android 16 / arm64）上这个开关是哑炮——bionic 里
     * 真正生效的 __libc_globals->heap_pointer_tag 已经是 TBI 的 0xB4，而
     * SetHeapTaggingLevel 比对用的静态变量 heap_tagging_level 仍是初值 NONE，
     * 于是被当成「已经关过了」直接 return true，堆标记照旧、检查照旧。
     * 兜底在下面 free/realloc 的 tag 补回（init_alloc_interpose）。
     */
#endif
}

/* ---------------- 指针 tag 兜底 ---------------- */

/*
 * exec 出来的进程默认带 TBI 指针标记：malloc 返回的指针最高字节是 0xB4。
 * JDK 的原生代码会把指针塞进 32 位字段、做偏移、当 double 转手，最高字节就丢了；
 * bionic 的 free() 拿「期望 tag = 0xB4」去比对，发现对不上就 async_safe_fatal，
 * 整个进程 abort —— 这就是真机上 javac 编译瞬间死亡的原因。
 *
 * mallopt 关不掉（原因见上），那就换个方向：在 free/realloc 入口把 tag 补回去。
 * 检查拿到 0xB4 必然通过，随后 bionic 按 untag 掩码清掉最高字节，拿到的还是原地址。
 * 这一步只在本进程真的启用 TBI 时才做（下面用一根 8 字节的探针判断），
 * 免得在没开标记的设备上把指针改坏。
 *
 * 为什么定义在可执行文件里有效：动态符号查找以主程序为先，libjvm / libc++ /
 * JDK 各 .so 里的 free、realloc 都会解析到这里。所以链接要带 -Wl,--export-dynamic。
 */
#ifndef _WIN32
#define POINTER_TAG_BYTE (0xB4ull << 56)

static void *(*real_free_fn)(void *);
static void *(*real_realloc_fn)(void *, size_t);
static size_t (*real_usable_fn)(const void *);
static int need_retag;   /* 1 = 本进程 malloc 会给指针打 0xB4 */

static void *next_symbol(const char *name) { return dlsym(RTLD_NEXT, name); }

__attribute__((constructor))
static void init_alloc_interpose(void) {
    real_free_fn = (void *(*)(void *)) next_symbol("free");
    real_realloc_fn = (void *(*)(void *, size_t)) next_symbol("realloc");
    real_usable_fn = (size_t (*)(const void *)) next_symbol("malloc_usable_size");

    /* 这根探针故意不释放：此刻 real_free_fn 未必已经解析好，泄漏 8 字节无所谓 */
    void *p = malloc(8);
    need_retag = (p != NULL && (((uintptr_t) p) >> 56) != 0) ? 1 : 0;
}

void free(void *p) {
    if (p != NULL && need_retag) p = (void *) (((uintptr_t) p) | POINTER_TAG_BYTE);
    if (real_free_fn != NULL) real_free_fn(p);
}

void *realloc(void *p, size_t n) {
    if (p != NULL && need_retag) p = (void *) (((uintptr_t) p) | POINTER_TAG_BYTE);
    return real_realloc_fn != NULL ? real_realloc_fn(p, n) : NULL;
}

size_t malloc_usable_size(const void *p) {
    if (p != NULL && need_retag) p = (const void *) (((uintptr_t) p) | POINTER_TAG_BYTE);
    return real_usable_fn != NULL ? real_usable_fn(p) : 0;
}
#endif /* !_WIN32 */

/* ---------------- gradle 入口 ---------------- */

#ifndef _WIN32
/*
 * $PREFIX/bin/gradle 也是指向本 shim 的软链，但 Gradle 本体是一套 shell 脚本
 * + 上百个 jar，不能像 java 那样直接在进程里起 —— 交给 bash 最省事：
 *
 *   本进程 execve 成 bash，bash 读 $GRADLE_HOME/bin/gradle，
 *   脚本最后 exec "$JAVACMD"（= $JAVA_HOME/bin/java → 本 shim 的 java 分支）。
 *
 * 两处细节：
 *   - 脚本在 data 目录里，targetSdk>=29 不能直接 exec，所以必须让 bash 读，
 *     而不是 exec 脚本自身（那样会 EACCES）；
 *   - bash 用 SHIM_BASH（$PREFIX/bin/bash，软链到 nativeLibraryDir 的 libbash.so），
 *     不要指望 /system/bin/sh 一定存在。
 */
static int launch_gradle(int argc, char **argv) {
    const char *home = getenv("GRADLE_HOME");
    if (!home || !*home) {
        logmsg("java_shim: 还没有内置 Gradle（GRADLE_HOME 未设置）");
        return 5;
    }
    char *script = join_path(home, "bin/gradle");
    if (access(script, R_OK) != 0) {
        logmsg("java_shim: 找不到 Gradle 启动脚本 %s", script);
        return 5;
    }

    const char *bash = getenv("SHIM_BASH");
    if (!bash || !*bash) bash = "/system/bin/sh";

    /* argv: bash <脚本> <gradle 的参数…> —— bash 看到第一个参数是文件就读它 */
    char **nargv = calloc((size_t) argc + 2, sizeof(char *));
    if (nargv == NULL) {
        logmsg("java_shim: 内存不足");
        return 1;
    }
    nargv[0] = (char *) bash;
    nargv[1] = script;
    for (int i = 1; i < argc; i++) nargv[i + 1] = argv[i];
    nargv[argc + 1] = NULL;

    execv(bash, nargv);
    /* execv 只在失败时返回 */
    logmsg("java_shim: exec %s 失败: %s", bash, strerror(errno));
    return 6;
}
#endif

/*
 * JDK 的 bin/ 下每个工具都是一个 6 KB 的 launcher，逻辑是「让 libjli 从
 * /proc/self/exe 反推 java.home，再跑某个模块里的 main」。软链到
 * nativeLibraryDir 之后反推必然失败（java 就是这么栽的），所以这里按表分发：
 * 直接 --add-modules 把模块解析出来，再调它的 main。
 *
 * 真被用到的目前只有 jlink / jmod —— AGP 的 JdkImageTransform 就是
 * javac --system=none → jmod create → jlink，少一个 source ≥ 9 就编不了。
 */
typedef struct {
    const char *name;
    const char *module;
    const char *mainClass;
} JdkTool;

static const JdkTool JDK_TOOLS[] = {
    {"jlink",   "jdk.jlink",   "jdk.tools.jlink.internal.Main"},
    /* jmod 和 jlink 同属 jdk.jlink 模块，没有单独的 jdk.jmod */
    {"jmod",    "jdk.jlink",   "jdk.tools.jmod.Main"},
    {"jar",     "jdk.jartool", "sun.tools.jar.Main"},
    {"keytool", "java.base",   "sun.security.tools.keytool.Main"},
    {NULL, NULL, NULL}
};

int main(int argc, char **argv) {
    disable_heap_pointer_tagging("main");

    char namebuf[512];
    snprintf(namebuf, sizeof namebuf, "%s", base_name(argc > 0 ? argv[0] : "java"));
#ifdef _WIN32
    size_t nl = strlen(namebuf);
    if (nl > 4 && !strcmp(namebuf + nl - 4, ".exe")) namebuf[nl - 4] = '\0';
#endif
    const char *name = namebuf;

    const char *home = getenv("JAVA_HOME");
    if (!home || !*home) home = derive_java_home();

    /*
     * gradle 先分流：它的参数是 Gradle 自己的（assembleDebug、--offline…），
     * 任何一个都可能长得像主类名，绝不能按 java 的规矩解析。
     */
    if (!strcmp(name, "gradle")) {
#ifdef _WIN32
        logmsg("java_shim: Windows 上没有内置 Gradle");
        return 5;
#else
        return launch_gradle(argc, argv);
#endif
    }

    StrVec args = {0};
    for (int i = 0; i < argc; i++) expand_into(&args, argv[i], 0);
    if (args.n == 0) sv_push(&args, xstrdup("java"));

    Ctx c;
    memset(&c, 0, sizeof c);

    const JdkTool *tool = NULL;
    for (int i = 0; JDK_TOOLS[i].name; i++) {
        if (!strcmp(name, JDK_TOOLS[i].name)) {
            tool = &JDK_TOOLS[i];
            break;
        }
    }

    /*
     * javac 的参数（-d / -source / -cp …）是 javac 自己解析的，不能当 VM 选项；
     * 所以整条命令行原样交给 JavacMain，只额外把 aptools.jar 挂到 classpath 上。
     */
    if (tool) {
        c.mainClass = (char *) tool->mainClass;
        c.addModule = tool->module;
        c.appArgs = args.n > 1 ? &args.v[1] : NULL;
        c.appArgc = args.n > 1 ? args.n - 1 : 0;
    } else if (!strcmp(name, "javac")) {
        c.mainClass = (char *) "JavacMain";
        c.appArgs = args.n > 1 ? &args.v[1] : NULL;
        c.appArgc = args.n > 1 ? args.n - 1 : 0;
        c.classpath = join_path(home, "lib/aptools.jar");
    } else {
        parse(&c, &args);
    }

    return launch_java(&c, home);
}
