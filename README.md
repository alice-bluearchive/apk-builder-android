# TermIDE

一个把 Linux 用户态、JDK、Android SDK 和 Gradle 装进 APK 的安卓终端。

**当前阶段（v0.5）：全屏终端，能跑 bash / java / javac / gradle，能离线构建出 APK。**

## 它做了什么

| 能力 | 实现 |
| --- | --- |
| 真终端 | `cpp/pty.c`：`fork` + `posix_openpt` + `TIOCSCTTY`，bash 是真正的交互式 shell（Ctrl-C、Tab 补全、方向键历史、vim/top 都可用） |
| 终端渲染 | `TerminalEmulator`（自写 VT100/xterm 解析）+ `TerminalView`（Canvas 等宽绘制、256 色、真彩、CJK 双宽、光标闪烁、拖动回看历史） |
| 用户态 | `termux.zip`（terminfo + CA 证书）+ jniLibs 里的 `libbash.so` 等 22 个命令，`$PREFIX/bin/*` 全部是指向 `nativeLibraryDir` 的软链 |
| JDK 17 | `jdk.zip` → `files/jre`；`java` / `javac` 由 `cpp/java_shim.c` 启动（dlopen `libjvm.so` + `JNI_CreateJavaVM`，绕开 libjli 的 `/proc/self/exe` 推理） |
| Android SDK | `sdk.zip` → `files/sdk`（`platforms/android-35` + build-tools 骨架）；`aapt2` / `zipalign` 同样以软链指回 `nativeLibraryDir` |
| Gradle 8.11.1 | `gradle.part{1,2}.zip` → `files/gradle/gradle-8.11.1`；`gradle` 也是同一个 shim，按 argv[0] 分流成 `exec bash $GRADLE_HOME/bin/gradle` |
| 离线 AGP | `m2agp.part{1,2}.zip` + `m2.zip` → `files/m2`（AGP 8.7.2、工具链 31.7.2、r8 8.13.17、androidx）；`$GRADLE_USER_HOME/init.d` 自动挂载 |

## 为什么可执行文件都是软链

`targetSdk >= 29` 之后，App 私有目录里的文件一律不能 `exec`（EACCES / 退出码 126），
唯一允许执行的是 `ApplicationInfo.nativeLibraryDir`。所以真正的 ELF 都以 `lib*.so` 的形式
住在 jniLibs 里，data 目录只放指过去的软链——既过 `test -x`，又真能跑起来。

同一套手法也用在 Gradle 上：`$PREFIX/bin/gradle` 是 shim 的软链，shim 再 `exec bash`
去读 `$GRADLE_HOME/bin/gradle`（脚本本身在 data 目录，不能直接 exec）。

## Gradle 跑通的几个关键点

1. **`gradle` 入口要过 shim**：Gradle 的 `bin/gradle` 是 9 KB 的 shell 脚本，脚本末尾
   `exec "$JAVACMD"` 又回到 shim 的 java 分支，环境变量一路继承。
2. **`tr` 缺失**：内置用户态裁掉了 GNU coreutils，脚本里 `printf | xargs | sed | tr`
   拆 JVM 参数的那一段会返回空，`GRADLE_OPTS` 里的 `-Xmx` 被静默丢掉 → 构建 OOM。
   `Bootstrap.patchGradleScript()` 把它换成等价的 bash `eval`（幂等，带标记）。
3. **`org.gradle.native=false` 必须走 `-D`**：launcher JVM 在解析 `gradle.properties`
   之前就初始化了 `NativeServices`，只有真正的 system property 才拦得住它去 dlopen
   native-platform（glibc 的 `.so` 在 bionic 上必然失败）。所以写在 `GRADLE_OPTS` 里。
4. **`org.gradle.daemon=false`**：沙箱里 fork daemon + localhost socket 不值得，
   构建直接跑在 launcher JVM 里。
5. **`android.aapt2FromMavenOverride`**：AGP 默认从 Maven 拉 aapt2 的 linux-x86_64 包，
   指到 `files/sdk/build-tools/34.0.0/aapt2`（软链到 `libaapt2.so`）后完全跳过解析。
6. **dexing 不需要 `d8` 可执行**：AGP 8 用进程内的 r8 Java API，build-tools 里的
   `d8` / `aidl` / `aapt` 占位文件只要不挡路就行。
7. **`INTERNET` 权限是必需的**：不是为了联网。Android 上 App 没有该权限时
   `NetworkInterface.getNetworkInterfaces()` 返回空列表，Gradle 的 `InetAddressFactory`
   就挑不出「wildcard 绑定地址」，直接抛
   `Could not determine a usable wildcard IP for this machine.`，后面
   `FileAccessTimeJournal` → `GlobalCacheLocations` → `FileWatchingFilter` →
   `VirtualFileSystem` 一整串服务全部创建失败 —— 看起来像 Gradle 坏了，其实是权限。
   同时 `org.gradle.vfs.watch=false` 关掉 VFS 监视，少建一层服务。

## 目录

```
app/src/main/cpp/pty.c           伪终端 JNI
app/src/main/cpp/java_shim.c     JVM 启动器（java / javac / gradle 入口）
app/src/main/java/com/termide/
  MainActivity.java              全屏终端 + 快捷键栏
  Bootstrap.java                 解压资产、建软链、写 Gradle 配置、注入环境变量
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
export JAVA_HOME=/path/to/jdk17      # AGP 8.7.2 需要 JDK 17+
bash tools/build_native.sh           # 改过 cpp/*.c 之后必须重跑
./gradlew assembleDebug
```

`local.properties` 里的 `sdk.dir` 指向本机 Android SDK。APK 约 350 MB，装了 9 份资产。

## 真机怎么用

```sh
cd ~ && gradle -v                       # 先确认 Gradle 能起来
cd ~/hello && gradle assembleDebug      # 见下：内置示例工程
```

首次启动会在终端里打进度条，解压约 350 MB，之后不再重复。

## 已知限制（留给下一阶段）

- 终端不支持鼠标上报、括号粘贴、OSC 52（剪贴板）
- 备用屏（`?1049`）能切，但不做保存/恢复的完整语义
- 构建只验证过 `assembleDebug`（`installDebug` 需要 adb，暂不支持）
