# TermIDE

一个把 Linux 用户态、JDK 和 Android SDK 装进 APK 的安卓终端。

**当前阶段（v0.1）：全屏终端，能跑 bash / java / javac / aapt2 / zipalign。Gradle 还没接。**

## 它做了什么

| 能力 | 实现 |
| --- | --- |
| 真终端 | `cpp/pty.c`：`fork` + `posix_openpt` + `TIOCSCTTY`，bash 是真正的交互式 shell（Ctrl-C、Tab 补全、方向键历史、vim/top 都可用） |
| 终端渲染 | `TerminalEmulator`（自写 VT100/xterm 解析）+ `TerminalView`（Canvas 等宽绘制、256 色、真彩、CJK 双宽、光标闪烁、拖动回看历史） |
| 用户态 | `termux.zip`（terminfo + CA 证书）+ jniLibs 里的 `libbash.so` 等 22 个命令，`$PREFIX/bin/*` 全部是指向 `nativeLibraryDir` 的软链 |
| JDK 17 | `jdk.zip` → `files/jre`；`java` / `javac` 由 `cpp/java_shim.c` 启动（dlopen `libjvm.so` + `JNI_CreateJavaVM`，绕开 libjli 的 `/proc/self/exe` 推理） |
| Android SDK | `sdk.zip` → `files/sdk`（`platforms/android-35` + build-tools 骨架）；`aapt2` / `zipalign` 同样以软链指回 `nativeLibraryDir` |

## 为什么可执行文件都是软链

`targetSdk >= 29` 之后，App 私有目录里的文件一律不能 `exec`（EACCES / 退出码 126），
唯一允许执行的是 `ApplicationInfo.nativeLibraryDir`。所以真正的 ELF 都以 `lib*.so` 的形式
住在 jniLibs 里，data 目录只放指过去的软链——既过 `test -x`，又真能跑起来。

## 目录

```
app/src/main/cpp/pty.c           伪终端 JNI
app/src/main/cpp/java_shim.c     JVM 启动器（java / javac 入口）
app/src/main/java/com/termide/
  MainActivity.java              全屏终端 + 快捷键栏
  Bootstrap.java                 解压资产、建软链、注入环境变量
  Fs.java                        解压 / 软链 / 递归删除
  terminal/TerminalEmulator.java VT100/xterm 状态机
  terminal/TerminalView.java     渲染 + 触摸滚动
  terminal/TerminalInput.java    隐藏 EditText 收输入法
  terminal/KeyMapper.java        按键 → 转义序列
  terminal/TerminalSession.java  pty 读写线程
tools/build_native.sh            编译两个原生库
```

## 构建

```sh
export JAVA_HOME=/path/to/jdk17      # AGP 8.7.2 需要 JDK 17
bash tools/build_native.sh           # 改过 cpp/*.c 之后必须重跑
./gradlew assembleDebug
```

`local.properties` 里的 `sdk.dir` 指向本机 Android SDK。

## 已知限制（留给下一阶段）

- Gradle / AGP 依赖仓库（`gradle*.zip`、`m2agp*.zip`）还没内置
- `d8` / `apksigner` / `aidl` 还是 build-tools 里的占位文件
- 终端不支持鼠标上报、括号粘贴、OSC 52（剪贴板）
- 备用屏（`?1049`）能切，但不做保存/恢复的完整语义
