package com.example.hello;

import com.apkbuilder.studio.ext.ExtensionHost;
import com.apkbuilder.studio.ext.IExtension;

/**
 * 示例扩展：演示 host API 的几个能力。
 *
 * 编译（PC 上）：
 *   javac -cp android.jar -d out src/com/apkbuilder/studio/ext/*.java src/com/example/hello/*.java
 *   d8 --min-api 24 --lib android.jar --output dex out/com/example/hello/*.class
 * 打包：manifest.json + classes.dex 一起 zip 起来。
 */
public final class HelloExtension implements IExtension {

    private ExtensionHost host;

    @Override
    public String getId() {
        return "hello";
    }

    @Override
    public String getName() {
        return "Hello Snippet";
    }

    @Override
    public String getVersion() {
        return "1.0";
    }

    @Override
    public void onLoad(final ExtensionHost host) {
        this.host = host;

        host.registerMenuItem("Hello：插入一行 Log.d", new Runnable() {
            @Override
            public void run() {
                host.insertText("Log.d(\"TermIDE\", \"hello from extension\");\n");
                host.toast("已插入 Log.d");
            }
        });

        host.registerMenuItem("Hello：统计当前文件", new Runnable() {
            @Override
            public void run() {
                String text = host.getEditorText();
                int lines = text.isEmpty() ? 0 : text.split("\n", -1).length;
                host.showMessage("Hello Snippet",
                        "当前文件 " + lines + " 行 / " + text.length() + " 字符\n"
                                + "工程目录：" + (host.getProjectRoot() == null
                                ? "（没有打开）" : host.getProjectRoot().getName()));
            }
        });

        host.registerMenuItem("Hello：插入文件头注释", new Runnable() {
            @Override
            public void run() {
                host.showInput("文件头注释", "写点说明", "", new ExtensionHost.OnInput() {
                    @Override
                    public void onInput(String s) {
                        host.insertText("// " + s + "\n");
                    }
                });
            }
        });

        host.log("loaded");
    }

    @Override
    public void onUnload() {
        if (host != null) host.log("unloaded");
    }
}
