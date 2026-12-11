package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 编辑器标签栏，照 Android Studio 的样子做：
 *
 * - 标签之间 1dp 竖线，靠父容器底色透出来；
 * - 选中的标签底色与编辑器一致（#1E1F22），视觉上和下方内容连成一片；
 * - 选中标签顶部压一条 2dp 的蓝线（IntelliJ 的标志性做法）；
 * - 标题前面是文件类型小方块，后面是关闭按钮。
 *
 * 高度固定 34dp，标签多了横向滚动。
 */
public final class TabBar extends HorizontalScrollView {

    public interface Listener {
        void onSelect(int index);

        void onClose(int index);
    }

    private final LinearLayout row;
    private final List<Chip> chips = new ArrayList<>();
    private Listener listener;
    private int selected = -1;

    public TabBar(Context c) {
        super(c);
        setHorizontalScrollBarEnabled(false);
        setFillViewport(false);
        /*
         * 标签栏本身铺 SURFACE；里面的 row 铺 LINE —— chip 之间留 1dp 缝，
         * 缝里透出 row 的底色就成了分隔线。chips 没占满时右边仍是 SURFACE，
         * 不会出现一条突兀的亮带。
         */
        setBackgroundColor(Theme.SURFACE);

        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Theme.LINE);
        addView(row, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public int add(String title) {
        return add(title, title);
    }

    /**
     * @param badgeName 用来选图标/底色的名字。diff 标签的标题是 "foo.java (diff)"，
     *                  但徽标仍要按 foo.java 来认，所以单独传一份。
     */
    public int add(String title, String badgeName) {
        Chip chip = new Chip(getContext());
        chip.index = chips.size();
        chips.add(chip);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.rightMargin = 1;   // 透出父容器底色，形成 1dp 竖分隔
        row.addView(chip, lp);

        chip.bind(title, badgeName, false);
        return chip.index;
    }

    public void setTitle(int i, String title, boolean dirty) {
        if (i < 0 || i >= chips.size()) return;
        chips.get(i).bind(title, title, dirty);
    }

    public void remove(int i) {
        if (i < 0 || i >= chips.size()) return;
        row.removeView(chips.remove(i));
        for (int k = 0; k < chips.size(); k++) chips.get(k).index = k;
        if (chips.isEmpty()) {
            selected = -1;
        } else {
            if (selected >= chips.size()) selected = chips.size() - 1;
            if (selected < 0) selected = 0;
            select(selected);
        }
    }

    /** -1 表示没有任何标签被选中（全部关闭，显示欢迎页） */
    public void select(int i) {
        selected = i;
        for (int k = 0; k < chips.size(); k++) chips.get(k).setActive(k == i);
        if (i < 0 || i >= chips.size()) return;
        final View target = chips.get(i);
        post(() -> {
            /* 已经完整可见就别动，免得点一下标签整条就滚 */
            int left = target.getLeft();
            int right = target.getRight();
            int cur = getScrollX();
            if (left < cur || right > cur + getWidth()) {
                smoothScrollTo(Math.max(0, left - Theme.dp(getContext(), 24)), 0);
            }
        });
        if (listener != null) listener.onSelect(i);
    }

    public int getSelected() {
        return selected;
    }

    public int size() {
        return chips.size();
    }

    private final class Chip extends LinearLayout {

        private final View topLine;
        private final LinearLayout body;
        private final FileTypeBadge badge;
        private final TextView title;
        private final ToolIcon close;
        private final GradientDrawable bg = new GradientDrawable();

        int index;

        Chip(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setClickable(true);
            /* 底色铺在整个 chip 上：顶部那条 2dp 线隐藏时才不会露出 row 的 LINE 色 */
            bg.setColor(Theme.SURFACE);
            setBackground(bg);

            topLine = new View(c);
            topLine.setBackgroundColor(Theme.ACCENT);
            addView(topLine, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 2)));

            body = new LinearLayout(c);
            body.setOrientation(HORIZONTAL);
            body.setGravity(Gravity.CENTER_VERTICAL);
            body.setPadding(Theme.dp(c, 8), 0, Theme.dp(c, 3), 0);
            addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));

            badge = new FileTypeBadge(c, 13);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    Theme.dp(c, 13), Theme.dp(c, 13));
            blp.rightMargin = Theme.dp(c, 6);
            body.addView(badge, blp);

            title = new TextView(c);
            title.setTextSize(12f);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            title.setMaxWidth(Theme.dp(c, 132));
            body.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

            FrameLayout closeBox = new FrameLayout(c);
            close = new ToolIcon(c, ToolIcon.CLOSE, 11);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    Theme.dp(c, 11), Theme.dp(c, 11), Gravity.CENTER);
            closeBox.addView(close, clp);
            closeBox.setPadding(Theme.dp(c, 3), 0, Theme.dp(c, 3), 0);
            closeBox.setOnClickListener(v -> {
                if (listener != null) listener.onClose(index);
            });
            body.addView(closeBox, new LinearLayout.LayoutParams(
                    Theme.dp(c, 22), ViewGroup.LayoutParams.MATCH_PARENT));

            setOnClickListener(v -> {
                if (listener != null) listener.onSelect(index);
            });
        }

        void bind(String text, String badgeName, boolean dirty) {
            badge.bind(badgeName == null ? text : badgeName);
            title.setText(dirty ? text + " *" : text);
        }

        void setActive(boolean active) {
            bg.setColor(active ? Theme.ED_BG : Theme.SURFACE);
            topLine.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            title.setTextColor(active ? Theme.TEXT : Theme.TEXT_DIM);
            close.setColor(active ? Theme.TEXT_DIM : Theme.TEXT_FAINT);
        }
    }
}
