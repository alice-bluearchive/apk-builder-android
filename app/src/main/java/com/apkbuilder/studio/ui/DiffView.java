package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 只读的 unified diff 视图，配色照 Android Studio 的 diff：
 * 绿底加行、红底减行、蓝底 hunk 头、灰字文件头。
 *
 * 滚动是「外套竖滚、内套横滚」：代码不折行，横向拖动能看到长行；
 * 竖着拖时事件落在外层 ScrollView 上，两向都不打架。
 */
public final class DiffView extends FrameLayout {

    private static final int MAX_LINES = 6000;

    private final TextView head;
    private final TextView body;

    public DiffView(Context c) {
        super(c);
        setBackgroundColor(Theme.ED_BG);

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);

        head = new TextView(c);
        head.setTextSize(10.5f);
        head.setTypeface(Typeface.MONOSPACE);
        head.setTextColor(Theme.TEXT_DIM);
        head.setSingleLine(true);
        head.setBackgroundColor(Theme.SURFACE);
        head.setPadding(Theme.dp(c, 10), Theme.dp(c, 6), Theme.dp(c, 10), Theme.dp(c, 6));
        box.addView(head, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        View line = new View(c);
        line.setBackgroundColor(Theme.LINE);
        box.addView(line, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 1));

        body = new TextView(c);
        body.setTextSize(11.5f);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextColor(Theme.TEXT_DIM);
        body.setHorizontallyScrolling(true);
        body.setPadding(Theme.dp(c, 8), Theme.dp(c, 6), Theme.dp(c, 8), Theme.dp(c, 16));
        body.setTextIsSelectable(true);

        HorizontalScrollView h = new HorizontalScrollView(c);
        h.setHorizontalScrollBarEnabled(true);
        h.addView(body, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        ScrollView v = new ScrollView(c);
        v.setFillViewport(true);
        v.addView(h, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        box.addView(v, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        addView(box, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
    }

    public void setContent(String title, String subtitle, String diff) {
        head.setText(subtitle == null || subtitle.isEmpty()
                ? title : title + "    " + subtitle);
        body.setText(render(diff));
        body.scrollTo(0, 0);
    }

    private CharSequence render(String diff) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (diff == null) diff = "";
        String[] lines = diff.split("\n", -1);
        int n = Math.min(lines.length, MAX_LINES);
        for (int i = 0; i < n; i++) {
            String ln = lines[i];
            int start = sb.length();
            sb.append(ln);
            int end = sb.length();

            if (ln.startsWith("+++") || ln.startsWith("---") || ln.startsWith("diff --git")
                    || ln.startsWith("index ") || ln.startsWith("new file")
                    || ln.startsWith("deleted file") || ln.startsWith("old mode")
                    || ln.startsWith("new mode") || ln.startsWith("similarity")) {
                sb.setSpan(new ForegroundColorSpan(Theme.TEXT_FAINT), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (ln.startsWith("@@")) {
                sb.setSpan(new ForegroundColorSpan(Theme.DIFF_HUNK_FG), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(Theme.DIFF_HUNK_BG), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (ln.startsWith("+")) {
                sb.setSpan(new ForegroundColorSpan(Theme.DIFF_ADD_FG), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(Theme.DIFF_ADD_BG), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (ln.startsWith("-")) {
                sb.setSpan(new ForegroundColorSpan(Theme.DIFF_DEL_FG), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(Theme.DIFF_DEL_BG), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                sb.setSpan(new ForegroundColorSpan(Theme.TEXT_DIM), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            sb.append('\n');
        }
        if (lines.length > MAX_LINES) {
            sb.append("…（差异过长，只显示前 ").append(String.valueOf(MAX_LINES)).append(" 行）");
        }
        return sb;
    }

    /** 空状态：没有差异时给一句说明，不要留一片黑 */
    public void setEmpty(String title, String message) {
        head.setText(title);
        body.setText(message);
        body.setTextColor(Theme.TEXT_FAINT);
        body.setGravity(Gravity.CENTER);
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
    }
}
