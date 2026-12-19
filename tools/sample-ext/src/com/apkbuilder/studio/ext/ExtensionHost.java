package com.apkbuilder.studio.ext;

import android.content.Context;

import java.io.File;

/**
 * 扩展能用到的主程序能力（宿主 API）。只暴露必要的部分，别让扩展摸到 Activity。
 *
 * 设计参照 VS Code 的扩展 API（vscode 命名空间）按手机上用得着的场景切了一刀：
 *   - 编辑器：读全文 / 读选区 / 换选区 / 换任意区间 / 整篇替换 / 保存当前文件；
 *   - 工程文件：相对路径解析（越界拒绝）、列目录、读 / 写文本、打开文件；
 *   - 交互：toast、消息框（可带按钮）、输入框、快速选择（Quick Pick）；
 *   - 终端：往当前会话发一条命令；
 *   - 配置：按扩展 id 隔离的 key-value；
 *   - 事件：file.open / file.save / project.open / build.start。
 *
 * 约定：带「当前编辑器 / 当前工程」语义的方法，在 UI 线程调用会立刻生效（返回值可信）；
 * 在后台线程调用时会 post 到 UI 线程执行。
 */
public interface ExtensionHost {

    Context getAppContext();

    /** 当前工程根目录（找不到就是 null） */
    File getProjectRoot();

    /** 当前编辑器里的文件（diff 标签 / 欢迎页时为 null） */
    File getCurrentFile();

    /** 当前编辑器的全部文本；没有打开文件时返回空串 */
    String getEditorText();

    /** 在光标处插入文本（扩展生成代码片段用） */
    void insertText(String text);

    /** 注册一个出现在 ⋯ 菜单和命令面板里的命令 */
    void registerMenuItem(String title, Runnable action);

    void log(String msg);

    void toast(String msg);

    void showMessage(String title, String message);

    void showInput(String title, String hint, String defaultValue, OnInput onOk);

    /** 扩展自己的目录（放资源、配置） */
    File getExtensionDir();

    /* ==================== v2：编辑器选区 / 替换 ==================== */

    /** 当前编辑器的选区 [start, end)，整篇文本偏移，已排序；未选中时 start == end。没有打开文件返回 {-1, -1} */
    int[] getSelection();

    /** 用 text 替换当前选区（没有选区就插在光标处）；没有打开文件时什么都不做 */
    void replaceSelection(String text);

    /** 用 text 替换编辑器文本的 [start, end) 区间；越界的下标会夹到合法范围。只改编辑框，不落盘 */
    void replaceRange(int start, int end, String text);

    /** 整篇替换当前编辑器文本；光标尽量留在原位。只改编辑框，不落盘 */
    void setEditorText(String text);

    /** 立即把当前编辑器内容写回磁盘文件；没有打开文件或失败返回 false */
    boolean saveCurrentFile();

    /* ==================== v2：工程内文件（相对路径） ==================== */

    /** 相对路径 → 工程内的 File；越出工程根（../、绝对路径、软链跳出去）或没打开工程返回 null */
    File resolve(String relativePath);

    /** 列工程内某目录（"" = 工程根）的直接子项：已排序，目录以 "/" 结尾；失败返回空数组 */
    String[] listFiles(String relativeDir);

    /** 读工程内文本文件（UTF-8，上限 4 MB）；失败返回 null */
    String readFile(String relativePath);

    /** 写工程内文本文件（UTF-8，自动建父目录，覆盖写）；成功返回 true */
    boolean writeFile(String relativePath, String content);

    /** 在编辑器里打开文件（工程内相对路径，或存在的绝对路径）；成功返回 true */
    boolean openFile(String path);

    /* ==================== v2：终端 / 交互 ==================== */

    /** 往当前终端会话发送一条命令（自动补换行）；终端没起来时 toast 提示 */
    void runInTerminal(String command);

    /** 快速选择列表（VS Code Quick Pick）：回调选中下标，取消为 -1 */
    void showQuickPick(String title, String[] items, OnPick onPick);

    /** 带按钮的消息框：回调被点按钮的下标，直接关掉为 -1 */
    void showMessage(String title, String message, String[] buttons, OnPick onPick);

    /* ==================== v2：配置 / 事件 ==================== */

    /** 扩展私有配置（按扩展 id 隔离的 SharedPreferences） */
    String getConfig(String key, String defaultValue);

    void setConfig(String key, String value);

    /**
     * 监听宿主事件（回调在 UI 线程执行，抛异常只记日志）：
     * <pre>
     *   file.open     data = 文件绝对路径
     *   file.save     data = 文件绝对路径
     *   project.open  data = 工程根绝对路径
     *   build.start   data = 工程根绝对路径
     * </pre>
     */
    void onEvent(String event, EventListener listener);

    interface OnInput {
        void onInput(String text);
    }

    interface OnPick {
        /** index = -1 表示取消 / 关闭 */
        void onPick(int index);
    }

    interface EventListener {
        void onEvent(String event, String data);
    }
}
