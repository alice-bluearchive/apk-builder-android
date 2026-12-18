package com.apkbuilder.studio.project;

import java.io.File;

/** 项目列表里的一行 */
public final class ProjectInfo {
    public File dir;
    public String name;
    /** 模板 id：empty / counter / login / blank（只用于画预览图和标签） */
    public String typeId = "empty";
    /** 列表里显示的类型名 */
    public String typeName = "工程";
    public String pkg = "";
    /** 工程语言："java" 或 "kotlin" */
    public String lang = "java";
    public int color = Templates.COLORS[0];
    /** 上次打开时间，0 表示从没打开过 */
    public long lastOpened;
}
