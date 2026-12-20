# APK Builder Studio

一个把 Linux 用户态、JDK、Android SDK 和 Gradle 装进 APK 的安卓 IDE。
装完就能在手机上改代码、跑 `gradle assembleDebug`、出 APK —— **全程不需要联网**。

> 原名 TermIDE，v1.3 起包名改为 `com.apkbuilder.studio`、应用名改为 **APK Builder Studio**。
> 代码目录、仓库名还留着 TermIde 的叫法，指的都是同一个东西。

**当前版本 v1.16**：启动进项目列表（Android Studio Welcome 风格），首次启动在进度页后台解压工具链；
新建项目向导支持 4 种项目类型、Java / Kotlin 语言与 16 色主题色并实时预览；可一键安装构建出的 APK；
支持自定义 JDK / Gradle 版本与下载源；左侧「>_」命令面板；扩展（插件）系统：辅助命令 + **构建后 APK
优化器**（改完条目自动 zipalign + 重新签名）；Android Studio 风格界面（New UI 配色）、
设备存储工作区、Git 工具窗口；离线 Gradle 构建链路在真机上跑通
（AGP 8.7.2 / Gradle 8.11.1 / JDK 17 / SDK 35）。

## 下载

→ **[最新版](https://github.com/alice-bluearchive/apk-builder-android/releases/latest)**（`apk-builder-studio-<版本>-debug.apk`，约 330 MB）

装到 Android 7.0（API 24）以上的 arm64 设备。首次启动会显示解压进度（约 350 MB 工具链），完成后自动进入项目列表，之后秒开。
附件里的 `SHA256SUMS.txt` 可以校验下载的包（注意：**每次 CI 编出的哈希都不同**，同一个版本号重建也会变，别拿哈希判断版本，以包内 `versionName` 为准）。

Release 里的 APK 由 GitHub Actions 编出来：仓库只存源码，JDK / Gradle / SDK / 离线 Maven
仓库这 340 MB 的资产在 CI 里现取现打，见下面的「构建」。

## 构建

仓库里**不含**那 8 个体积很大的资产包（`app/src/main/assets/*.zip`，合计约 340 MB），
它们都能从上游重新生成，由 `tools/fetch_assets.py` 在构建前拉下来并重新打包：

| 资产 | 来源 |
| --- | --- |
| `gradle.part1/2.zip` | services.gradle.org 的 `gradle-8.11.1-bin.zip`，按体积切两卷 |
| `jdk.zip` | Termux 源的 `openjdk-17`（aarch64 / bionic），剥掉 jmods / demo / man / include；再补上 `libandroid-shmem` / `libandroid-spawn` / `libiconv` / `libjpeg-turbo` 里的几个 shim 库和 `lib/security/cacerts` |
| `sdk.zip` | 本机 Android SDK 的 `platforms/android-35` + `build-tools/34.0.0` 占位 |
| `termux.zip` | 系统的 terminfo 库 + CA 证书 + `tools/assets/exec-map.json` |
| `m2*.zip` | 脚本内置的两个 seed 工程各跑一遍（AGP 整条链路 + androidx 依赖），把 Gradle 缓存转成 maven 布局 |

```
python3 tools/fetch_assets.py     # 生成全部 8 个包（--only jdk 只做其中一个）
./gradlew :app:assembleDebug
```

需要 JDK 17、Android SDK（`platforms/android-35`、`platforms/android-36`、`build-tools/34.0.0`）、
以及 `ncurses-term`（提供 terminfo）；`local.properties` 里写 `sdk.dir`。
`jniLibs` 里的 `.so` 是入库的，只有改了 `app/src/main/cpp` 才需要 NDK 跑 `tools/build_native.sh`。

## 发版

一条命令，改版本号 + 提交 + 打 tag + 推（只推 tag 才会触发 Actions 发 Release）：

```sh
tools/release.sh 1.7 "修了 xxx"
```

之后 Actions 跑约 3~4 分钟，新建 `v1.7` 的 Release 并把 APK 挂上去。

CI 在发版前会替你把三件事验一遍，任何一件不过就直接红：

1. **tag 名 == `v` + `versionName`** —— 防止拿老 tag 去 dispatch，只覆盖老 Release 的资产（踩过）；
2. **`apksigner verify` + zip 结构**（EOCD 在末尾、`AndroidManifest.xml` / `classes.dex` / `resources.arsc` 都在）；
3. **`aapt2 dump badging` 里的 `versionName`** —— 确认包内版本号和 tag 一致。

## 界面

```
┌──────────────────────────────────────────────┐
│ ≡  hello  ▾                        ▶    ⋯   │ 主工具栏 40dp
├──┬───────────────────────────────────────────┤
│📁│ app/build.gradle ×│ MainActivity.java ×   │ 编辑器标签 34dp
│⚒ ├───────────────────────────────────────────┤
│>_│  1  package com.hello;                    │
│  │  2                                        │ 编辑器（当前行高亮）
│  │  3  import android.app.Activity;          │
│  ├───────────────────────────────────────────┤
│  │ ▾ Terminal                          ⤢  × │ 工具窗口标题 28dp
│  │ ~/hello $ gradle assembleDebug            │ 终端（可折叠 / 全屏）
│  │ [ESC][TAB][CTRL][ALT][←][↑][↓][→] …       │ 功能键行 38dp
├──┴───────────────────────────────────────────┤
│ ~/hello/app/build.gradle  Ln 4, Col 8  Java  │ 状态栏 22dp
└──────────────────────────────────────────────┘
```

- **左侧工具窗口条**：Project（文件树）/ 构建 / Terminal / 设置，选中项左侧压 2dp 蓝条，
  和 AS 的工具窗口按钮一个位置
- **编辑器标签**：文件类型色块 + 文件名 + `×`，脏标记 `*`；选中标签底色与编辑器一致、
  顶部压 2dp 蓝线，视觉上和下方内容连成一片
- **底部 Terminal**：`⤢` 全屏（隐藏编辑器和标签），`×` 直接关掉整个面板（连标题条一起收，
  键盘也一起收），点左侧终端图标再打开；
  终端不再是标签页，而是和 AS 一样的工具窗口
- **Project 面板**：从工具条右侧滑出（不是屏幕边缘），行内「展开箭头 + 类型图标 + 文件名」，
  选中行铺深蓝底；点标题栏的路径可以切换根目录（`~` / `/sdcard` / `/sdcard/TermIDE` / 手输），
  上次用的根会记住
- **欢迎页**：没有打开文件时显示工程名与路径，带「构建项目 / 打开 Project / 新建文件 / 项目列表」入口
- **▶ 构建**：直接构建从项目列表打开的那个工程，展开终端执行
  `cd <工程> && gradle assembleDebug`
- **返回键**：先关当前标签，标签都关了再按一次回到项目列表（不再直接退出 App）
- **编辑器**：行号、当前行高亮、Darcula 语法着色、软换行、`Ctrl+S` 保存、2 MB 上限
- **⋯ 菜单**：新建 / 保存 / 全部保存 / 清屏 / Ctrl-C / 字号 / 重启会话

## 项目列表与新建向导（v1.8）

**启动页就是项目列表**（`ProjectListActivity`），流程照 Android Studio 的 Welcome 屏：

- 第一次安装：先显示「正在准备构建环境」进度页，在后台线程里解压 Termux 用户态 / JDK 17 /
  SDK / Gradle / 离线 Maven 仓库，带总进度条、当前步骤和最近日志；解完自动切到项目列表。
  之后再启动会先做一次静态检查（版本标记 + 哨兵文件，`Bootstrap.isReady()`），就绪就直接进列表。
- 项目列表扫描三处：`/sdcard/TermIDE`、应用私有 `files/projects`（未授权存储时新项目的落点）、
  `files/home`（内置示例 `hello`；有存储权限时它只是指向 `/sdcard/TermIDE/hello` 的软链）。
  按最近打开时间排序，每张卡片带迷你手机示意图
  （`ui/ProjectPreviewView`，模板 + 主题色）、类型标签和包名。
- 「新建项目」进向导（`NewProjectActivity`）：
  - **项目类型**：空活动 / 计数器 / 登录页 / 空白工程，四种都只用 framework API，离线仓库必编过；
  - **主题色**：16 色色板（`Templates.COLORS`），选中后模板卡片和右侧大预览实时变色；
  - 项目名改了会自动推包名（`My Application` → `com.example.myapplication`），也可以手改；
  - 保存位置跟着名字走，打印完整路径；没授权存储时提示并一键跳转授权，工程先落到私有目录。
- 创建时在后台线程生成一整套 Gradle 工程：`settings.gradle`、`app/build.gradle`（AGP 8.7.2 /
  compileSdk 35 / buildTools 34.0.0 / source 17）、Manifest、`colors.xml`（colorPrimary /
  colorPrimaryDark / colorAccent / colorOnPrimary / colorSurface 由主题色算出）、`themes.xml`
  （`android:Theme.Material.Light.NoActionBar` 挂主题色）、用主题色画的向量启动图标 `ic_launcher.xml`、
  对应模板的 `MainActivity.java`，以及 `.termide/project.json`（名称 / 包名 / 模板 / 主题色，
  列表页据此显示类型和颜色）。生成完直接进编辑器。
- `tools/check_apk.py` 与发版校验不变；项目元数据缺失的老工程（如 `hello`）会退化成
  「已有工程」，从 `colors.xml` 读主色、从 `build.gradle` 读包名。

## 安装 APK、Kotlin 与工具链设置（v1.12）

- **安装 APK**：`⋯` 菜单 / 欢迎页「安装 APK」会扫描当前工程 `app/build/outputs/apk/**` 下的 `.apk`
  （多个按修改时间列出让你选），用 `ApkProvider`（`content://com.apkbuilder.studio.apks/apk/<路径>`，
  不导出、仅 `grantUriPermission` 临时授权）交给系统 `ACTION_VIEW` 安装器。
  Android 8+ 需要 `REQUEST_INSTALL_PACKAGES` 且用户允许「安装未知应用」：没开时先弹说明，
  跳 `ACTION_MANAGE_UNKNOWN_APP_SOURCES`，`onResume`/`onActivityResult` 里发现开了就自动继续。
- **打开项目默认进 Activity 源码**：`MainActivity.onCreate` 里 `openEntryFile(openedProject)` 找
  `app/src/main/java|kotlin` 下的 `MainActivity.java` / `MainActivity.kt`（找不到退到任意 `*Activity.*`），
  直接开标签，不再停在欢迎页。
- **Kotlin**：向导「开发语言」选 Kotlin 时，`ProjectGenerator` 生成 `MainActivity.kt`（空活动 / 计数器 / 登录页
  三套 Kotlin 模板）、`build.gradle` 加 `org.jetbrains.kotlin.android` 2.0.21 与 `kotlinOptions.jvmTarget='17'`；
  `.termide/project.json` 记 `language`，项目列表显示「空活动 · Kotlin」。
  离线仓库：`tools/fetch_assets.py` 新增第三个 seed「Kotlin 链路」（`seed-kotlin`，真编一个 Kotlin Activity），
  把 KGP 2.0.21、kotlin-compiler-embeddable、stdlib 全打进 m2；`Bootstrap.M2_VERSION` 升到 4，
  `M2_SENTINELS` 加 `kotlin-gradle-plugin-2.0.21.jar`；`gradle.properties` 写
  `kotlin.compiler.execution.strategy=in-process`（不起 Kotlin daemon）。
- **自定义 Gradle / JDK 版本**（`ToolchainActivity` + `toolchain/ToolchainManager`）：
  - 目录：下载的放 `files/toolchains/jdk-<ver>/`、`files/toolchains/gradle-<ver>/`；
    选中的路径写 `SharedPreferences("toolchain")`，`Bootstrap` 构造时通过 `ToolchainManager.jdkDir()/gradleHome()`
    取当前生效的 `activeJdk` / `activeGradle`（`stepEnv` 设 `JAVA_HOME`/`GRADLE_HOME`，
    `stepLinks` 把 `activeJdk/bin/{java,javac,jlink,jmod,jar,keytool}` 换成指向 shim 的软链，
    `patchGradleScript(activeGradle)` 给新 Gradle 打 tr 补丁）。切换后 `gen` 加一，
    `MainActivity.onResume` 发现代次变了就 `reloadToolchain()`（收旧会话 → 重跑 Bootstrap → 起新会话）。
  - JDK 下载：默认从 Termux 镜像源（默认清华 TUNA，可改官方 `packages-cf.termux.dev` 或别的镜像）
    拉 `dists/stable/main/binary-aarch64/Packages` 索引 → 找 `openjdk-<ver>` 的 `Filename` → 下 deb；
    也支持自定义 URL（`.deb` 或 JDK `.zip`）。解包用 `toolchain/DebExtractor`：纯 Java 解 ar → data.tar.xz
    （`app/libs/xz-1.9.jar`，org.tukaani:xz）→ tar（流式，支持 GNU 长文件名 / PAX / 硬链 / 软链），
    前缀从 tar 里第一条 JDK 路径推出来（兼容 `usr/lib/jvm/java-21-openjdk/` 与老的 `usr/opt/openjdk/`），
    裁掉 `jmods/ man/ include/ demo/ sample/`，相对软链用 `Os.symlink` 反射建，`lib/security/cacerts` 和
    `libandroid-shmem` 等 aux 库从内置 `files/jre` 借；先解到 `.tmp` 再原子改名。
  - Gradle 下载：版本号 → 默认 `https://mirrors.cloud.tencent.com/gradle/gradle-<ver>-bin.zip`
    （可自定义 URL，官方地址 `https://services.gradle.org/distributions/gradle-<ver>-bin.zip`），
    解压去掉顶层目录、打补丁后落到 `files/toolchains/gradle-<ver>/`。
  - 入口：项目列表页脚版本行（「点此配置工具链」）和编辑器 `⋯` 菜单「工具链设置（JDK / Gradle）」。
  - 注意：Gradle 9 与 AGP 8.7.2 不兼容，建议 8.x；JDK 21 最稳。切换/升级后首次启动会重解 m2（版本 4）。

## 它做了什么

| 能力 | 实现 |
| --- | --- |
| 真终端 | `cpp/pty.c`：`fork` + `posix_openpt` + `TIOCSCTTY`，bash 是真正的交互式 shell（Ctrl-C、Tab 补全、方向键历史、vim/top 都可用） |
| 终端渲染 | `TerminalEmulator`（自写 VT100/xterm 解析）+ `TerminalView`（Canvas 等宽绘制、256 色、真彩、CJK 双宽、光标闪烁、拖动回看历史） |
| 用户态 | `termux.zip`（terminfo + CA 证书）+ jniLibs 里的 `libbash.so` 等 22 个命令，`$PREFIX/bin/*` 全部是指向 `nativeLibraryDir` 的软链 |
| JDK 17 | `jdk.zip` → `files/jre`；`java` / `javac` 由 `cpp/java_shim.c` 启动（dlopen `libjvm.so` + `JNI_CreateJavaVM`，绕开 libjli 的 `/proc/self/exe` 推理） |
| Android SDK | `sdk.zip` → `files/sdk`（`platforms/android-35` + build-tools 骨架）；`aapt2` / `zipalign` 以软链指回 `nativeLibraryDir`，`aapt` / `aidl` / `dexdump` / `split-select` 指向 `libtoolstub.so`（只为过 AGP 的存在性检查） |
| Gradle 8.11.1 | `gradle.part{1,2}.zip` → `files/gradle/gradle-8.11.1`；`gradle` 也是同一个 shim，按 argv[0] 分流成 `exec bash $GRADLE_HOME/bin/gradle` |
| 离线 AGP | `m2agp.part{1,2}.zip` + `m2.zip` → `files/m2`（AGP 8.7.2、工具链 31.7.2、r8 8.13.17、androidx）；`$GRADLE_USER_HOME/init.d` 自动挂载 |
| Git | Termux 官方 `git` 2.56.1：`libgit.so` + `libgit_remote_http.so`（自带 `libcurl` / `openssl 4` / `libssh2`），`https://`、`git://`、本地路径都能拉；面板解析 `--porcelain=v1 -z` |
| 文件树 | `ui/FileTreeView`：把树拍平成带 depth 的 List 交给 ListView；**每一行是一个 View，箭头/图标/文件名画在同一块画布上**，所有 y 由同一个 `cy` 推出，基线用 `cy - (ascent+descent)/2`，不会出现图标与文字差 1~2dp |
| 设备存储 | `Storage` + `MANAGE_EXTERNAL_STORAGE`：工程直接放在 `/sdcard/TermIDE`（不复制、不留第二份）；`~/hello`、`~/sdcard`、`~/workspace` 三条软链分别指向示例工程、设备存储根、工作区，终端里直接 `cd ~/sdcard` |
| 编辑器 | `ui/CodeEditor`：左边独立的 Gutter View 画行号，右边 EditText 软换行；`ui/SyntaxHighlighter` 是手写的顺序扫描器，防抖 180 ms 整篇重着色 |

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
6. **dexing 不需要 `d8` 可执行**：AGP 8 用进程内的 r8 Java API，签名也是进程内的
   apksig，`d8` / `dx` 一个都不跑。
7. **`INTERNET` 权限是必需的**：不是为了联网。Android 上 App 没有该权限时
   `NetworkInterface.getNetworkInterfaces()` 返回空列表，Gradle 的 `InetAddressFactory`
   就挑不出「wildcard 绑定地址」，直接抛
   `Could not determine a usable wildcard IP for this machine.`，后面
   `FileAccessTimeJournal` → `GlobalCacheLocations` → `FileWatchingFilter` →
   `VirtualFileSystem` 一整串服务全部创建失败 —— 看起来像 Gradle 坏了，其实是权限。
   同时 `org.gradle.vfs.watch=false` 关掉 VFS 监视，少建一层服务。
8. **build-tools 的每个工具都得「文件存在」**：`BuildToolInfo.isValid()` 会把该版本
   应当存在的工具逐个 `File.exists()` 一遍，缺一个就
   `Build-tool 34.0.0 is missing AAPT at ...`，在算任务依赖阶段整条构建就挂了 ——
   哪怕那个工具根本不会被调用。34.0.0 在 Linux 上要求
   `aapt aapt2 aidl zipalign dexdump split-select` + `core-lambda-stubs.jar`。
   `sdk.zip` 是从 Windows SDK 目录抄的骨架，里面只有 `xxx.exe`，所以
   `Bootstrap.stepLinks()` 会把不带后缀的名字逐个补成软链（真跑的是 `aapt2` /
   `zipalign`，另外四个指向 `libtoolstub.so` 只为过存在性检查）。
9. **`jlink` / `jmod` 也得是 shim**：source ≥ 9 时 AGP 要做 `JdkImageTransform`，
   实际命令是 `javac --system=none --patch-module=java.base=…` →
   `jmod create --target-platform LINUX-OTHER` →
   `jlink --module-path … --add-modules java.base --output … --disable-plugin system-modules`。
   JDK 的 `bin/jlink` 同样是 6 KB launcher（靠 libjli 从 `/proc/self/exe` 反推
   java.home），在 data 目录里既不能 exec、也找不到 home。shim 里有一张
   「名字 → 模块 → 主类」的表，用 `--add-modules` 把模块解析出来再调 main：
   `jlink`/`jmod` 都在 `jdk.jlink` 模块（没有 `jdk.jmod` 这个模块），
   `jar` 在 `jdk.jartool`，`keytool` 在 `java.base`。

## UI 层（v1.0，Android Studio 新 UI 风格）

配色照 IntelliJ New UI Dark：编辑器 `#1E1F22`、工具栏/面板 `#2B2D30`、强调蓝 `#3574F0`；
语法色是 Darcula 新版（关键字橙 `#CF8E6D`、字符串绿 `#6AAB73`、数字青 `#2AACB8`）。
仍然零第三方依赖，抽屉、标签、图标、编辑器全是 framework API 手写。

- **图标**：`ui/ToolIcon` 在 24×24 网格里用 Path 画线框（菜单/文件夹/锤子/终端/滑块/
  更多/三角/叉/箭头/全屏）。不用 emoji —— 会被渲染成彩色，放进灰色工具条里很跳。
- **文件类型**：`ui/FileTypeBadge` 是「圆角小方块 + 单字母」，Java 蓝、XML 橙、
  Gradle 绿、Kotlin 紫，模拟 AS 的彩色文件图标。
- **标签**：`ui/TabBar` 的 chip 自己铺底色（`SURFACE` / 选中时 `ED_BG`），
  父容器铺 `LINE`、chip 之间留 1dp 缝，缝里透出的就是分隔线；
  选中标签顶部压 2dp 蓝线。**别把底色铺在 body 上**：顶部那条线隐藏时会露出父容器的线色。
- **工具窗口**：终端是 `work` 里最后一个子 view，三态（关闭 GONE / 常规 196dp /
  全屏 weight=1）。关闭态整块 `GONE`，不留 28dp 标题条 —— 留一条会让人以为「关不掉」。切全屏时把标签栏和编辑器 `GONE`，高度靠 `LayoutParams.weight`
  而不是重新 addView —— 这样 `TerminalView` 不会被 detach，pty 会话不受影响。
- **当前行高亮**：画在 `CodeEditText.onDraw` 里 `super.onDraw` 之前，纵向用
  `getTotalPaddingTop() + getLineTop(line) - getScrollY()`；行号栏用同一个公式，
  所以两边严格对齐。
- **文件树的行**：整行是一个 View，箭头、类型图标、文件名全画在一块画布上。
  之前是 LinearLayout 套 TextView + 两个自定义 View，各有各的 padding 和居中规则，
  13dp 方块和 13sp 汉字混排时会差 1~2dp；现在所有 y 都由同一个 `cy` 推出来，
  基线 `cy - (ascent + descent) / 2`，图标中心和文字视觉中心必然重合。

## 设备存储（/sdcard）

私有目录（`/data/data/com.apkbuilder.studio/files`）里的文件，文件管理器和数据线都看不到。
要「在 sdcard 里能找到」，只有两条路：

1. **SAF**（`ACTION_OPEN_DOCUMENT_TREE`）：官方推荐，但拿到的是 `content://` URI，
   bash / gradle / javac 只会 `open(2)` 真实路径，完全用不了；
2. **`MANAGE_EXTERNAL_STORAGE`**（所有文件访问权限）：Termux、MT 管理器走的路。
   授权后 `/sdcard` 就是一个普通目录，fork 出去的 bash 也继承同样的访问权。

选了 2。这个权限没有运行时弹窗，只能跳系统设置页手动开，所以：

- `AndroidManifest` 里声明 `MANAGE_EXTERNAL_STORAGE`，同时保留
  `READ/WRITE_EXTERNAL_STORAGE`（`maxSdkVersion` 限到 29/32，给 Android 10 及以下）
- `Storage.hasAccess()`：11+ 看 `Environment.isExternalStorageManager()`，
  10 及以下看运行时权限；`Storage.request()` 依次尝试
  `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` → `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION`
  → 应用详情页（有些 ROM 会把前两个裁掉）
- 授权后 `Bootstrap.ensureWorkspace()`：建 `/sdcard/TermIDE`；示例工程只在 sdcard 上留一份
  （`/sdcard/TermIDE/hello`，私有目录里的旧副本删掉，`~/hello` 换成指向它的软链）；
  未授权期间建在 `files/projects` 里的工程搬到工作区（`build/`、`.gradle/` 不搬）；
  最后在 `~` 下建 `sdcard` 和 `workspace` 两条软链

**HOME 为什么没搬过去**：JDK、Gradle 缓存、pty 都依赖私有目录，`/sdcard` 是 `noexec`，
而且 FUSE 的文件锁/权限语义和 ext4 不一样。所以 HOME 留在私有目录，只把「给人看的工程」
放 `/sdcard/TermIDE`。工程在 sdcard 上构建时，`▶` 会自动加
`--project-cache-dir ~/.gradle/projects/<name>`，把 Gradle 的工程缓存挪回私有目录，
避开 FUSE 上的文件锁问题。

## 目录

```
app/src/main/cpp/pty.c           伪终端 JNI
app/src/main/cpp/java_shim.c     JVM 启动器（java / javac / gradle / jlink 入口）
app/src/main/java/com/apkbuilder/studio/
  MainActivity.java              IDE 外壳（工具栏 + 工具条 + 标签 + 工具窗口 + 状态栏）
  ProjectListActivity.java       启动页 / 项目列表（首次启动的解压进度页也在这里）
  NewProjectActivity.java        新建项目向导（项目类型 + 主题色 + 预览）
  project/Templates.java         项目类型与 16 色主题色板、配色换算
  project/ProjectGenerator.java  按模板 + 主题色生成整套 Gradle 工程
  project/ProjectStore.java      项目扫描、元数据读取、最近打开记录
  project/ProjectInfo.java       项目列表条目模型
  Bootstrap.java                 解压资产、建软链、写 Gradle 配置、注入环境变量
  Storage.java                   设备存储访问（MANAGE_EXTERNAL_STORAGE）
  Fs.java                        解压 / 软链 / 递归删除 / 复制目录
  ui/Theme.java                  配色与尺寸常量
  ui/ToolIcon.java               手绘线框图标
  ui/ProjectPreviewView.java     迷你手机预览（模板 + 主题色）
  ui/FileTypeBadge.java          文件类型小方块
  ui/TabBar.java                 编辑器标签栏
  ui/FileTreeView.java           Project 面板（拍平的树）
  ui/CodeEditor.java             行号 + 当前行 + 高亮 + 保存
  ui/SyntaxHighlighter.java      手写扫描式着色器
  terminal/TerminalEmulator.java VT100/xterm 状态机
  terminal/TerminalView.java     渲染 + 触摸滚动
  terminal/TerminalInput.java    隐藏 EditText 收输入法
  terminal/KeyMapper.java        按键 → 转义序列
  terminal/TerminalSession.java  pty 读写线程
tools/build_native.sh            编译原生库
```

## 本地构建

```sh
export JAVA_HOME=/path/to/jdk17      # AGP 8.7.2 需要 JDK 17+
python3 tools/fetch_assets.py        # 生成 8 个资产包（CI 上也是这一步）
bash tools/build_native.sh           # 改过 cpp/*.c 之后必须重跑
./gradlew assembleDebug
```

`local.properties` 里的 `sdk.dir` 指向本机 Android SDK。APK 约 350 MB，装了 9 份资产。

## 真机怎么用

```sh
cd ~ && gradle -v                       # 先确认 Gradle 能起来
cd ~/hello && gradle assembleDebug      # 见下：内置示例工程
```

首次启动会在项目列表页显示解压进度，解压约 350 MB 工具链，之后不再重复。

## 已知限制（留给下一阶段）

- 终端不支持鼠标上报、括号粘贴、OSC 52（剪贴板）
- 备用屏（`?1049`）能切，但不做保存/恢复的完整语义
- 构建只验证过 `assembleDebug`（`installDebug` 需要 adb，暂不支持）
- 编辑器没有自动缩进、括号补全、撤销栈（系统 EditText 自带的基础撤销仍在）
- 文件树可以切到 `/sdcard`，但没有 SAF 的「选择任意目录」—— 只认设备存储根和工作区
- 编辑器按 UTF-8 读写；sdcard 上 GBK 编码的老文件会显示成乱码
- `MANAGE_EXTERNAL_STORAGE` 上架 Google Play 会被拒（需专项申报），自用没问题

## 编辑器：为什么行号不画在 EditText 里

`TextView.onDraw` 的 canvas 已经被它自己 `translate` 到 padding 内侧，而且滚动偏移
是在 `View.draw(canvas, parent, time)` 里由父容器减掉的 —— 在里面画东西时，「屏幕坐标」
和「Layout 坐标」差着两层，靠公式反推容易错。

所以拆成两个并排的 View：左边 `Gutter` 自己不滚动，canvas 原点就是自己左上角，
行号位置直接用

```
y = text.getTotalPaddingTop() + layout.getLineBaseline(line) - text.getScrollY()
```

右边 `EditText` 每次 `onScrollChanged` 通知 Gutter 重绘。软换行时一个逻辑行占多个
视觉行，行号只画在 `layout.getLineStart(v)` 前一个字符是 `\n`（或 v==0）的位置。

着色用自定义的 `SynSpan extends ForegroundColorSpan`，重扫时只清自己的 span，
不碰光标和选区；超过 300 KB 的文件直接放弃着色，避免滚动掉帧。

## Git：直接用用户态里那个 git

没有引 JGit。这个 App 的构建链是「零第三方依赖 + 手机上离线 gradle」，
多一个 jar 就要往 `m2.zip` 里塞一份闭包，还会和 Android 的 `java.nio` 打架。
而 `termux.zip` 的 exec-map 里本来就有 `bin/git`（`libgit.so`），功能完整、
行为跟桌面一致 —— 解析它的 `--porcelain=v1 -z` 比自己去实现 pack/index 靠谱得多。

```
$PREFIX/bin/git -C <repo> -c core.quotepath=false -c safe.directory=* status --porcelain=v1 -z
```

- `safe.directory=*`：`/sdcard` 走 FUSE，文件 uid 和 App 对不上，git 2.35+ 会报
  "detected dubious ownership" 直接罢工。
- `GIT_TERMINAL_PROMPT=0` + `GIT_ASKPASS=echo`：没有终端可问，任何凭据交互都立刻失败，
  不能把 UI 卡住。
- 这个 git 是 **Termux 官方包**（2.56.1）：`libgit.so` 是主程序，`bin/git` 和
  `libexec/git-core/git-*` 那一百多个辅助命令全是软链；https 由同包的
  `git-remote-http`（打成 `libgit_remote_http.so`）负责，它自带 `libcurl` + `openssl 4`
  （`libcrypto.so.4` / `libssl.so.4` / `libnghttp2` / `libnghttp3` / `libngtcp2` /
  `libssh2` / `libzstd` / `liblzma`），所以 `git clone https://…`、`git push` 都能直接用。
  证书走 `CURL_CA_BUNDLE=$PREFIX/etc/cert.pem`，exec 路径走
  `GIT_EXEC_PATH=$PREFIX/libexec/git-core`（`Bootstrap.stepEnv()` 里设的）。
- 面板本身只做本地操作 + 「设置 origin」；私有仓库的账号密码/token 在终端里第一次
  `git clone` 时输入，面板读到的是同一个仓库。
- `tools/check_apk.py` 会顺带校验 APK 里每个 `.so` 的 `DT_NEEDED` 是否都能落到
  包里或 exec-map 的软链上 —— 少带一个依赖库，CI 直接红，不会等到装上才闪退。
- `-c user.name/user.email` 每次都从 SharedPreferences 带进去（默认 `TermIDE`），
  否则新机器上 `git commit` 会直接失败。

面板本身是 AS 的 Git 工具窗口：分支栏（切换/新建/删除/远程）、`Changes` / `Log` 两个
列表、分组显示「已暂存 / 未暂存」、长按暂存/丢弃、点一行开一个 diff 标签页。
diff 用 `git diff` 的原始输出渲染（`DiffView`：绿底加行、红底减行、蓝底 hunk）。

## 命令面板与扩展（v1.15）

### 命令面板

左侧工具条多了一个 `>_` 图标（也可以在 ⋯ 菜单里点「命令面板…」），打开的就是 VS Code 那种
Quick Command 面板：顶部一个输入框，下面实时过滤所有命令——内置的（构建、安装 APK、保存、
Git 面板、扩展管理、工具链设置…）和扩展注册的命令都在同一张表里，点一行就执行。

### 扩展包结构

扩展就是一个目录（或一个 zip），`DexClassLoader` 把 `classes.dex` 挂到主 App 的 ClassLoader 下，
反射出 `entryClass` 并 cast 成 `IExtension`：

```
manifest.json  { id, name, version, author, description, entryClass }
classes.dex    d8 --min-api 24 转出来的扩展自己的类
```

扩展工程里要放一份 `com.apkbuilder.studio.ext.IExtension` / `ExtensionHost` 的同包名拷贝，
只参与编译、不打进扩展的 dex —— 运行时由主 App 提供，和 shared library 一个思路。

- 内置示例：`assets/extensions/hello.zip`（Hello Snippet，入门）、`assets/extensions/assist.zip`
  （Assist Kit：格式化 JSON / 切换行注释 / 选区大小写 / 快速打开工程文件 / 生成 README /
  源码统计 / 在终端跑 gradle clean）与 `assets/extensions/apkslim.zip`（APK Slim：构建后自动瘦身，
  清冗余条目 + 去掉本机用不到的 ABI）。扩展管理页空态一键安装。
- 扩展管理页：点一行看详情（状态、命令列表、入口类）→ 可「停用 / 启用」（停用后不加载、命令消失，
  状态持久化）或「卸载」；`⋯` 菜单里还有「重新加载扩展」「从 /sdcard/TermIDE/store 批量安装」
  「加载错误（N）」「扩展开发说明」。

### 宿主 API（`ExtensionHost`，v2）

| 分类 | 方法 | 说明 |
| --- | --- | --- |
| 编辑器 | `getEditorText()` · `getSelection()` · `insertText(s)` · `replaceSelection(s)` · `replaceRange(a,b,s)` · `setEditorText(s)` · `saveCurrentFile()` | 选区返回 `[start,end)`；替换只改编辑框，`saveCurrentFile()` 才落盘并触发 `file.save` |
| 工程文件 | `getProjectRoot()` · `getCurrentFile()` · `resolve(rel)` · `listFiles(dir)` · `readFile(rel)` · `writeFile(rel,text)` · `openFile(path)` | 全是工程内相对路径，`../`、绝对路径、软链跳出一律返回 null（安全边界）；读文件上限 4 MB；`listFiles` 目录以 `/` 结尾并已排序 |
| 交互 | `toast` · `showMessage(title,msg)` · `showMessage(title,msg,buttons,OnPick)` · `showInput` · `showQuickPick(title,items,OnPick)` | Quick Pick 就是 VS Code 的列表选择框；`OnPick` 回调下标，取消为 -1 |
| 终端 | `runInTerminal(cmd)` | 往当前终端会话发一行命令（自动补换行），面板折叠时自动展开 |
| 配置 | `getConfig(key,def)` · `setConfig(key,val)` | 按扩展 id 隔离的 SharedPreferences（`ext_cfg_<id>`） |
| 事件 | `onEvent("file.open"\|"file.save"\|"project.open"\|"build.start"\|"build.finish", (event,data)->…)` | 回调在 UI 线程执行；data 是文件 / 工程绝对路径，`build.finish` 的 data 是 gradle 退出码 |
| APK 优化器 | `registerApkOptimizer(name, ApkOptimizer)` · `ApkContext`：`entryNames()` · `entrySize(n)` · `readEntry(n)` · `removeEntry(n)` · `putEntry(n, bytes[, compress])` · `renameEntry(from,to)` · `log(msg)` · `getProjectRoot()` · `getApkName()` | 每次 ▶ 构建成功产出 APK 后按注册顺序执行；条目级改写，宿主负责打包、zipalign、用 debug key 重新签名；`AndroidManifest.xml` / `resources.arsc` / `classes*.dex` 删不掉也改不了名 |
| 其它 | `registerMenuItem(title,runnable)` · `log` · `getAppContext()` · `getExtensionDir()` | 注册的命令排在 ⋯ 菜单末尾，同时进入命令面板 |

约定：带「当前编辑器 / 当前工程」语义的调用在 UI 线程（命令回调、`OnPick` / `OnInput` / 事件回调里）
立刻生效，所以 `setEditorText(...)` 后紧跟 `saveCurrentFile()` 是同一个文本；在后台线程调用会自动
post 到 UI 线程（`saveCurrentFile()` 会等最多 3 秒拿返回值）。

### 构建后 APK 优化器（v1.16，v1.17 增强）

扩展可以注册 APK 优化器，对「构建出来的 APK 本身」做处理 —— 和 VS Code 扩展挂构建钩子一个思路：

```
▶ 构建 → gradle assembleDebug（成功退出）→ 扩展优化器按顺序改条目 → 写新 zip
       → zipalign -f -p 4 → apksigner sign（debug key）→ apksigner verify 自检
       → 备份原 APK（*.apk.orig）→ 原子替换原 APK → 弹出「APK 优化报告」
```

- **怎么感知构建结束**：build 命令末尾追加 `; echo $? > "$HOME/.termide_last_build"`，
  宿主每 400ms 轮询这个文件，读到退出码且为 0 时找本次新写的 `app/build/outputs/apk/**/*.apk` 来优化。
- **手动重跑**：`⋯` 菜单 / 命令面板的「优化已构建 APK（手动）」不重新构建，直接对当前工程
  `app/build/outputs/apk` 里已有的 APK 跑一遍流水线（装好扩展后想立刻试、或想重跑时用）。
- **改完为什么还能装**：APK 是带签名的 zip，改任何条目原签名都失效。宿主自动 `zipalign`（4 字节对齐，
  `-p` 页对齐 .so）后，用设备上 build-tools 自带的 `lib/apksigner.jar`（纯 Java CLI）在用户态 JDK 上
  执行 `ApkSignerTool sign --ks ~/.android/debug.keystore`（AGP 生成的那把 debug 证书，密码 `android`）
  重新签出 v2+v3 签名；**签完再 `apksigner verify` 自检一遍**，不通过就保留原 APK 不动。
- **优化器安全**：`ApkEdit` 保持原条目顺序与压缩方式（`resources.arsc` / `.so` 的 STORED 不破坏，CRC 重算），
  单个优化器抛异常会回滚它自己的改动并记入失败项；`AndroidManifest.xml` / `resources.arsc` / `classes*.dex`
  受保护；流水线任何一步失败都保留原 APK 不动。
- **备份 / 恢复**：第一次优化某 APK 前把原包备份为 `<名字>.apk.orig`（重新构建后自动换成新原件）；
  `⋯` 菜单「恢复优化前 APK（备份 .orig）」一键还原（可以不用重新构建就退回未优化的包）。
- **报告**：有改动或失败时弹「APK 优化报告」（每个优化器的说明 + 耗时 + `ctx.log` 明细 + 前后大小 / 百分比 / 耗时）；
  没改动只 toast。报告保存到 `files/last_opt_report.txt`，重启 App 后 `⋯` 菜单「上次 APK 优化报告」仍可回看。
- **扩展详情**：扩展管理页点开扩展，会列出它注册的 APK 优化器名（构建后自动执行）。
- **APK Slim 示例**：注册了两个优化器 —— `清冗余条目`（META-INF 根下的旧签名 / `.version` / `.kotlin_module`、
  `kotlin-tooling-metadata.json`、`DebugProbesKt.bin`）和 `去掉本机用不到的 ABI`（按本机
  `Build.SUPPORTED_ABIS` 删掉 `lib/<其他abi>/`，自用省体积；要分享给别的机型就停用这个扩展）。
- **注意**：需要 `sdk.zip` 里带 `lib/apksigner.jar`（`SDK_VERSION=3`，升级后会重解一次 25.8 MB 的 SDK 骨架），
  首次优化会起一次用户态 JVM，多花两三秒。

### 编译示例扩展

```sh
ANDROID_SDK_ROOT=/path/to/sdk bash tools/sample-ext/build.sh apkslim   # 或 assist / hello
```

`build.sh` 用 `sample-ext/src` 里的接口拷贝 javac 编译 → SDK 里最新的 `build-tools/*/lib/d8.jar`
转 dex → 打进 `app/src/main/assets/extensions/<name>.zip`（manifest + classes.dex 都在根目录）。
注意 34.0.0 自带的 d8 解析 javac 21 编出的匿名内部类会 NPE，脚本自动挑 SDK 里最新的 d8（35/36 正常）。
