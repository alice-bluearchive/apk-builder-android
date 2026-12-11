package com.apkbuilder.studio.ext;

import android.content.Context;

import java.io.File;

/** 扩展能用到的主程序能力。只暴露必要的部分，别让扩展摸到 Activity。 */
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

    /** 注册一个出现在 ⋯ 菜单里的命令 */
    void registerMenuItem(String title, Runnable action);

    void log(String msg);

    void toast(String msg);

    void showMessage(String title, String message);

    void showInput(String title, String hint, String defaultValue, OnInput onOk);

    /** 扩展自己的目录（放资源、配置） */
    File getExtensionDir();

    interface OnInput {
        void onInput(String text);
    }
}
