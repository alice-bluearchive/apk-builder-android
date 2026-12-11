package com.apkbuilder.studio.terminal;

import android.view.KeyEvent;

/**
 * 按键 → 终端字节序列。
 *
 * 规则和真实终端一致：
 *  - 方向键/Home/End 发 CSI 序列（\e[A 这种）
 *  - Ctrl+字母 → 0x01..0x1a（直接取低 5 位，这是 ASCII 的原始设计）
 *  - Alt+字母 → ESC 前缀
 */
public final class KeyMapper {

    private KeyMapper() {
    }

    public static String map(KeyEvent e) {
        int code = e.getKeyCode();
        int meta = e.getMetaState();
        boolean ctrl = (meta & KeyEvent.META_CTRL_ON) != 0
                || (meta & KeyEvent.META_CTRL_LEFT_ON) != 0
                || (meta & KeyEvent.META_CTRL_RIGHT_ON) != 0;
        boolean alt = (meta & KeyEvent.META_ALT_ON) != 0
                || (meta & KeyEvent.META_ALT_LEFT_ON) != 0
                || (meta & KeyEvent.META_ALT_RIGHT_ON) != 0;

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return "\u001b[A";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "\u001b[B";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "\u001b[C";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "\u001b[D";
            case KeyEvent.KEYCODE_MOVE_HOME: return "\u001b[H";
            case KeyEvent.KEYCODE_MOVE_END: return "\u001b[F";
            case KeyEvent.KEYCODE_PAGE_UP: return "\u001b[5~";
            case KeyEvent.KEYCODE_PAGE_DOWN: return "\u001b[6~";
            case KeyEvent.KEYCODE_INSERT: return "\u001b[2~";
            case KeyEvent.KEYCODE_FORWARD_DEL: return "\u001b[3~";
            case KeyEvent.KEYCODE_ESCAPE: return "\u001b";
            case KeyEvent.KEYCODE_TAB: return "\t";
            case KeyEvent.KEYCODE_ENTER: return "\r";
            case KeyEvent.KEYCODE_DEL: return "\u007f";
            case KeyEvent.KEYCODE_SPACE: return ctrl ? "\u0000" : " ";
            default: break;
        }

        /* 老式 Ctrl+字母：屏蔽修饰键后取 unicode，再折叠成控制码 */
        int unicode = e.getUnicodeChar(meta & ~(KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                | KeyEvent.META_CTRL_RIGHT_ON | KeyEvent.META_ALT_ON
                | KeyEvent.META_ALT_LEFT_ON | KeyEvent.META_ALT_RIGHT_ON));
        if (unicode == 0) return null;

        int c = unicode;
        if (ctrl) {
            if (c >= 'a' && c <= 'z') c = c - 'a' + 1;
            else if (c >= 'A' && c <= 'Z') c = c - 'A' + 1;
            else if (c == ' ') c = 0;
            else c = c & 0x1F;
        }
        String s = new String(Character.toChars(c));
        if (alt) s = "\u001b" + s;
        return s;
    }
}
