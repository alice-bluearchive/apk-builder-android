package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import com.apkbuilder.studio.project.Templates;

/** 主题色圆形色板：选中时外面套一圈描边 + 白色对勾 */
public final class ColorSwatchView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tick = new Path();
    private final int color;
    private boolean selected;

    public ColorSwatchView(Context c, int color) {
        super(c);
        this.color = color;
    }

    public void setSelected(boolean s) {
        if (selected == s) return;
        selected = s;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float ring = dp(2.2f);
        float r = Math.min(w, h) / 2f - ring - dp(1f);
        if (r <= 0) return;

        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        canvas.drawCircle(cx, cy, r, p);

        if (!selected) return;

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(2f));
        p.setColor(0xFFE3E5E8);
        canvas.drawCircle(cx, cy, r + dp(2.6f), p);

        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(Templates.onColor(color));
        tick.reset();
        tick.moveTo(cx - r * 0.40f, cy + r * 0.02f);
        tick.lineTo(cx - r * 0.10f, cy + r * 0.32f);
        tick.lineTo(cx + r * 0.44f, cy - r * 0.30f);
        canvas.drawPath(tick, p);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
