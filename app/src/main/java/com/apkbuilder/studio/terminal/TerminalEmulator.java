package com.apkbuilder.studio.terminal;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * VT100 / xterm 终端状态机。
 *
 * 自己实现而不引库的原因：需要的东西其实不多（光标、清屏、颜色、滚动区、备用屏），
 * 但要正确处理「输出被切在半个字符中间」「CJK 宽字符占两格」「滚动区」这些细节，
 * 自己写反而更可控，也不给构建链添依赖。
 *
 * 线程模型：append() 在读线程里跑，resize()/读取在 UI 线程，所以对外方法都加锁。
 */
public final class TerminalEmulator {

    public interface Responder {
        /** 终端需要回话时（如 \e[6n 查询光标位置）把字节写回 pty */
        void send(String data);
    }

    // 单元格属性位
    public static final int ATTR_BOLD = 1;
    public static final int ATTR_DIM = 2;
    public static final int ATTR_ITALIC = 4;
    public static final int ATTR_UNDERLINE = 8;
    public static final int ATTR_INVERSE = 16;
    public static final int ATTR_STRIKE = 32;
    public static final int ATTR_HIDDEN = 64;

    /** 宽字符的后半格：本格不画字，只为占位与背景色 */
    public static final int WIDE_CONT = -1;

    // 颜色编码：-1 默认；0..255 调色板；bit24 置位表示 24 位真彩（低三位字节是 RGB）
    public static final int COLOR_DEFAULT = -1;
    public static final int TRUECOLOR_FLAG = 0x01000000;

    private static final int S_GROUND = 0, S_ESC = 1, S_CSI = 2, S_OSC = 3, S_CHARSET = 4;
    private static final int MAX_PARAM = 24;

    /** 一行：码点 + 前景 + 背景 + 属性 */
    public static final class Line {
        public final int[] ch;
        public final int[] fg;
        public final int[] bg;
        public final byte[] attr;
        public final int cols;

        Line(int cols) {
            this.cols = cols;
            ch = new int[cols];
            fg = new int[cols];
            bg = new int[cols];
            attr = new byte[cols];
            Arrays.fill(fg, COLOR_DEFAULT);
            Arrays.fill(bg, COLOR_DEFAULT);
        }

        void clear(int from, int to) {
            if (from < 0) from = 0;
            if (to > cols) to = cols;
            if (from >= to) return;
            Arrays.fill(ch, from, to, 0);
            Arrays.fill(fg, from, to, COLOR_DEFAULT);
            Arrays.fill(bg, from, to, COLOR_DEFAULT);
            Arrays.fill(attr, from, to, (byte) 0);
        }

        Line resized(int newCols) {
            Line n = new Line(newCols);
            int k = Math.min(cols, newCols);
            System.arraycopy(ch, 0, n.ch, 0, k);
            System.arraycopy(fg, 0, n.fg, 0, k);
            System.arraycopy(bg, 0, n.bg, 0, k);
            System.arraycopy(attr, 0, n.attr, 0, k);
            /* 截断时如果正切在宽字符中间，把残留的半格涂成空白 */
            if (k > 0 && n.ch[k - 1] == WIDE_CONT) n.ch[k - 1] = 0;
            return n;
        }
    }

    private int rows;
    private int cols;
    private Line[] screen;

    private final ArrayList<Line> history = new ArrayList<>();
    private int historyLimit = 4000;

    private int cx;
    private int cy;
    private int top;          // 滚动区上边界
    private int bottom;       // 滚动区下边界
    private boolean wrapPending;
    private boolean insertMode;
    private boolean cursorVisible = true;
    private boolean autowrap = true;

    private int curFg = COLOR_DEFAULT;
    private int curBg = COLOR_DEFAULT;
    private int curAttr;
    private int lastChar = ' ';

    private int saveX, saveY, saveFg, saveBg, saveAttr;
    private Line[] savedScreen;
    private int savedCx, savedCy;
    private boolean altScreen;

    private int state = S_GROUND;
    private final int[] p = new int[MAX_PARAM];
    private final boolean[] has = new boolean[MAX_PARAM];
    private int pn;
    private char priv;
    private char inter;

    private int utfNeed;
    private int utfCp;

    private volatile Responder responder;

    public TerminalEmulator(int rows, int cols) {
        this.rows = Math.max(1, rows);
        this.cols = Math.max(1, cols);
        this.screen = blankScreen();
        this.top = 0;
        this.bottom = this.rows - 1;
    }

    public void setResponder(Responder r) {
        this.responder = r;
    }

    private Line[] blankScreen() {
        Line[] s = new Line[rows];
        for (int i = 0; i < rows; i++) s[i] = new Line(cols);
        return s;
    }

    // ============================ 输入 ============================

    public synchronized void append(byte[] data, int len) {
        for (int i = 0; i < len; i++) feed(data[i] & 0xFF);
    }

    public synchronized void appendText(String text) {
        byte[] b = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        append(b, b.length);
    }

    /** UTF-8 手工解码：pty 的读边界可能落在一个多字节字符中间，解码状态必须跨调用保留 */
    private void feed(int b) {
        if (utfNeed > 0) {
            if ((b & 0xC0) == 0x80) {
                utfCp = (utfCp << 6) | (b & 0x3F);
                if (--utfNeed == 0) handleChar(utfCp);
                return;
            }
            /* 非法续字节：吐出替换符，然后把这个字节当新字符重新处理 */
            utfNeed = 0;
            handleChar(0xFFFD);
        }
        if (b < 0x80) {
            handleChar(b);
        } else if ((b & 0xE0) == 0xC0) {
            utfCp = b & 0x1F;
            utfNeed = 1;
        } else if ((b & 0xF0) == 0xE0) {
            utfCp = b & 0x0F;
            utfNeed = 2;
        } else if ((b & 0xF8) == 0xF0) {
            utfCp = b & 0x07;
            utfNeed = 3;
        } else {
            handleChar(0xFFFD);
        }
    }

    private void handleChar(int c) {
        switch (state) {
            case S_GROUND: ground(c); break;
            case S_ESC: esc(c); break;
            case S_CSI: csi(c); break;
            case S_OSC: osc(c); break;
            case S_CHARSET: state = S_GROUND; break;  // 字符集指定：吃掉后面那个字符
            default: state = S_GROUND; break;
        }
    }

    private void ground(int c) {
        if (c == 0x1B) {
            state = S_ESC;
            return;
        }
        if (c < 0x20) {
            switch (c) {
                case 0x08: /* BS */ if (cx > 0) cx--; wrapPending = false; break;
                case 0x09: /* HT */ cx = Math.min(cols - 1, (cx / 8 + 1) * 8); break;
                case 0x0A: /* LF */
                case 0x0B: /* VT */
                case 0x0C: /* FF */ lf(); break;
                case 0x0D: /* CR */ cx = 0; wrapPending = false; break;
                case 0x07: /* BEL */ break;
                default: break;
            }
            return;
        }
        if (c == 0x7F) return;
        put(c);
    }

    private void esc(int c) {
        state = S_GROUND;
        switch (c) {
            case '[': resetParams(); state = S_CSI; break;
            case ']': state = S_OSC; break;
            case 'P': state = S_OSC; break;   /* DCS：内容丢弃 */
            case '7': saveCursor(); break;
            case '8': restoreCursor(); break;
            case 'D': lf(); break;
            case 'E': cx = 0; lf(); break;
            case 'M': revIndex(); break;
            case 'c': reset(); break;
            case '(':
            case ')':
            case '*':
            case '+':
            case '-':
            case '.':
            case '/':
            case '#':
                state = S_CHARSET;
                break;
            default: break;
        }
    }

    /** OSC（\e] ... BEL 或 ST）：改标题、设配色这类，先整体丢弃 */
    private void osc(int c) {
        if (c == 0x07 || c == 0x1B) state = S_GROUND;
    }

    private void resetParams() {
        Arrays.fill(p, 0);
        Arrays.fill(has, false);
        pn = 0;
        priv = 0;
        inter = 0;
    }

    private void csi(int c) {
        if (c == 0x1B) {
            state = S_ESC;
            return;
        }
        if (c >= '0' && c <= '9') {
            p[pn] = p[pn] * 10 + (c - '0');
            has[pn] = true;
            return;
        }
        if (c == ';' || c == ':') {
            if (pn < MAX_PARAM - 1) pn++;
            return;
        }
        if (c == '?' || c == '>' || c == '<' || c == '=') {
            priv = (char) c;
            return;
        }
        if (c >= 0x20 && c <= 0x2F) {
            inter = (char) c;
            return;
        }
        if (c < 0x40 || c > 0x7E) return;

        dispatchCsi((char) c);
        state = S_GROUND;
        resetParams();
    }

    private int a(int i) {
        return i <= pn && has[i] ? p[i] : 0;
    }

    private int ad(int i, int def) {
        int v = a(i);
        return v == 0 ? def : v;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private void dispatchCsi(char f) {
        int n = ad(0, 1);
        switch (f) {
            case 'A': cy = clamp(cy - n, top, bottom); wrapPending = false; break;
            case 'B':
            case 'e': cy = clamp(cy + n, top, bottom); wrapPending = false; break;
            case 'C':
            case 'a': cx = Math.min(cols - 1, cx + n); wrapPending = false; break;
            case 'D': cx = Math.max(0, cx - n); wrapPending = false; break;
            case 'E': cy = clamp(cy + n, top, bottom); cx = 0; break;
            case 'F': cy = clamp(cy - n, top, bottom); cx = 0; break;
            case 'G':
            case '`': cx = clamp(ad(0, 1) - 1, 0, cols - 1); break;
            case 'H':
            case 'f':
                /* CSI row ; col H —— row 是第 0 个参数，col 是第 1 个，两个都从 1 开始 */
                cy = clamp(ad(0, 1) - 1, 0, rows - 1);
                cx = clamp(ad(1, 1) - 1, 0, cols - 1);
                break;
            case 'd': cy = clamp(ad(0, 1) - 1, 0, rows - 1); break;
            case 'I': for (int i = 0; i < n; i++) cx = Math.min(cols - 1, (cx / 8 + 1) * 8); break;
            case 'J': eraseDisplay(a(0)); break;
            case 'K': eraseLine(a(0)); break;
            case 'L': insertLines(n); break;
            case 'M': deleteLines(n); break;
            case 'P': deleteChars(n); break;
            case '@': insertChars(n); break;
            case 'X': eraseChars(n); break;
            case 'S': scrollUp(n); break;
            case 'T': scrollDown(n); break;
            case 'b': for (int i = 0; i < n; i++) put(lastChar); break;
            case 'h': setMode(true); break;
            case 'l': setMode(false); break;
            case 'm': sgr(); break;
            case 'r': setScrollRegion(); break;
            case 's': saveCursor(); break;
            case 'u': restoreCursor(); break;
            case 'n': dsr(); break;
            default: break;
        }
    }

    private void setScrollRegion() {
        int t = ad(0, 1) - 1;
        int b = ad(1, rows) - 1;
        if (t < 0) t = 0;
        if (b >= rows) b = rows - 1;
        if (t >= b) return;
        top = t;
        bottom = b;
        cx = 0;
        cy = top;
        wrapPending = false;
    }

    private void dsr() {
        Responder r = responder;
        if (r == null) return;
        switch (a(0)) {
            case 5: r.send("\u001b[0n"); break;
            case 6: r.send("\u001b[" + (cy + 1) + ";" + (cx + 1) + "R"); break;
            default: break;
        }
    }

    private void setMode(boolean on) {
        if (priv == '?') {
            switch (a(0)) {
                case 25: cursorVisible = on; break;
                case 7: autowrap = on; break;
                case 47:
                case 1047:
                case 1049: setAltScreen(on); break;
                default: break;   /* 鼠标上报、括号粘贴等先不支持 */
            }
        } else {
            if (a(0) == 4) insertMode = on;
        }
    }

    private void sgr() {
        if (pn == 0 && !has[0]) {
            curFg = COLOR_DEFAULT;
            curBg = COLOR_DEFAULT;
            curAttr = 0;
            return;
        }
        for (int i = 0; i <= pn; i++) {
            int v = has[i] ? p[i] : 0;
            switch (v) {
                case 0: curFg = COLOR_DEFAULT; curBg = COLOR_DEFAULT; curAttr = 0; break;
                case 1: curAttr |= ATTR_BOLD; break;
                case 2: curAttr |= ATTR_DIM; break;
                case 3: curAttr |= ATTR_ITALIC; break;
                case 4: curAttr |= ATTR_UNDERLINE; break;
                case 5:
                case 6: break;                        /* 闪烁：不闪 */
                case 7: curAttr |= ATTR_INVERSE; break;
                case 8: curAttr |= ATTR_HIDDEN; break;
                case 9: curAttr |= ATTR_STRIKE; break;
                case 21:
                case 22: curAttr &= ~(ATTR_BOLD | ATTR_DIM); break;
                case 23: curAttr &= ~ATTR_ITALIC; break;
                case 24: curAttr &= ~ATTR_UNDERLINE; break;
                case 27: curAttr &= ~ATTR_INVERSE; break;
                case 28: curAttr &= ~ATTR_HIDDEN; break;
                case 29: curAttr &= ~ATTR_STRIKE; break;
                case 39: curFg = COLOR_DEFAULT; break;
                case 49: curBg = COLOR_DEFAULT; break;
                case 38: i = extendedColor(i, true); break;
                case 48: i = extendedColor(i, false); break;
                default:
                    if (v >= 30 && v <= 37) curFg = v - 30;
                    else if (v >= 40 && v <= 47) curBg = v - 40;
                    else if (v >= 90 && v <= 97) curFg = v - 90 + 8;
                    else if (v >= 100 && v <= 107) curBg = v - 100 + 8;
                    break;
            }
        }
    }

    /** 38;5;n / 38;2;r;g;b，返回吃掉的最后一个参数下标 */
    private int extendedColor(int i, boolean fg) {
        if (i + 1 > pn) return i;
        int mode = has[i + 1] ? p[i + 1] : 0;
        if (mode == 5 && i + 2 <= pn) {
            int idx = clamp(has[i + 2] ? p[i + 2] : 0, 0, 255);
            if (fg) curFg = idx; else curBg = idx;
            return i + 2;
        }
        if (mode == 2 && i + 4 <= pn) {
            int r = clamp(has[i + 2] ? p[i + 2] : 0, 0, 255);
            int g = clamp(has[i + 3] ? p[i + 3] : 0, 0, 255);
            int b = clamp(has[i + 4] ? p[i + 4] : 0, 0, 255);
            int rgb = TRUECOLOR_FLAG | (r << 16) | (g << 8) | b;
            if (fg) curFg = rgb; else curBg = rgb;
            return i + 4;
        }
        return i + 1;
    }

    // ============================ 屏幕操作 ============================

    private void put(int cp) {
        int w = charWidth(cp);
        if (w == 0) return;   /* 组合字符：不叠加上去，直接丢 */

        if (wrapPending || cx >= cols) {
            wrapPending = false;
            if (autowrap) { cx = 0; lf(); } else cx = cols - 1;
        }
        if (cx + w > cols) {
            if (autowrap) { cx = 0; lf(); } else cx = cols - w;
        }

        Line l = screen[cy];
        if (insertMode && cx + w <= cols) {
            int keep = cols - cx - w;
            System.arraycopy(l.ch, cx, l.ch, cx + w, keep);
            System.arraycopy(l.fg, cx, l.fg, cx + w, keep);
            System.arraycopy(l.bg, cx, l.bg, cx + w, keep);
            System.arraycopy(l.attr, cx, l.attr, cx + w, keep);
        }

        l.ch[cx] = cp;
        l.fg[cx] = curFg;
        l.bg[cx] = curBg;
        l.attr[cx] = (byte) curAttr;
        if (w == 2 && cx + 1 < cols) {
            l.ch[cx + 1] = WIDE_CONT;
            l.fg[cx + 1] = curFg;
            l.bg[cx + 1] = curBg;
            l.attr[cx + 1] = (byte) curAttr;
        }
        lastChar = cp;

        cx += w;
        if (cx >= cols) {
            cx = cols - 1;
            wrapPending = true;
        }
    }

    private void lf() {
        if (cy == bottom) scrollUp(1);
        else if (cy < rows - 1) cy++;
    }

    private void revIndex() {
        if (cy == top) scrollDown(1);
        else if (cy > 0) cy--;
    }

    private void scrollUp(int n) {
        for (int k = 0; k < n; k++) {
            Line removed = screen[top];
            if (top == 0) {
                history.add(removed);
                while (history.size() > historyLimit) history.remove(0);
            }
            System.arraycopy(screen, top + 1, screen, top, bottom - top);
            screen[bottom] = new Line(cols);
        }
    }

    private void scrollDown(int n) {
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, top, screen, top + 1, bottom - top);
            screen[top] = new Line(cols);
        }
    }

    private void insertLines(int n) {
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, cy, screen, cy + 1, bottom - cy);
            screen[cy] = new Line(cols);
        }
    }

    private void deleteLines(int n) {
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, cy + 1, screen, cy, bottom - cy);
            screen[bottom] = new Line(cols);
        }
    }

    private void insertChars(int n) {
        Line l = screen[cy];
        int k = Math.min(n, cols - cx);
        System.arraycopy(l.ch, cx, l.ch, cx + k, cols - cx - k);
        System.arraycopy(l.fg, cx, l.fg, cx + k, cols - cx - k);
        System.arraycopy(l.bg, cx, l.bg, cx + k, cols - cx - k);
        System.arraycopy(l.attr, cx, l.attr, cx + k, cols - cx - k);
        l.clear(cx, cx + k);
    }

    private void deleteChars(int n) {
        Line l = screen[cy];
        int k = Math.min(n, cols - cx);
        System.arraycopy(l.ch, cx + k, l.ch, cx, cols - cx - k);
        System.arraycopy(l.fg, cx + k, l.fg, cx, cols - cx - k);
        System.arraycopy(l.bg, cx + k, l.bg, cx, cols - cx - k);
        System.arraycopy(l.attr, cx + k, l.attr, cx, cols - cx - k);
        l.clear(cols - k, cols);
    }

    private void eraseChars(int n) {
        screen[cy].clear(cx, Math.min(cols, cx + n));
    }

    private void eraseLine(int mode) {
        Line l = screen[cy];
        switch (mode) {
            case 0: l.clear(cx, cols); break;
            case 1: l.clear(0, cx + 1); break;
            case 2: l.clear(0, cols); break;
            default: break;
        }
    }

    private void eraseDisplay(int mode) {
        switch (mode) {
            case 0:
                eraseLine(0);
                for (int y = cy + 1; y < rows; y++) screen[y].clear(0, cols);
                break;
            case 1:
                eraseLine(1);
                for (int y = 0; y < cy; y++) screen[y].clear(0, cols);
                break;
            case 2:
                for (int y = 0; y < rows; y++) screen[y].clear(0, cols);
                break;
            case 3:
                history.clear();
                break;
            default: break;
        }
    }

    private void saveCursor() {
        saveX = cx;
        saveY = cy;
        saveFg = curFg;
        saveBg = curBg;
        saveAttr = curAttr;
    }

    private void restoreCursor() {
        cx = clamp(saveX, 0, cols - 1);
        cy = clamp(saveY, 0, rows - 1);
        curFg = saveFg;
        curBg = saveBg;
        curAttr = saveAttr;
        wrapPending = false;
    }

    private void setAltScreen(boolean on) {
        if (on == altScreen) return;
        if (on) {
            savedScreen = screen;
            savedCx = cx;
            savedCy = cy;
            screen = blankScreen();
            cx = 0;
            cy = 0;
        } else {
            if (savedScreen != null && savedScreen.length == rows) screen = savedScreen;
            else screen = blankScreen();
            cx = clamp(savedCx, 0, cols - 1);
            cy = clamp(savedCy, 0, rows - 1);
        }
        altScreen = on;
        wrapPending = false;
    }

    public synchronized void reset() {
        screen = blankScreen();
        cx = 0;
        cy = 0;
        top = 0;
        bottom = rows - 1;
        curFg = COLOR_DEFAULT;
        curBg = COLOR_DEFAULT;
        curAttr = 0;
        wrapPending = false;
        insertMode = false;
        autowrap = true;
        cursorVisible = true;
        altScreen = false;
        savedScreen = null;
        resetParams();
        state = S_GROUND;
        utfNeed = 0;
    }

    public synchronized void clearScreen() {
        for (Line l : screen) l.clear(0, cols);
        cx = 0;
        cy = 0;
        wrapPending = false;
    }

    // ============================ resize ============================

    public synchronized void resize(int newRows, int newCols) {
        newRows = Math.max(1, newRows);
        newCols = Math.max(1, newCols);
        if (newRows == rows && newCols == cols) return;

        Line[] ns = new Line[newRows];
        if (newRows >= rows) {
            /* 变高：内容留在原处，多出来的空行加在底部。
               之前是底部对齐，行数一变提示符就跳到半屏、上面全是空白，看着像丢了输出 */
            for (int i = 0; i < rows; i++) ns[i] = screen[i].resized(newCols);
            for (int i = rows; i < newRows; i++) ns[i] = new Line(newCols);
        } else {
            /*
             * 变矮：先裁掉底部的空白行，不够才动顶部。
             * 键盘弹出会让高度来回变，而屏幕上常常只有顶部几行有内容、下面全是空行；
             * 一律从顶部删会把真内容推进历史，剩下一屏空白。
             */
            int drop = rows - newRows;
            int blankBottom = 0;
            while (blankBottom < drop && isBlank(screen[rows - 1 - blankBottom])) blankBottom++;
            int fromTop = drop - blankBottom;
            for (int i = 0; i < fromTop; i++) {
                history.add(screen[i]);
                while (history.size() > historyLimit) history.remove(0);
            }
            for (int i = 0; i < newRows; i++) ns[i] = screen[fromTop + i].resized(newCols);
            cy -= fromTop;    /* 光标跟着内容一起上移，否则会指到别人家去 */
        }
        screen = ns;
        rows = newRows;
        cols = newCols;
        top = 0;
        bottom = rows - 1;
        cy = clamp(cy, 0, rows - 1);
        cx = clamp(cx, 0, cols - 1);
        wrapPending = false;
    }

    /** 整行没有任何字符（空格也算空），resize 时可以先裁掉这种行 */
    private static boolean isBlank(Line l) {
        for (int i = 0; i < l.ch.length; i++) {
            if (l.ch[i] != 0) return false;
        }
        return true;
    }

    // ============================ 读取（UI 用） ============================

    public synchronized int getRows() {
        return rows;
    }

    public synchronized int getCols() {
        return cols;
    }

    public synchronized int getCursorRow() {
        return cy;
    }

    public synchronized int getCursorCol() {
        return cx;
    }

    public synchronized boolean isCursorVisible() {
        return cursorVisible;
    }

    public synchronized boolean isAltScreen() {
        return altScreen;
    }

    public synchronized Line screenLine(int y) {
        if (y < 0 || y >= rows) return null;
        return screen[y];
    }

    public synchronized int historySize() {
        return history.size();
    }

    /** 0 = 最旧；倒着取更常用，见 historyFromEnd */
    public synchronized Line historyLine(int index) {
        if (index < 0 || index >= history.size()) return null;
        return history.get(index);
    }

    /** 从最新往回取：offset=1 是屏幕上方向上的第一行 */
    public synchronized Line historyFromEnd(int offset) {
        int i = history.size() - offset;
        if (i < 0 || i >= history.size()) return null;
        return history.get(i);
    }

    // ============================ 字符宽度 ============================

    /** 0 = 组合字符（占 0 格）；2 = 东亚宽字符 / emoji（占 2 格）；其余 1 */
    public static int charWidth(int cp) {
        if (cp == 0) return 1;
        if (cp < 0x20) return 0;
        if (cp < 0x7F) return 1;

        /* 组合符号、零宽连接符、变体选择符 */
        if ((cp >= 0x0300 && cp <= 0x036F) || (cp >= 0x0483 && cp <= 0x0489)
                || (cp >= 0x0591 && cp <= 0x05BD) || (cp >= 0x0610 && cp <= 0x061A)
                || (cp >= 0x064B && cp <= 0x065F) || (cp >= 0x0E31 && cp <= 0x0E3A)
                || (cp >= 0x1AB0 && cp <= 0x1AFF) || (cp >= 0x1DC0 && cp <= 0x1DFF)
                || (cp >= 0x200B && cp <= 0x200F) || (cp >= 0x20D0 && cp <= 0x20F0)
                || (cp >= 0xFE00 && cp <= 0xFE0F) || (cp >= 0xFE20 && cp <= 0xFE2F)
                || cp == 0xFEFF) {
            return 0;
        }

        /* 东亚宽字符（CJK 统一表意、假名、谚文、全角符号） */
        if ((cp >= 0x1100 && cp <= 0x115F)
                || (cp >= 0x2E80 && cp <= 0x303E)
                || (cp >= 0x3041 && cp <= 0x33FF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0xA000 && cp <= 0xA4CF)
                || (cp >= 0xA960 && cp <= 0xA97F)
                || (cp >= 0xAC00 && cp <= 0xD7A3)
                || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0xFE10 && cp <= 0xFE19)
                || (cp >= 0xFE30 && cp <= 0xFE6F)
                || (cp >= 0xFF00 && cp <= 0xFF60)
                || (cp >= 0xFFE0 && cp <= 0xFFE6)
                || (cp >= 0x1F300 && cp <= 0x1F64F)
                || (cp >= 0x1F900 && cp <= 0x1F9FF)
                || (cp >= 0x1F1E6 && cp <= 0x1F1FF)
                || (cp >= 0x20000 && cp <= 0x3FFFD)) {
            return 2;
        }
        return 1;
    }
}
