/*
 * tool_stub.c —— build-tools 里 aapt / aidl / dexdump / split-select 的替身
 *
 * AGP 启动时会调 BuildToolInfo.isValid()，把「该 build-tools 版本应当存在的工具」
 * 逐个 File.exists() 一遍，缺一个就报
 *     Build-tool 34.0.0 is missing XXX at ...
 * 然后整个构建在算任务依赖阶段就挂了 —— 哪怕这些工具一个都不会被用到。
 *
 * 纯 Java 工程里这四个确实不会被真跑（dexing 是进程内的 r8，签名是进程内的
 * apksig）。但万一项目里出现 .aidl，AGP 会真的 exec 它，那时给出明确提示，
 * 总比让 aapt2 打印一堆看不懂的 usage 强。
 *
 * 编译：见 tools/build_native.sh（PIE 可执行，和 java_shim 同样的方式）
 */
#include <stdio.h>
#include <string.h>

int main(int argc, char **argv) {
    (void) argc;
    const char *name = "tool";
    if (argv && argv[0]) {
        const char *slash = strrchr(argv[0], '/');
        name = slash ? slash + 1 : argv[0];
    }
    fprintf(stderr, "TermIDE: 内置 SDK 没有 %s 的 arm64 版本。\n", name);
    fprintf(stderr, "         当前只支持纯 Java 工程；AIDL / RenderScript 暂不可用。\n");
    return 1;
}
