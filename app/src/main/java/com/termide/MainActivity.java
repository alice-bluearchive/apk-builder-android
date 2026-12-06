package com.termide;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.termide.terminal.KeyMapper;
import com.termide.terminal.TerminalEmulator;
import com.termide.terminal.TerminalInput;
import com.termide.terminal.TerminalSession;
import com.termide.terminal.TerminalView;

/**
 * 全屏终端。
 *
 * 布局非常简单：上面是 TerminalView（占满剩余空间），下面一条窄的快捷键栏，
 * 再盖一个 1×1 的透明 EditText 专门接输入法。
 *
 * 启动流程：后台线程铺资产（bash / JDK / SDK）→ 每步进度直接打进终端 →
 * 起 pty 跑 bash。这样用户看到的是"终端里在装东西"，而不是一个干等着的黑屏。
 */
public final class MainActivity extends Activity {

    private TerminalEmulator emu;
    private TerminalView term;
    private TerminalInput input;
    private TerminalSession session;
    private Bootstrap bootstrap;

    private float textSp = 14f;
    private boolean pendingCtrl;
    private boolean pendingAlt;
    private Button ctrlBtn;
    private Button altBtn;
    private long lastBack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        emu = new TerminalEmulator(24, 80);
        term = new TerminalView(this);
        term.setEmulator(emu);
        term.setTextSizeSp(textSp);
        term.setBackgroundColor(0xFF101216);

        input = new TerminalInput(this);
        input.setSink(this::sendInput);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101216);
        root.addView(term, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(buildKeyRow(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout shell = new FrameLayout(this);
        shell.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(input, new FrameLayout.LayoutParams(1, 1));
        setContentView(shell);

        /* 首次布局完成才知道真实宽度，这时把列数收到 60 上下，免得每条命令都折行 */
        term.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                term.removeOnLayoutChangeListener(this);
                term.fitColumns(64, 8f);
                textSp = term.getTextSizeSp();
                term.post(MainActivity.this::startBootstrap);   /* 等网格定下来再开始解压 */
            }
        });

        term.setCallbacks(new TerminalView.Callbacks() {
            @Override
            public void onResize(int rows, int cols) {
                if (session != null) session.resize(rows, cols);
            }

            @Override
            public void onTap() {
                showIme();
            }
        });

        /* 物理键盘：焦点在 EditText 上，这里统一转成终端字节 */
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            String s = KeyMapper.map(event);
            if (s == null) return false;
            sendInput(s);
            return true;
        });

        input.requestFocus();
        goImmersive();
        /* 启动解压挪到首次布局之后：网格宽度一定，日志不会被 resize 截断 */
    }

    // ============================ 启动 ============================

    private void startBootstrap() {
        final Bootstrap.Progress progress = text -> runOnUiThread(() -> {
            emu.appendText(text + "\r\n");
            term.scrollToBottom();
            term.postUpdate();
        });

        new Thread(() -> {
            progress.line("\u001b[38;5;39mTermIDE\u001b[0m  内嵌 Termux bash · JDK 17 · Android SDK · Gradle 8.11.1");
            progress.line("\u001b[38;5;244m首次启动要解压约 350 MB 用户态，之后不再重复\u001b[0m");
            progress.line("");
            bootstrap = new Bootstrap(this);
            String err = bootstrap.run(progress);
            if (err != null) {
                progress.line("");
                progress.line("\u001b[38;5;203m✗ 启动失败\u001b[0m " + err);
                progress.line("把上面这段发给我就能定位。");
                return;
            }
            runOnUiThread(() -> startSession());
        }, "bootstrap").start();
    }

    private void startSession() {
        if (bootstrap == null) return;
        String bash = new FileJoin().of(bootstrap.getPrefix(), "bin/bash");
        try {
            session = TerminalSession.start(
                    new String[]{bash, "-i"},
                    bootstrap.envArray(),
                    bootstrap.homePath(),
                    emu);

            session.setListener(new TerminalSession.Listener() {
                @Override
                public void onOutput() {
                    term.postUpdate();
                }

                @Override
                public void onExit(int code) {
                    runOnUiThread(() -> {
                        emu.appendText("\r\n\u001b[38;5;214m[会话结束，退出码 " + code + "]\u001b[0m\r\n");
                        term.postUpdate();
                    });
                }
            });

            session.resize(term.getRows(), term.getCols());
            term.requestFocus();
            showIme();
        } catch (Exception e) {
            emu.appendText("\r\n\u001b[38;5;203m✗ 无法启动 bash: " + e.getMessage() + "\u001b[0m\r\n");
            term.postUpdate();
        }
    }

    /** 避免到处拼斜杠的小工具 */
    private static final class FileJoin {
        String of(java.io.File dir, String child) {
            return new java.io.File(dir, child).getAbsolutePath();
        }
    }

    // ============================ 输入 ============================

    private void sendInput(String s) {
        if (s == null) return;
        String out = applyModifiers(s);
        if (session != null) session.write(out);
    }

    /** 粘滞 Ctrl / Alt：只看下一个单字符 */
    private String applyModifiers(String s) {
        boolean ctrl = pendingCtrl;
        boolean alt = pendingAlt;
        if (!ctrl && !alt) return s;

        pendingCtrl = false;
        pendingAlt = false;
        updateModButtons();

        if (s.length() != 1) return s;
        int c = s.charAt(0);
        if (ctrl) {
            if (c >= 'a' && c <= 'z') c = c - 'a' + 1;
            else if (c >= 'A' && c <= 'Z') c = c - 'A' + 1;
            else if (c == ' ') c = 0;
            else c &= 0x1F;
        }
        String r = String.valueOf((char) c);
        return alt ? "\u001b" + r : r;
    }

    private void updateModButtons() {
        if (ctrlBtn != null) ctrlBtn.setTextColor(pendingCtrl ? 0xFF66D9A6 : 0xFFB6BCC6);
        if (altBtn != null) altBtn.setTextColor(pendingAlt ? 0xFF66D9A6 : 0xFFB6BCC6);
    }

    private void showIme() {
        input.requestFocus();
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideIme() {
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    // ============================ 快捷键栏 ============================

    private View buildKeyRow() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(0xFF171A20);
        hs.setPadding(0, dp(2), 0, dp(2));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(row);

        addBtn(row, "ESC", "\u001b");
        addBtn(row, "TAB", "\t");
        ctrlBtn = addBtn(row, "CTRL", null);
        ctrlBtn.setOnClickListener(v -> {
            pendingCtrl = !pendingCtrl;
            updateModButtons();
        });
        altBtn = addBtn(row, "ALT", null);
        altBtn.setOnClickListener(v -> {
            pendingAlt = !pendingAlt;
            updateModButtons();
        });

        addBtn(row, "←", "\u001b[D");
        addBtn(row, "↑", "\u001b[A");
        addBtn(row, "↓", "\u001b[B");
        addBtn(row, "→", "\u001b[C");
        addBtn(row, "/", "/");
        addBtn(row, "-", "-");
        addBtn(row, "|", "|");
        addBtn(row, "~", "~");

        Button minus = addBtn(row, "A-", null);
        minus.setOnClickListener(v -> zoom(-1));
        Button plus = addBtn(row, "A+", null);
        plus.setOnClickListener(v -> zoom(+1));

        Button menu = addBtn(row, "≡", null);
        menu.setOnClickListener(v -> showMenu());
        return hs;
    }

    private Button addBtn(LinearLayout parent, String label, String seq) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13f);
        b.setTextColor(0xFFB6BCC6);
        b.setTypeface(android.graphics.Typeface.MONOSPACE);
        b.setBackground(null);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(dp(34));
        b.setAllCaps(false);
        if (seq != null) {
            b.setOnClickListener(v -> sendInput(seq));
        }
        parent.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void zoom(int delta) {
        textSp = Math.max(8f, Math.min(24f, textSp + delta));
        term.setTextSizeSp(textSp);
    }

    private void showMenu() {
        String[] items = {"清屏", "发送 Ctrl-C", "字号加大", "字号减小", "重新开始会话", "退出"};
        new AlertDialog.Builder(this)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            sessionWrite("\u001b[H\u001b[2J");
                            break;
                        case 1:
                            sessionWrite("\u0003");
                            break;
                        case 2:
                            zoom(+1);
                            break;
                        case 3:
                            zoom(-1);
                            break;
                        case 4:
                            restart();
                            break;
                        case 5:
                            finish();
                            break;
                        default:
                            break;
                    }
                })
                .show();
    }

    private void sessionWrite(String s) {
        if (session != null) session.write(s);
    }

    private void restart() {
        if (session != null) {
            session.hangup();
            session.close();
            session = null;
        }
        emu.appendText("\r\n");
        startSession();
    }

    // ============================ 生命周期 ============================

    private void goImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) goImmersive();
    }

    @Override
    public void onBackPressed() {
        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) {
            if (session != null) {
                session.hangup();
                session.close();
            }
            finish();
            return;
        }
        lastBack = now;
        hideIme();
        Toast.makeText(this, "再按一次退出", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing() && session != null) {
            session.hangup();
            session.close();
            session = null;
        }
    }
}
