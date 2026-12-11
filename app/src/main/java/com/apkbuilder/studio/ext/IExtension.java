package com.apkbuilder.studio.ext;

/**
 * 扩展接口。扩展工程里要放一份「同包名同签名」的拷贝，编译时不打包进扩展的 dex，
 * 运行时由主 App 的 ClassLoader 提供 —— 和 Android 的 shared library 一个思路。
 */
public interface IExtension {

    String getId();

    String getName();

    String getVersion();

    /** 扩展被加载时调用，一般在这里 host.registerMenuItem(...) 注册入口 */
    void onLoad(ExtensionHost host);

    /** 卸载 / 重载前调用 */
    void onUnload();
}
