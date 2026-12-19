package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.Layout;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 代码编辑器：左边行号，右边 EditText。
 *
 * 行号没有画在 EditText 里，而是单独一个 View 并排放。原因是 TextView 的
 * onDraw 内部会 translate 到 padding 内侧，canvas 的坐标系和「屏幕坐标」差一层，
 * 在上面画东西要靠猜。独立 View 的 canvas 原点就是自己左上角，配
 * {@code getTotalPaddingTop() + lineTop - scrollY} 这个公式是确定的。
 *
 * 高亮是防抖 180ms 后整篇重扫。300 KB 以上的文件自动放弃着色，避免滚动卡。
 */
public final class CodeEditor extends LinearLayout {

    public interface Listener {
        void onDirtyChanged(CodeEditor e, boolean dirty);

        void onCursorMoved(CodeEditor e, int line, int col);
    }

    private static final int MAX_FILE = 2 * 1024 * 1024;

    private final Gutter gutter;
    private final CodeEditText text;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

    private final Runnable rehighlight = this::doHighlight;

    private File file;
    private boolean dirty;
    private boolean loading;
    private Listener listener;
    private SyntaxHighlighter.Lang lang = SyntaxHighlighter.Lang.PLAIN;

    /** 每个逻辑行的起始偏移，行号显示与定位都靠它 */
    private int[] lineStarts = {0};

    public CodeEditor(Context c) {
        super(c);
        setOrientation(HORIZONTAL);
        setBackgroundColor(Theme.ED_BG);

        text = new CodeEditText(c);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        text.setTextColor(Theme.TEXT);
        text.setBackground(null);
        text.setIncludeFontPadding(false);
        text.setLineSpacing(0f, 1.12f);
        text.setGravity(Gravity.TOP | Gravity.START);
        text.setPadding(dp(10), dp(8), dp(10), dp(8));
        text.setHighlightColor(Theme.ED_SELECT);
        text.setHorizontallyScrolling(false);
        text.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);

        gutter = new Gutter(c);
        addView(gutter, new LayoutParams(gutterWidth(), ViewGroup.LayoutParams.MATCH_PARENT));
        addView(text, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        text.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (loading) return;
                rebuildLines(s);
                gutter.invalidate();
                scheduleHighlight();
                if (!dirty) {
                    dirty = true;
                    if (listener != null) listener.onDirtyChanged(CodeEditor.this, true);
                }
            }
        });

        text.setScrollListener(() -> gutter.invalidate());
        text.setSelectionListener(this::reportCursor);
    }

    /* ============================ 文件读写 ============================ */

    public void load(File f) throws IOException {
        long len = f.length();
        if (len > MAX_FILE) {
            throw new IOException("文件太大（" + (len / 1024 / 1024) + " MB），编辑器最多 2 MB");
        }
        this.file = f;
        this.lang = SyntaxHighlighter.detect(f.getName());

        loading = true;
        try {
            text.setText(read(f));
            text.setSelection(0);
        } finally {
            loading = false;
        }
        rebuildLines(text.getText());
        updateGutterWidth();
        gutter.invalidate();
        dirty = false;
        if (listener != null) listener.onDirtyChanged(this, false);
        scheduleHighlight();
        reportCursor();
    }

    /** 新建的空白文件：有路径但内容为空，第一次保存才落盘 */
    public void bindNew(File f) {
        this.file = f;
        this.lang = SyntaxHighlighter.detect(f.getName());
        loading = true;
        try {
            text.setText("");
        } finally {
            loading = false;
        }
        rebuildLines(text.getText());
        dirty = false;
        if (listener != null) listener.onDirtyChanged(this, false);
    }

    public void save() throws IOException {
        if (file == null) throw new IOException("没有关联文件");
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        write(file, text.getText().toString());
        dirty = false;
        if (listener != null) listener.onDirtyChanged(this, false);
    }

    public File getFile() {
        return file;
    }

    public boolean isDirty() {
        return dirty;
    }

    public String getText() {
        return text.getText().toString();
    }

    /** 在光标处插入文本（扩展生成代码片段用），会正常触发 dirty / 高亮 */
    public void insert(String s) {
        if (s == null || s.isEmpty()) return;
        int a = Math.min(text.getSelectionStart(), text.getSelectionEnd());
        int b = Math.max(text.getSelectionStart(), text.getSelectionEnd());
        if (a < 0) a = b = text.getText().length();
        text.getText().replace(a, b, s);
        text.setSelection(Math.min(a + s.length(), text.getText().length()));
        focus();
    }

    /** 当前选区 [start, end)（整篇偏移，已排序）；没有打开文件返回 {-1, -1} */
    public int[] selection() {
        if (file == null) return new int[]{-1, -1};
        int s = text.getSelectionStart();
        int e = text.getSelectionEnd();
        if (s < 0 || e < 0) {
            int n = text.length();
            return new int[]{n, n};
        }
        return s <= e ? new int[]{s, e} : new int[]{e, s};
    }

    /** 用 s 替换 [start, end)；越界下标夹到合法范围。替换后光标落在新片段末尾并聚焦（扩展命令用） */
    public void replaceRange(int start, int end, String s) {
        if (s == null) s = "";
        int len = text.length();
        start = Math.max(0, Math.min(start, len));
        end = Math.max(start, Math.min(end, len));
        text.getText().replace(start, end, s);
        text.setSelection(Math.min(start + s.length(), text.getText().length()));
        focus();
    }

    /** 整篇替换编辑器内容，光标尽量停在原位置；只改编辑框不落盘（正常走 watcher：标脏 + 重着色） */
    public void setContent(String s) {
        int pos = text.getSelectionStart();
        if (pos < 0) pos = 0;
        int end = text.length();
        text.getText().replace(0, end, s == null ? "" : s);
        text.setSelection(Math.min(pos, text.length()));
        focus();
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void focus() {
        text.requestFocus();
    }

    public void setTextSizeSp(float sp) {
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        updateGutterWidth();
        gutter.invalidate();
    }

    /* ============================ 内部 ============================ */

    private void scheduleHighlight() {
        ui.removeCallbacks(rehighlight);
        ui.postDelayed(rehighlight, 180);
    }

    private void doHighlight() {
        SyntaxHighlighter.apply(text.getText(), lang);
    }

    private void rebuildLines(CharSequence s) {
        int n = s.length();
        int count = 1;
        for (int i = 0; i < n; i++) if (s.charAt(i) == '\n') count++;
        int[] arr = new int[count];
        int k = 1;
        for (int i = 0; i < n; i++) if (s.charAt(i) == '\n') arr[k++] = i + 1;
        boolean grew = String.valueOf(arr.length).length() > String.valueOf(lineStarts.length).length();
        lineStarts = arr;
        if (grew) updateGutterWidth();
    }

    private void updateGutterWidth() {
        int w = gutterWidth();
        ViewGroup.LayoutParams lp = gutter.getLayoutParams();
        if (lp != null && lp.width != w) {
            lp.width = w;
            gutter.setLayoutParams(lp);
        }
    }

    private int gutterWidth() {
        int digits = Math.max(2, String.valueOf(lineStarts.length).length());
        Paint p = gutter.paint();
        p.setTextSize(text.getTextSize() * 0.82f);
        float cw = p.measureText("0");
        return Math.round(cw * digits + dp(14));
    }

    /** 二分找某个偏移属于第几行（0 基） */
    private int lineOf(int offset) {
        int lo = 0;
        int hi = lineStarts.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (lineStarts[mid] <= offset) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    public void reportCursor() {
        Layout l = text.getLayout();
        if (l == null || listener == null) return;
        int sel = text.getSelectionStart();
        if (sel < 0) sel = 0;
        if (sel > text.length()) sel = text.length();
        int line = l.getLineForOffset(sel);
        int col = sel - l.getLineStart(line);
        listener.onCursorMoved(this, lineOf(sel) + 1, col + 1);
    }

    private int dp(int v) {
        return Theme.dp(getContext(), v);
    }

    /* ============================ 行号 ============================ */

    private final class Gutter extends View {

        private final Paint bg = new Paint();
        private final Paint line = new Paint();
        private final Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cur = new Paint();

        Gutter(Context c) {
            super(c);
            bg.setColor(Theme.ED_GUTTER_BG);
            line.setColor(Theme.LINE_SOFT);
            num.setTypeface(Typeface.MONOSPACE);
            num.setTextAlign(Paint.Align.RIGHT);
            cur.setColor(Theme.ED_CURRENT_LINE);
        }

        Paint paint() {
            return num;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            canvas.drawRect(0, 0, w, h, bg);

            Layout l = text.getLayout();
            if (l == null) {
                canvas.drawRect(w - dp(1), 0, w, h, line);
                return;
            }

            num.setTextSize(text.getTextSize() * 0.82f);
            int scrollY = text.getScrollY();
            int padTop = text.getTotalPaddingTop();
            int top = Math.max(0, scrollY - padTop);
            int first = l.getLineForVertical(top);
            int last = l.getLineForVertical(top + h);

            int curLine = lineOf(Math.max(0, text.getSelectionStart()));

            for (int v = first; v <= last && v < l.getLineCount(); v++) {
                int start = l.getLineStart(v);
                boolean head = start == 0
                        || (start <= text.length() && start > 0 && text.getText().charAt(start - 1) == '\n');
                if (!head) continue;

                int idx = lineOf(start);
                float y = padTop + l.getLineBaseline(v) - scrollY;
                if (y < -dp(20) || y > h + dp(20)) continue;

                if (idx == curLine) {
                    /* 用 lineTop/lineBottom 而不是基线上下去估，才能和编辑器里的
                       当前行底色严格对齐 */
                    int lt = padTop + l.getLineTop(v) - scrollY;
                    int lb = padTop + l.getLineBottom(v) - scrollY;
                    canvas.drawRect(0, lt, w, lb, cur);
                    num.setColor(Theme.ED_GUTTER_CUR);
                } else {
                    num.setColor(Theme.ED_GUTTER_FG);
                }
                canvas.drawText(String.valueOf(idx + 1), w - dp(7), y, num);
            }

            canvas.drawRect(w - dp(1), 0, w, h, line);
        }
    }

    /* ============================ EditText ============================ */

    private static final class CodeEditText extends EditText {

        private final Paint linePaint = new Paint();
        private Runnable scrollListener;
        private Runnable selectionListener;

        CodeEditText(Context c) {
            super(c);
            linePaint.setColor(Theme.ED_CURRENT_LINE);
        }

        void setScrollListener(Runnable r) {
            scrollListener = r;
        }

        void setSelectionListener(Runnable r) {
            selectionListener = r;
        }

        /**
         * 当前行底色。画在 super.onDraw 之前，文字压在上面。
         *
         * onDraw 拿到的 canvas 已经被父容器平移过（减掉了自己的 scroll），
         * 所以纵向要再补一个 -getScrollY()，和行号栏的公式一致。
         */
        @Override
        protected void onDraw(Canvas canvas) {
            Layout l = getLayout();
            if (l != null) {
                int sel = getSelectionStart();
                if (sel < 0) sel = 0;
                if (sel > length()) sel = length();
                int ln = l.getLineForOffset(sel);
                float top = getTotalPaddingTop() + l.getLineTop(ln) - getScrollY();
                float bot = getTotalPaddingTop() + l.getLineBottom(ln) - getScrollY();
                canvas.drawRect(0, top, getWidth(), bot, linePaint);
            }
            super.onDraw(canvas);
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldL, int oldT) {
            super.onScrollChanged(l, t, oldL, oldT);
            if (scrollListener != null) scrollListener.run();
        }

        @Override
        protected void onSelectionChanged(int selStart, int selEnd) {
            super.onSelectionChanged(selStart, selEnd);
            /* 当前行高亮要跟着光标走 */
            invalidate();
            if (selectionListener != null) selectionListener.run();
        }
    }

    /* ============================ IO ============================ */

    private static String read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, (int) f.length()));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String s = new String(out.toByteArray(), StandardCharsets.UTF_8);
            /* 去掉 UTF-8 BOM，否则第一行会显示成乱码方块 */
            if (s.startsWith("\uFEFF")) s = s.substring(1);
            return s;
        }
    }

    private static void write(File f, String s) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }
}
