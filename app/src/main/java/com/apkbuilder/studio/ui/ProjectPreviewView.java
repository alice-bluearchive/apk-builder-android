package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import com.apkbuilder.studio.project.Templates;

/**
 * 迷你手机示意图：按「模板 + 主题色」画一张小海报。
 *
 * 项目列表的图标、新建向导的模板卡片和右侧预览都用它 —— 同一个模板一把尺子，
 * 看起来就是同一个项目，比纯文字列表直观得多。
 */
public final class ProjectPreviewView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path clip = new Path();

    private String template = "empty";
    private int color = Templates.COLORS[0];

    public ProjectPreviewView(Context c) {
        super(c);
    }

    public void set(String template, int color) {
        this.template = template == null ? "empty" : template;
        this.color = color;
        invalidate();
    }

    public String getTemplate() {
        return template;
    }

    public int getColor() {
        return color;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float fw = w, fh = h;
        float radius = Math.min(fw, fh) * 0.14f;
        int surface = Templates.surface(color);
        int primary = color;
        int dark = Templates.primaryDark(color);
        int on = Templates.onColor(color);
        int grayLine = 0xFFB9BDC7;

        /* ---- 机身 ---- */
        p.setStyle(Paint.Style.FILL);
        p.setColor(surface);
        r.set(0, 0, fw, fh);
        canvas.drawRoundRect(r, radius, radius, p);

        clip.reset();
        clip.addRoundRect(r, radius, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);

        /* ---- 状态栏 + 应用栏 ---- */
        float statusH = fh * 0.055f;
        float barH = fh * 0.115f;
        p.setColor(dark);
        canvas.drawRect(0, 0, fw, statusH, p);
        p.setColor(primary);
        canvas.drawRect(0, statusH, fw, statusH + barH, p);

        /* 应用栏上的标题占位 */
        p.setColor(withAlpha(on, 235));
        float titleW = fw * 0.40f;
        float titleH = Math.max(1.5f, fh * 0.026f);
        r.set(fw * 0.12f, statusH + barH * 0.5f - titleH * 0.5f, fw * 0.12f + titleW, statusH + barH * 0.5f + titleH * 0.5f);
        canvas.drawRoundRect(r, titleH, titleH, p);

        float bodyTop = statusH + barH;
        float bodyH = fh - bodyTop;
        float cx = fw * 0.5f;

        switch (template) {
            case "counter": {
                /* 大数字圆 + 底部按钮 */
                float cy = bodyTop + bodyH * 0.33f;
                float rad = Math.min(fw * 0.19f, bodyH * 0.17f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Templates.mix(primary, surface, 0.82f));
                canvas.drawCircle(cx, cy, rad, p);
                p.setColor(primary);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(Math.max(8f, rad * 1.05f));
                Paint.FontMetrics fm = p.getFontMetrics();
                canvas.drawText("42", cx, cy - (fm.ascent + fm.descent) * 0.5f, p);

                p.setColor(primary);
                float bw = fw * 0.52f, bh = Math.max(4f, bodyH * 0.085f);
                float by = bodyTop + bodyH * 0.68f;
                r.set(cx - bw / 2, by, cx + bw / 2, by + bh);
                canvas.drawRoundRect(r, bh / 2, bh / 2, p);
                p.setColor(withAlpha(on, 200));
                float lw = bw * 0.34f, lh = Math.max(1f, bh * 0.22f);
                r.set(cx - lw / 2, by + bh / 2 - lh / 2, cx + lw / 2, by + bh / 2 + lh / 2);
                canvas.drawRoundRect(r, lh, lh, p);
                break;
            }
            case "login": {
                /* 圆形 logo + 两个输入框 + 登录按钮 */
                float cy = bodyTop + bodyH * 0.13f;
                float rad = fw * 0.085f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(primary);
                canvas.drawCircle(cx, cy, rad, p);

                float bw = fw * 0.72f;
                float bh = Math.max(4f, bodyH * 0.075f);
                for (int i = 0; i < 2; i++) {
                    float by = bodyTop + bodyH * (0.30f + i * 0.145f);
                    p.setColor(0xFFFFFFFF);
                    r.set(cx - bw / 2, by, cx + bw / 2, by + bh);
                    canvas.drawRoundRect(r, bh * 0.3f, bh * 0.3f, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Math.max(1f, fw * 0.012f));
                    p.setColor(grayLine);
                    canvas.drawRoundRect(r, bh * 0.3f, bh * 0.3f, p);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(grayLine);
                    float lw = bw * 0.42f, lh = Math.max(1f, bh * 0.18f);
                    r.set(cx - bw / 2 + bw * 0.1f, by + bh / 2 - lh / 2, cx - bw / 2 + bw * 0.1f + lw, by + bh / 2 + lh / 2);
                    canvas.drawRoundRect(r, lh, lh, p);
                }

                p.setColor(primary);
                bh = Math.max(4f, bodyH * 0.085f);
                float by = bodyTop + bodyH * 0.63f;
                r.set(cx - bw / 2, by, cx + bw / 2, by + bh);
                canvas.drawRoundRect(r, bh / 2, bh / 2, p);
                p.setColor(withAlpha(on, 200));
                float lw = bw * 0.24f, lh = Math.max(1f, bh * 0.22f);
                r.set(cx - lw / 2, by + bh / 2 - lh / 2, cx + lw / 2, by + bh / 2 + lh / 2);
                canvas.drawRoundRect(r, lh, lh, p);
                break;
            }
            case "blank": {
                /* 空白工程：只有几条骨架线，表示没有界面 */
                float lw[] = {0.62f, 0.50f, 0.58f, 0.34f};
                float top = bodyTop + bodyH * 0.18f;
                float lh = Math.max(1.5f, bodyH * 0.032f);
                float gap = bodyH * 0.075f;
                p.setColor(0xFFD4D7DE);
                for (int i = 0; i < lw.length; i++) {
                    float y = top + i * gap;
                    r.set(fw * 0.14f, y, fw * 0.14f + fw * 0.72f * lw[i] / 0.62f, y + lh);
                    canvas.drawRoundRect(r, lh, lh, p);
                }
                /* 中间一个虚线方框，暗示「还没有界面」 */
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, fw * 0.012f));
                p.setColor(0xFFC3C7D0);
                float sz = Math.min(fw, bodyH) * 0.30f;
                float by = bodyTop + bodyH * 0.66f;
                r.set(cx - sz / 2, by, cx + sz / 2, by + sz * 0.72f);
                canvas.drawRoundRect(r, sz * 0.12f, sz * 0.12f, p);
                p.setStyle(Paint.Style.FILL);
                break;
            }
            case "empty":
            default: {
                /* 胶囊 + 两行文字 */
                float badgeW = fw * 0.36f, badgeH = Math.max(4f, bodyH * 0.075f);
                float by = bodyTop + bodyH * 0.27f;
                p.setColor(primary);
                r.set(cx - badgeW / 2, by, cx + badgeW / 2, by + badgeH);
                canvas.drawRoundRect(r, badgeH / 2, badgeH / 2, p);

                float lh = Math.max(1.5f, bodyH * 0.032f);
                p.setColor(primary);
                float w1 = fw * 0.50f;
                float y1 = bodyTop + bodyH * 0.48f;
                r.set(cx - w1 / 2, y1, cx + w1 / 2, y1 + lh * 1.6f);
                canvas.drawRoundRect(r, lh, lh, p);
                p.setColor(grayLine);
                float w2 = fw * 0.40f;
                float y2 = y1 + lh * 1.6f + bodyH * 0.07f;
                r.set(cx - w2 / 2, y2, cx + w2 / 2, y2 + lh);
                canvas.drawRoundRect(r, lh, lh, p);
                break;
            }
        }

        /* 底部手势条 */
        p.setColor(0x33000000);
        float nw = fw * 0.28f, nh = Math.max(1.5f, fh * 0.014f);
        r.set(cx - nw / 2, fh - fh * 0.055f, cx + nw / 2, fh - fh * 0.055f + nh);
        canvas.drawRoundRect(r, nh, nh, p);

        canvas.restore();

        /* ---- 机身描边 ---- */
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, fw * 0.02f));
        p.setColor(0x33FFFFFF);
        r.set(p.getStrokeWidth() / 2, p.getStrokeWidth() / 2, fw - p.getStrokeWidth() / 2, fh - p.getStrokeWidth() / 2);
        canvas.drawRoundRect(r, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }
}
