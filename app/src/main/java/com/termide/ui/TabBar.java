package com.termide.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 标签栏。每个标签是「图标 + 标题 + ×」，选中时底色变亮并在底部压一条强调线。
 * 用 HorizontalScrollView 横着放，标签多了自己滚。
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
        setBackgroundColor(Theme.SURFACE);
        setFillViewport(false);

        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Theme.dp(c, 4), 0, Theme.dp(c, 4), 0);
        addView(row, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public int add(String icon, String title) {
        Chip chip = new Chip(getContext());
        chip.index = chips.size();
        chips.add(chip);
        row.addView(chip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chip.bind(icon, title, false);
        return chip.index;
    }

    public void setTitle(int i, String title, boolean dirty) {
        if (i < 0 || i >= chips.size()) return;
        Chip c = chips.get(i);
        c.bind(c.iconText, title, dirty);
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

    public void select(int i) {
        if (i < 0 || i >= chips.size()) return;
        selected = i;
        for (int k = 0; k < chips.size(); k++) chips.get(k).setActive(k == i);
        final View target = chips.get(i);
        post(() -> {
            int x = target.getLeft() - Theme.dp(getContext(), 24);
            smoothScrollTo(Math.max(0, x), 0);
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

        private final TextView icon;
        private final TextView title;
        private final View underline;
        private final GradientDrawable bg = new GradientDrawable();

        int index;
        String iconText = "";

        Chip(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setClickable(true);

            bg.setCornerRadius(Theme.dp(c, 7));

            LinearLayout top = new LinearLayout(c);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.setPadding(Theme.dp(c, 9), 0, Theme.dp(c, 4), 0);
            top.setBackground(bg);

            icon = new TextView(c);
            icon.setTypeface(Typeface.MONOSPACE);
            icon.setTextSize(9.5f);
            icon.setGravity(Gravity.CENTER);
            top.addView(icon, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

            title = new TextView(c);
            title.setTextSize(12f);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            title.setPadding(Theme.dp(c, 5), 0, Theme.dp(c, 6), 0);
            title.setMaxWidth(Theme.dp(c, 130));
            top.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView close = new TextView(c);
            close.setText("×");
            close.setTextSize(14f);
            close.setGravity(Gravity.CENTER);
            close.setPadding(Theme.dp(c, 4), 0, Theme.dp(c, 7), 0);
            close.setOnClickListener(v -> {
                if (listener != null) listener.onClose(index);
            });
            top.addView(close, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

            addView(top, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));

            underline = new View(c);
            underline.setBackgroundColor(Theme.ACCENT);
            addView(underline, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(c, 2)));

            setOnClickListener(v -> {
                if (listener != null) listener.onSelect(index);
            });
        }

        void bind(String iconText, String text, boolean dirty) {
            this.iconText = iconText;
            icon.setText(iconText);
            title.setText(dirty ? text + " ●" : text);
        }

        void setActive(boolean active) {
            bg.setColor(active ? Theme.SURFACE_2 : 0x00000000);
            underline.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            title.setTextColor(active ? Theme.TEXT : Theme.TEXT_DIM);
            icon.setTextColor(active ? Theme.ACCENT : Theme.TEXT_FAINT);
        }
    }
}
