package com.apkbuilder.studio.terminal;

import android.content.Context;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

/**
 * 藏在终端后面的输入法接收器。
 *
 * 为什么非要有它：终端的键盘输入最终来自 IME，而 IME 只会跟 EditText 这种
 * "文本编辑器" 打交道。所以放一个 1×1 的透明 EditText 收字，再把
 * commitText / 删除 / 按键统统转给 pty。
 *
 * 关键点是 InputConnection 必须自己拦：EditText 里不能真的存字，
 * 否则输入法候选、组合输入会把内容搅乱。这里 getTextBeforeCursor 永远返回空串，
 * commitText 直接转发，删字转成 0x7f。
 */
public final class TerminalInput extends EditText {

    public interface Sink {
        void send(String data);
    }

    private Sink sink;

    public TerminalInput(Context context) {
        super(context);
        setBackground(null);
        setTextColor(0x00000000);
        setCursorVisible(false);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setTextSize(1f);
        setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        setImeOptions(EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_ACTION_NONE);
    }

    public void setSink(Sink s) {
        this.sink = s;
    }

    private void emit(String s) {
        if (sink != null && s != null && !s.isEmpty()) sink.send(s);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType = InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_ACTION_NONE;
        out.initialSelStart = 0;
        out.initialSelEnd = 0;

        return new BaseInputConnection(this, false) {
            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                emit(text == null ? null : text.toString());
                return true;
            }

            @Override
            public boolean setComposingText(CharSequence text, int newCursorPosition) {
                /* 组合输入（拼音中间态）不发给终端，等上屏 */
                return true;
            }

            @Override
            public boolean finishComposingText() {
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                for (int i = 0; i < beforeLength; i++) emit("\u007f");
                for (int i = 0; i < afterLength; i++) emit("\u001b[3~");
                return true;
            }

            @Override
            public boolean sendKeyEvent(KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    String s = KeyMapper.map(event);
                    if (s != null) emit(s);
                }
                return true;
            }

            @Override
            public CharSequence getTextBeforeCursor(int length, int flags) {
                return "";
            }

            @Override
            public CharSequence getTextAfterCursor(int length, int flags) {
                return "";
            }

            @Override
            public CharSequence getSelectedText(int flags) {
                return null;
            }
        };
    }
}
