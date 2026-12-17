package com.apkbuilder.studio.terminal;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.content.Context;

/**
 * 终端视图：把 {@link TerminalEmulator} 的字符网格画到 Canvas 上。
 *
 * 性能上的两个要点：
 *  1. 同一行里连续、同一样式的字符合并成一次 drawText —— 否则一行 100 格就是 100 次
 *     绘制调用，滚动时会明显掉帧。
 *  2. 输出洪流时不每来一个字节就 invalidate，由外部按帧合并（见 postUpdate）。
 */
public final class TerminalView extends View {

    public interface Callbacks {
        /** 视口尺寸变化（行列数），需要同步给 pty */
        void onResize(int rows, int cols);

        /** 用户点屏幕，该弹输入法了 */
        void onTap();
    }

    /* 和 Android Studio 编辑器同色，终端面板嵌在 IDE 里不会割裂 */
    private static final int DEFAULT_FG = 0xFFBCBEC4;
    private static final int DEFAULT_BG = 0xFF1E1F22;

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint();
    private final Paint cursorPaint = new Paint();
    private final Paint decoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetricsInt fm = new Paint.FontMetricsInt();

    private final int[] palette = new int[256];

    private TerminalEmulator emu;
    private Callbacks callbacks;

    private float cellW = 12f;
    private float cellH = 24f;
    private float textSizePx;
    private int rows = 24;
    private int cols = 80;

    private int scrollOffset;      // 0 = 贴着底（实时），>0 = 往回翻了几行
    /** 拖动时攒下的像素，够一格才翻一行（GestureDetector 每次回调的 dy 可能远小于一行高） */
    private float scrollAccum;
    private boolean blinkOn = true;
    private long lastBlink;

    private final GestureDetector gestures;

    public TerminalView(Context context) {
        super(context);
        setBackgroundColor(DEFAULT_BG);
        setFocusable(true);
        setFocusableInTouchMode(true);

        textSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f,
                getResources().getDisplayMetrics());
        textPaint.setTypeface(Typeface.MONOSPACE);
        textPaint.setTextSize(textSizePx);
        textPaint.setColor(DEFAULT_FG);

        decoPaint.setStyle(Paint.Style.STROKE);
        decoPaint.setStrokeWidth(Math.max(1f, 1f * getResources().getDisplayMetrics().density));

        hintPaint.setColor(0xFF7F848E);
        hintPaint.setTextSize(textSizePx * 0.7f);
        hintPaint.setTypeface(Typeface.MONOSPACE);

        buildPalette();
        updateMetrics();

        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;   // 先接住，否则后面的 scroll 收不到
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (callbacks != null) callbacks.onTap();
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                /* GestureDetector 的 dy = 上次焦点 Y - 本次焦点 Y：手指往上推为正。
                 * 终端的历史在「上面」，所以手指往下拉（dy < 0）应该翻出更早的内容 ——
                 * 也就是 scrollOffset 变大，方向与 dy 相反。 */
                scrollByPixels(-dy);
                return true;
            }
        });
    }

    public void setEmulator(TerminalEmulator e) {
        this.emu = e;
        recalcGrid();
    }

    public void setCallbacks(Callbacks c) {
        this.callbacks = c;
    }

    public void setTextSizeSp(float sp) {
        textSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp,
                getResources().getDisplayMetrics());
        textPaint.setTextSize(textSizePx);
        hintPaint.setTextSize(textSizePx * 0.7f);
        updateMetrics();
        recalcGrid();
        invalidate();
    }

    public float getTextSizeSp() {
        return textSizePx / getResources().getDisplayMetrics().scaledDensity;
    }

    /**
     * 手机竖屏按 14sp 排不下 40 列，敲一条 `java -version` 都要折行。
     * 首次布局后按目标列数收一次字号（cellW 与字号近似线性，一次算够）。
     * 只缩不放：字号已经够小就保持原样，用户后面还能用菜单里的缩放调回去。
     */
    public void fitColumns(int targetCols, float minSp) {
        if (emu == null || getWidth() <= 0 || cellW <= 0f) return;
        int now = (int) (getWidth() / cellW);
        if (now <= 0 || now >= targetCols) return;
        float sp = getTextSizeSp();
        float want = sp * now / targetCols;
        if (want < minSp) want = minSp;
        if (want >= sp - 0.05f) return;
        setTextSizeSp(want);
    }

    private void updateMetrics() {
        textPaint.getFontMetricsInt(fm);
        cellH = fm.descent - fm.ascent;
        cellW = textPaint.measureText("M");
        if (cellW <= 0) cellW = textSizePx * 0.6f;
    }

    private void buildPalette() {
        int[] base = {
                0xFF20242B, 0xFFE06C75, 0xFF98C379, 0xFFE5C07B,
                0xFF61AFEF, 0xFFC678DD, 0xFF56B6C2, 0xFFAEB3BB,
                0xFF5C6370, 0xFFFF7B86, 0xFFB5E890, 0xFFFFD68A,
                0xFF7CC5FF, 0xFFDDA0F0, 0xFF6FD3DE, 0xFFFFFFFF,
        };
        System.arraycopy(base, 0, palette, 0, 16);
        int[] lv = {0, 95, 135, 175, 215, 255};
        for (int r = 0; r < 6; r++) {
            for (int g = 0; g < 6; g++) {
                for (int b = 0; b < 6; b++) {
                    palette[16 + r * 36 + g * 6 + b] =
                            0xFF000000 | (lv[r] << 16) | (lv[g] << 8) | lv[b];
                }
            }
        }
        for (int i = 0; i < 24; i++) {
            int v = 8 + i * 10;
            palette[232 + i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
    }

    private int resolve(int color, boolean background) {
        if (color == TerminalEmulator.COLOR_DEFAULT) return background ? DEFAULT_BG : DEFAULT_FG;
        if ((color & TerminalEmulator.TRUECOLOR_FLAG) != 0) {
            return 0xFF000000 | (color & 0xFFFFFF);
        }
        int idx = color & 0xFF;
        return palette[idx];
    }

    private int fgOf(TerminalEmulator.Line line, int x) {
        int fg = line.fg[x];
        int bg = line.bg[x];
        int attr = line.attr[x] & 0xFF;

        if ((attr & TerminalEmulator.ATTR_INVERSE) != 0) {
            int t = fg;
            fg = (bg == TerminalEmulator.COLOR_DEFAULT) ? 0x0F : bg;
            bg = t;
        }
        boolean bold = (attr & TerminalEmulator.ATTR_BOLD) != 0;
        if (bold && fg >= 0 && fg < 8) fg += 8;   /* 粗体点亮成亮色，和常见终端一致 */

        int c = resolve(fg, false);
        if ((attr & TerminalEmulator.ATTR_HIDDEN) != 0) c = resolve(bg, true);
        if ((attr & TerminalEmulator.ATTR_DIM) != 0) c = dim(c, 0.55f);
        return c;
    }

    private static int dim(int argb, float f) {
        int a = (argb >>> 24) & 0xFF;
        int r = (int) (((argb >> 16) & 0xFF) * f);
        int g = (int) (((argb >> 8) & 0xFF) * f);
        int b = (int) ((argb & 0xFF) * f);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private void recalcGrid() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || emu == null) return;
        int newCols = Math.max(4, (int) (w / cellW));
        int newRows = Math.max(2, (int) (h / cellH));
        if (newCols != cols || newRows != rows) {
            cols = newCols;
            rows = newRows;
            /* 行数/列数一变，旧的历史偏移就对不上新网格了，直接回到底部 */
            scrollOffset = 0;
            scrollAccum = 0f;
            emu.resize(rows, cols);
            if (callbacks != null) callbacks.onResize(rows, cols);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recalcGrid();
    }

    /** 输出线程叫它：合并到下一帧，避免每个字节都重绘 */
    public void postUpdate() {
        postInvalidateOnAnimation();
    }

    public int getRows() {
        return rows;
    }

    public int getCols() {
        return cols;
    }

    /**
     * 按「内容跟随手指」的方向滚动：dy 为正 = 想看更早的历史（scrollOffset 增大）。
     * 像素先累加再换算成行，慢速拖动也不会一格都翻不动。
     */
    private void scrollByPixels(float dy) {
        if (emu == null) return;
        int hist = emu.historySize();
        if (hist <= 0) {
            scrollOffset = 0;
            scrollAccum = 0f;
            return;
        }
        scrollAccum += dy;
        int delta = (int) (scrollAccum / cellH);
        if (delta == 0) return;
        scrollAccum -= delta * cellH;

        int next = Math.max(0, Math.min(hist, scrollOffset + delta));
        if (next == scrollOffset) {
            /* 已经到头了，别让多出来的位移攒着，否则反向时要先「还债」 */
            scrollAccum = 0f;
            return;
        }
        scrollOffset = next;
        if (scrollOffset == 0 || scrollOffset == hist) scrollAccum = 0f;
        invalidate();
    }

    public void scrollToBottom() {
        scrollAccum = 0f;
        if (scrollOffset != 0) {
            scrollOffset = 0;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            scrollAccum = 0f;
            scrollToBottomIfTappingWhileScrolled(event);
        }
        return gestures.onTouchEvent(event) || super.onTouchEvent(event);
    }

    private void scrollToBottomIfTappingWhileScrolled(MotionEvent e) {
        /* 点一下（不是拖）时回到底部；拖动由 onScroll 处理 */
    }

    private TerminalEmulator.Line lineForViewRow(int y) {
        if (emu == null) return null;
        if (scrollOffset <= 0) return emu.screenLine(y);
        int histSize = emu.historySize();
        int abs = histSize + rows - 1 - scrollOffset - (rows - 1 - y);
        if (abs < histSize) return emu.historyLine(abs);
        return emu.screenLine(abs - histSize);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (emu == null) return;

        canvas.drawColor(DEFAULT_BG);
        int drawRows = Math.min(rows, (int) (getHeight() / cellH) + 1);
        for (int y = 0; y < drawRows; y++) {
            TerminalEmulator.Line line = lineForViewRow(y);
            if (line == null) continue;
            drawBackgrounds(canvas, line, y);
            drawText(canvas, line, y);
        }

        boolean live = scrollOffset == 0;
        /* 焦点在隐藏的 EditText 上（输入法要求），所以不能拿 hasFocus() 判断光标该不该画 */
        if (live && emu.isCursorVisible()) drawCursor(canvas);
        if (!live) drawScrollHint(canvas);

        /* 光标闪烁：只在贴底且可见时跑定时重绘 */
        if (live && emu.isCursorVisible()) {
            long now = System.currentTimeMillis();
            if (now - lastBlink > 500) {
                lastBlink = now;
                blinkOn = !blinkOn;
                postInvalidateDelayed(500);
            }
        } else {
            blinkOn = true;
        }
    }

    private void drawBackgrounds(Canvas canvas, TerminalEmulator.Line line, int y) {
        int n = Math.min(line.ch.length, cols);
        int x = 0;
        while (x < n) {
            int bg = line.bg[x];
            int start = x;
            while (x < n && line.bg[x] == bg) x++;
            if (bg == TerminalEmulator.COLOR_DEFAULT) continue;
            bgPaint.setColor(resolve(bg, true));
            canvas.drawRect(start * cellW, y * cellH, x * cellW, (y + 1) * cellH, bgPaint);
        }
    }

    private void drawText(Canvas canvas, TerminalEmulator.Line line, int y) {
        int n = Math.min(line.ch.length, cols);
        float baseline = y * cellH - fm.ascent;
        int x = 0;
        while (x < n) {
            int cp = line.ch[x];
            if (cp == 0 || cp == TerminalEmulator.WIDE_CONT) {
                x++;
                continue;
            }
            int start = x;
            int fg = line.fg[x];
            int bg = line.bg[x];
            int attr = line.attr[x] & 0xFF;

            StringBuilder run = new StringBuilder();
            while (x < n) {
                int c2 = line.ch[x];
                if (c2 == 0 || c2 == TerminalEmulator.WIDE_CONT) break;
                if (line.fg[x] != fg || line.bg[x] != bg || (line.attr[x] & 0xFF) != attr) break;
                if (TerminalEmulator.charWidth(c2) != 1) break;
                run.appendCodePoint(c2);
                x++;
            }

            textPaint.setColor(fgOf(line, start));
            textPaint.setFakeBoldText((attr & TerminalEmulator.ATTR_BOLD) != 0);
            textPaint.setTextSkewX((attr & TerminalEmulator.ATTR_ITALIC) != 0 ? -0.25f : 0f);

            if (run.length() == 0) {
                /* 宽字符：单独画，它占两格宽 */
                canvas.drawText(new String(Character.toChars(cp)), start * cellW, baseline, textPaint);
                x++;
                start = -1;
                continue;
            }
            canvas.drawText(run, 0, run.length(), start * cellW, baseline, textPaint);

            if ((attr & (TerminalEmulator.ATTR_UNDERLINE | TerminalEmulator.ATTR_STRIKE)) != 0) {
                decoPaint.setColor(textPaint.getColor());
                float x0 = start * cellW;
                float x1 = x * cellW;
                if ((attr & TerminalEmulator.ATTR_UNDERLINE) != 0) {
                    float uy = y * cellH + cellH - fm.descent * 0.5f;
                    canvas.drawLine(x0, uy, x1, uy, decoPaint);
                }
                if ((attr & TerminalEmulator.ATTR_STRIKE) != 0) {
                    float sy = y * cellH + cellH * 0.55f;
                    canvas.drawLine(x0, sy, x1, sy, decoPaint);
                }
            }
        }
        textPaint.setFakeBoldText(false);
        textPaint.setTextSkewX(0f);
    }

    private void drawCursor(Canvas canvas) {
        if (!blinkOn) return;
        int cx = emu.getCursorCol();
        int cy = emu.getCursorRow();
        float x0 = cx * cellW;
        float y0 = cy * cellH;
        cursorPaint.setColor(0xFF66D9A6);
        canvas.drawRect(x0, y0, x0 + cellW, y0 + cellH, cursorPaint);

        /* 光标格里的字符反色画一遍，别让字被方块盖住 */
        TerminalEmulator.Line line = emu.screenLine(cy);
        if (line != null && cx < line.ch.length) {
            int cp = line.ch[cx];
            if (cp != 0 && cp != TerminalEmulator.WIDE_CONT) {
                textPaint.setColor(DEFAULT_BG);
                textPaint.setFakeBoldText(false);
                textPaint.setTextSkewX(0f);
                canvas.drawText(new String(Character.toChars(cp)), x0, y0 - fm.ascent, textPaint);
            }
        }
    }

    private void drawScrollHint(Canvas canvas) {
        String s = "↑ " + scrollOffset;
        float w = hintPaint.measureText(s) + 16;
        bgPaint.setColor(0xCC1B1F26);
        canvas.drawRect(getWidth() - w, 0, getWidth(), cellH * 1.2f, bgPaint);
        hintPaint.setColor(0xFF9AA1AC);
        canvas.drawText(s, getWidth() - w + 8, cellH * 0.9f, hintPaint);
    }
}
