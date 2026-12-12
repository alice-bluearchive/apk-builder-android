把 JDK 17、Gradle 8.11.1、Android SDK 和整套离线 Maven 仓库塞进 APK 的安卓 IDE。
装完就能在手机上改代码、跑 `gradle assembleDebug`、出 APK，**全程不需要联网、不需要电脑**。

## 安装

- 架构 **arm64-v8a**，系统 **Android 7.0（API 24）** 及以上
- 首次启动会在终端里解压约 350 MB 工具链（JDK / Gradle / SDK / 离线仓库），之后秒开
- 想用 `/sdcard` 当工作区，需要授予「所有文件访问权限」；只玩私有目录可以不授
- debug 签名，可以直接覆盖升级；**和旧包 `com.termide` 不互通**（包名已改）

## 功能

- **真终端**：`fork` + `posix_openpt` + `TIOCSCTTY` 起真 pty，bash 是交互式 shell（Ctrl-C / Tab 补全 / 历史 / vim / top 都能用）
- **Android Studio 风格界面**：左侧工具窗口条、编辑器标签、底部 Terminal 工具窗口、状态栏；Darcula 语法着色、行号、当前行高亮
- **离线构建**：内置 AGP 8.7.2 与工具链，`gradle assembleDebug` 在真机上出包；示例工程 `~/hello` 开箱即用
- **文件树**：可切换根目录（`~` / `/sdcard` / `/sdcard/TermIDE` / 手输），记住上次的选择
- **Git 工具窗口**：直接用用户态里的真 git（不是 JGit），分支栏、Changes / Log、已暂存/未暂存分组、提交对话框、只读 diff 标签页
- **扩展系统**：`manifest.json + classes.dex`，DexClassLoader 加载，扩展可以往 ⋯ 菜单里注册命令

## 这一版修掉的问题

- **离线仓库解压残缺 → gradle 满屏 `Could not find ...parent`**
  以前用 part1 里的 `com/android/tools/build/gradle` 目录当「已解压」标志，part1 一解完就为真；
  首次安装要解 350 MB，中途划掉 App 就会留下半棵树，而且**永远不再重解**。
  现在改成「三卷全部解完 + 哨兵校验通过」才写 `.m2-ver`，并且先解到 `m2.tmp` 再原子改名 ——
  正式目录永远只有完整树，被杀也只留临时目录，下次启动自动重来。
- **换包名后点终端就闪退**
  `pty.c` 里 JNI 符号写死了 `Java_com_termide_terminal_Pty_*`，包名改成 `com.apkbuilder.studio` 后
  VM 找不到实现（`UnsatisfiedLinkError`）。符号已改名，并加了 `JNI_OnLoad` + `RegisterNatives`，
  以后改包名不用再动 C 代码。
- **工具窗口的「最大化 / 关闭」点不到**
  页签是 `FrameLayout`，里面一条 `MATCH_PARENT` 宽的下划线把 `WRAP_CONTENT` 的父容器撑满整行，
  两个按钮被推到屏幕外。下划线改成 `dispatchDraw` 里画矩形。
- **发布包改由 CI 从源码现取现编**
  1.6 起本页的 APK 完全是 GitHub Actions 跑出来的：仓库只存源码，JDK / Gradle / SDK / 离线仓库
  现场生成；离线仓库改走 Maven Central 镜像，避开 Actions 出口 IP 的 429 限流。
  附件里的 `SHA256SUMS.txt` 与实际包一致，可自行校验。

## 从源码构建

仓库只存源码，工具链资产由 CI 现取现打：

```
python3 tools/fetch_assets.py     # 从 Gradle / Termux / Android SDK 上游生成 8 个资产包
bash tools/build_native.sh        # 编 libpty / libjava_shim / libtoolstub
./gradlew :app:assembleDebug
```

校验值见附件 `SHA256SUMS.txt`。

## 已知限制

- 终端不支持鼠标上报、括号粘贴、OSC 52（剪贴板）
- 只验证过 `assembleDebug`；`installDebug` 需要 adb，暂不支持
- 内置 git 是 `NO_CURL` 编的，`https://` 远程拉不动，`git://` 和本地路径可以；面板里只做「设置 origin」，push/pull 请回终端
- 编辑器没有自动缩进、括号补全
