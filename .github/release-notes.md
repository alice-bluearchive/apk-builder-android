把 JDK 17、Gradle 8.11.1、Android SDK 和整套离线 Maven 仓库塞进 APK 的安卓 IDE。
装完就能在手机上改代码、跑 `gradle assembleDebug`、出 APK，**全程不需要联网、不需要电脑**。

## 安装

- 架构 **arm64-v8a**，系统 **Android 7.0（API 24）** 及以上
- 首次启动先在进度页后台解压约 350 MB 工具链（JDK / Gradle / SDK / 离线仓库），解完自动进项目列表；之后秒开
- 想用 `/sdcard` 当工作区，需要授予「所有文件访问权限」；只玩私有目录可以不授
- debug 签名，可以直接覆盖升级；**和旧包 `com.termide` 不互通**（包名已改）

## 这一版更新（v1.17）

- **APK 优化器增强（v1.16 那套的补充）**：
  - `⋯` 菜单（和命令面板）新增 **「优化已构建 APK（手动）」**：不用重新构建，直接对当前工程
    `app/build/outputs/apk` 里已有的 APK 跑一遍优化流水线（装好扩展后想立刻试、或想再跑一遍时用）。
  - **重新签名后自检**：签完再跑一遍 `apksigner verify`，不通过就保留原 APK 不动，不出坏包。
  - **原 APK 自动备份 + 一键恢复**：首次优化前把原包备份为 `<名字>.apk.orig`（重新构建后自动换成新原件），
    新的菜单项「恢复优化前 APK（备份 .orig）」可以直接还原，不用重新构建就能退回未优化的包。
  - **优化报告落盘**：上次报告保存到 `files/last_opt_report.txt`，重启 App 后「上次 APK 优化报告」仍可回看；
    报告里每个优化器后面标注耗时（ms）。
  - **扩展详情页**显示该扩展注册的 APK 优化器（几个、叫什么）。
- 其余内容与 v1.16 相同。

## v1.16 更新

- **扩展新能力：构建后 APK 优化器** —— 用扩展的形式对**构建出来的 APK 本身**做优化（类似 VS Code 扩展挂构建钩子）：
  - 扩展里 `host.registerApkOptimizer("名字", ctx -> { ... })` 注册优化器；点 ▶ 构建成功后按注册顺序自动执行。
  - `ApkContext` 提供条目级操作：`entryNames()` / `entrySize()` / `readEntry()` / `removeEntry()` /
    `putEntry(name, bytes[, compress])` / `renameEntry()` / `log()`；`AndroidManifest.xml`、`resources.arsc`、
    `classes*.dex` 受保护删不掉；单个优化器出错只回滚它自己的改动。
  - 宿主统一收尾：重写 zip（保持条目顺序与压缩方式）→ `zipalign -f -p 4` → 用 `apksigner`（build-tools 里的
    `lib/apksigner.jar`，跑在用户态 JDK 上）以 AGP 的 debug 证书重新签出 v2+v3 签名 → 原子替换原 APK。
    改完签名仍和原 debug 包一致，可直接覆盖安装。
  - 有改动或失败会弹「APK 优化报告」（优化说明 + 明细 + 前后大小 / 比例 / 耗时）；`⋯` 菜单新增「上次 APK 优化报告」。
  - 新增事件 `build.finish`（data = gradle 退出码）。
  - 新内置示例扩展 **APK Slim**（`apkslim.zip`）：清冗余条目（META-INF 旧签名 / `.version` / `.kotlin_module`、
    `kotlin-tooling-metadata.json`、`DebugProbesKt.bin`）+ 去掉本机 `SUPPORTED_ABIS` 用不到的 `lib/<abi>/`；
    扩展管理页空态一键安装。
  - `sdk.zip` 补带 `build-tools/34.0.0/lib/apksigner.jar`（`SDK_VERSION=3`，升级后首次启动会重解一次 SDK 骨架）。
- 其余内容与 v1.15 相同。

## v1.15 更新

- **命令面板（VS Code 风格）**：左侧工具条新增 `>_` 图标（⋯ 菜单也有「命令面板…」），
  顶部输入框实时筛选所有命令——内置命令（构建、安装 APK、保存、Git 面板、扩展管理、工具链设置…）
  和扩展注册的命令都在同一张表里，点一行即执行。
- **扩展（插件）系统升级到 v2：从「只能注册菜单命令」变成 VS Code 式辅助 API**
  - 编辑器：读选区 `getSelection()`、替换选区 / 任意区间 `replaceRange()`、整篇替换 `setEditorText()`、
    立即保存 `saveCurrentFile()`；
  - 工程文件（相对路径、越界拒绝）：`resolve` / `listFiles` / `readFile` / `writeFile` / `openFile`；
  - 交互：Quick Pick 列表选择 `showQuickPick`、带按钮消息 `showMessage(..., buttons, cb)`；
  - 终端：`runInTerminal("gradle clean")`；
  - 配置与事件：按扩展隔离的 `getConfig/setConfig`；事件 `file.open` / `file.save` / `project.open` / `build.start`；
  - 扩展管理页支持 **停用 / 启用**（持久化，停用后不加载、命令消失）、详情里列出已注册命令、查看加载错误、
    扩展开发说明。
  - 界面：命令面板与扩展列表都来自扩展实时注册的内容（`MenuItem` 带上来源扩展名）。
- **新增内置示例扩展 Assist Kit（`assist.zip`）**：格式化 JSON（当前文件）、切换行注释（选中行或当前行）、
  选区转大写 / 转小写、快速打开工程文件…（Quick Pick）、新建 README.md（工程根）、配置 README 简介、
  插入当前时间、在终端运行 `gradle clean`、统计工程源码（app/src/main）。扩展管理页空态一键安装。
- 旧的 Hello Snippet 示例、旧扩展二进制保持兼容（接口只增不改）。
- `tools/sample-ext/build.sh`：一条命令编译打包示例扩展（自动挑选 SDK 里最新的 d8）。

## v1.14 更新

- **工程不再「应用内一份 + 复制到 sdcard 一份」，直接在 `/sdcard/TermIDE` 上操作**
  - 示例工程 `hello` 只保留 `/sdcard/TermIDE/hello` 一份，`~/hello` 改成指向它的软链
    （终端里 `cd ~/hello` 和文件管理器里看到的是同一个目录）；旧安装留在私有目录里的那份连同 `build/` 一并清掉。
  - 还没授权存储权限时建在应用私有 `files/projects` 里的工程，授权后自动搬进 `/sdcard/TermIDE`
    （`build/`、`.gradle/`、`.kotlin/` 这些产物不搬，到新位置重新编即可），不再占双份空间。
  - 新建项目照旧直接建在 `/sdcard/TermIDE/<项目名>`；`▶` 构建对软链路径也会先规范化再决定工程缓存位置。
- 其余内容与 v1.13 相同。

## v1.13 更新

- **修掉切到自定义 JDK 后构建报 `ClassNotFoundException: javacMain`**
  自定义 JDK（如 Termux 的 openjdk-21）解压后目录里没有 `lib/aptools.jar`（javac 的入口类），
  shim 的 javac 分支按 `$JAVA_HOME/lib/aptools.jar` 找不到类就挂了。现在每次启动都会把
  APK 里的 `aptools.jar` 补到当前 JDK 的 `lib/` 下；JDK 21 下 `hello` 已在真机上 BUILD SUCCESSFUL。
- **覆盖安装 App 后自定义 JDK 不再悄悄退回内置 JDK 17**
  `ToolchainManager.jdkDir()` 原来检查 `bin/java` 是否存在，但 `bin/java` 是指向 nativeLibraryDir 的软链，
  覆盖安装后 nativeLibraryDir 变了软链悬空 → 判定自定义 JDK 失效、退回内置。现在只认 `lib/modules`，
  软链由 `Bootstrap.stepLinks()` 每次启动重建。
- **「去设置」允许安装未知应用后自动继续安装更稳**
  部分 ROM 把开关写进 AppOps 有延迟，onResume 当下 `canRequestPackageInstalls()` 可能还是 false；
  现在返回后每 600ms 复查一次（最多 5 次），开了就自动拉起安装器。
- 其余内容与 v1.12 相同。

## v1.12 更新

- **安装 APK**：编辑器 `⋯` 菜单和欢迎页新增「安装 APK」，自动找当前工程 `app/build/outputs/apk` 下的构建产物
  （多个时让你选），通过系统安装器直接安装；Android 8+ 首次会引导去打开「允许安装未知应用」，返回后自动继续。
  用自带的只读 `ApkProvider` 走 `content://`，不暴露 `file://`。
- **打开项目默认进 Activity 源码**：从项目列表 / 新建向导进工程时，自动在编辑器里打开 `MainActivity.java`
  （Kotlin 工程是 `MainActivity.kt`；找不到就退到第一个 `*Activity.*` / `.kt` / `.java`），不用再自己去文件树里翻。
- **开始支持 Kotlin**：新建项目向导的「开发语言」可以选 Java / Kotlin；Kotlin 会生成 `MainActivity.kt`
  （空活动 / 计数器 / 登录页三套模板都有 Kotlin 版）、`build.gradle` 挂上 Kotlin 2.0.21 插件；
  离线仓库的 seed 新增「Kotlin 链路」工程，把 KGP、编译器、stdlib 全部打进 m2（`M2_VERSION` 升到 4，升级会重解一次离线仓库）。
- **自定义 Gradle / JDK 版本**：项目列表页脚和编辑器菜单都能进「工具链设置」：
  - JDK：默认从 Termux 镜像源（默认清华 TUNA，可改成官方源）按 `openjdk-<版本>` 下载 aarch64 deb
    （17 / 21 / 25），也支持自定义 URL（deb 或 zip）；手机上用纯 Java 解 ar + data.tar.xz + tar
    （自带 xz 库），裁掉 jmods/demo/man/include，补齐 shim 库和 cacerts。
  - Gradle：填版本号从镜像下载 `gradle-<版本>-bin.zip`（默认腾讯云镜像，也可自定义 URL / 官方地址）。
  - 已安装列表点一行即可切换，随时切回内置 JDK 17 / Gradle 8.11.1；切换后回编辑器自动重跑 Bootstrap 并重启终端会话。
- 其余内容与 v1.11 相同。

## v1.11 更新

- **修掉「升级到 1.10 后构建仍报缺 kotlin-reflect 1.9.20」**
  1.10 的 APK 里已经带了补好的离线仓库，但 `Bootstrap.stepRepos()` 发现手机上旧 m2 目录的
  `.m2-ver` 还是 2、哨兵文件也都在，就判定「解压过了」直接跳过 —— 旧仓库里缺的 jar 永远补不上。
  现在离线仓库版本号升到 **3**，并把 `kotlin-reflect-1.9.20.jar` 加进哨兵：
  升级后首次启动会自动重解一遍 m2（进度页会显示「解压离线 Maven 仓库」，约 1 分钟），之后构建正常。
- 其余内容与 v1.10 相同（终端滚动方向修正、kotlin-reflect 1.9.20、新建项目向导修复）。

## v1.10 更新

- **终端滚动方向修正**
  以前手指往下拉（想翻看更早的输出）反而往底部跑、往上推才翻历史，方向是反的。
  现在和普通列表一致：内容跟着手指走（下拉看历史、上推回底部）；
  同时改成按像素累加再换算成行，慢速拖动也能一格一格地翻。
- **离线仓库补上 `kotlin-reflect:1.9.20`**
  v1.8/v1.9 的 m2 资产里只有 `kotlin-reflect 2.0.21`（被 androidx 依赖顶上去的版本），
  而纯 Java 工程（内置示例 `hello`、新建向导生成的工程）解析依赖时只会要 `1.9.20`，
  点 ▶ 会报 `Could not find org.jetbrains.kotlin:kotlin-reflect:1.9.20`、BUILD FAILED。
  现在 `tools/fetch_assets.py` 的 seed 工程用单独一个配置把 `1.9.20` 原样拉进离线仓库，
  两个版本都在，hello 和新建工程都能离线编过。
- 其余内容与 v1.9 相同（含新建项目向导空白修复）。

## v1.9 修复

- **「新建项目」页空白（v1.8 的回归）**
  v1.8 进入「新建项目」后只显示顶部标题栏，下面是一整块灰，底部「取消 / 创建」也找不到，
  看起来像页面没加载出来。原因是顶部栏下面的两条分隔线：它们是普通 `View` 但没给高度，
  竖直 `LinearLayout` 给 `WRAP_CONTENT` 子 View 的规格是 `AT_MOST`，而 `View.getDefaultSize()`
  对 `AT_MOST` 会直接取满整个可用高度 —— 一条分隔线就把 `ScrollView` 挤成 0 高、底部栏顶出屏幕。
  现在两条分隔线固定 1px 高，向导内容（模板卡片 / 名称包名 / 主题色色板 / 预览 / 底部按钮）完整显示。
- 其余内容与 v1.8 相同。

## v1.8 新增

- **启动改成项目列表**（Android Studio Welcome 屏风格）
  顶部 Logo + 环境状态胶囊，「新建项目」「打开项目…」两个大按钮，下面是最近项目卡片：
  迷你手机示意图、类型标签、包名、上次打开时间；点卡片带工程路径进编辑器。
  按返回键先关标签，标签关完再按一次回到项目列表。
- **首次启动在后台解压**
  以前是一进 App 就进 IDE、在终端里刷解压日志。现在先进「正在准备构建环境」进度页：
  总进度条 + 百分比 + 当前步骤（解压 JDK 17 / Android SDK / Gradle 8.11.1 / 离线 Maven 仓库 / 链接可执行文件…）
  + 最近几行日志，失败时显示原因并可重试。工具链就绪后自动淡入项目列表，以后再启动直接进列表。
- **新建项目向导**
  - **项目类型**：空活动 / 计数器 / 登录页 / 空白工程，每张卡片带模板示意图；
  - **主题色**：16 色色板，选中后模板卡片与右侧大预览实时变色；
  - 项目名自动推包名（`My Application` → `com.example.myapplication`），可手改；
  - 保存位置默认 `/sdcard/TermIDE/<项目名>`（未授权时退到应用私有目录并提示一键授权）。
- **主题色真正写进生成的工程**
  生成 `colors.xml`（colorPrimary / colorPrimaryDark / colorAccent / colorOnPrimary / colorSurface，
  由主题色按亮度算出前景色与浅色底）、`themes.xml`（`android:Theme.Material.Light.NoActionBar`）、
  主题色向量启动图标 `ic_launcher.xml`；模板界面全部用 `R.color.*`，改色只改一处。
- 生成的工程与示例 `hello` 同构（AGP 8.7.2 / compileSdk 35 / buildTools 34.0.0 / Java 17），
  仓库仍由 `init.d` 离线脚本注入；创建完直接进入编辑器，点 ▶ 即可构建。

## 功能

- **真终端**：`fork` + `posix_openpt` + `TIOCSCTTY` 起真 pty，bash 是交互式 shell（Ctrl-C / Tab 补全 / 历史 / vim / top 都能用）
- **Android Studio 风格界面**：左侧工具窗口条、编辑器标签、底部 Terminal 工具窗口、状态栏；Darcula 语法着色、行号、当前行高亮
- **离线构建**：内置 AGP 8.7.2 与工具链，`gradle assembleDebug` 在真机上出包；示例工程 `~/hello` 开箱即用
- **文件树**：可切换根目录（`~` / `/sdcard` / `/sdcard/TermIDE` / 手输），记住上次的选择
- **Git 工具窗口**：Termux 官方 git 2.56.1（含 `git-remote-http` + libcurl + openssl 4），`https://`、`git://`、本地路径都能拉；分支栏、Changes / Log、暂存/丢弃、提交对话框、只读 diff 标签页
- **扩展系统**：`manifest.json + classes.dex`，DexClassLoader 加载，扩展可以往 ⋯ 菜单里注册命令

## 从源码构建

仓库只存源码，工具链资产由 CI 现取现打：

```
python3 tools/fetch_assets.py     # 从 Gradle / Termux / Android SDK 上游生成 8 个资产包
bash tools/build_native.sh        # 编 libpty / libjava_shim / libtoolstub
./gradlew :app:assembleDebug
```

校验值见附件 `SHA256SUMS.txt`（每次 CI 构建的哈希都不同，判断版本请看包内 `versionName`）。

## 已知限制

- 终端不支持鼠标上报、括号粘贴、OSC 52（剪贴板）
- 只验证过 `assembleDebug`；`installDebug` 需要 adb，暂不支持
- 新建项目仅支持 Java（离线工具链只内置了 Java 编译器）
- 项目类型目前四套骨架：空活动 / 计数器 / 登录页 / 空白工程，界面是代码搭的（不用 XML 布局）
- 编辑器没有自动缩进、括号补全
