package com.apkbuilder.studio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 手绘线框图标，在 24×24 的网格里描，再按 view 尺寸整体缩放。
 *
 * 为什么不用字符/emoji：emoji 会被系统渲染成彩色，放进 AS 的灰色工具条里很跳；
 * Unicode 几何符号在不同 ROM 上字形差异又太大。Path 画出来的线条粗细、圆角
 * 完全可控，和桌面版图标是一个味道。
 */
public final class ToolIcon extends View {

    public static final int MENU = 0;
    public static final int FOLDER = 1;
    public static final int HAMMER = 2;
    public static final int TERMINAL = 3;
    public static final int SLIDERS = 4;
    public static final int MORE = 5;
    public static final int RUN = 6;
    public static final int CLOSE = 7;
    public static final int CHEVRON = 8;
    public static final int EXPAND = 9;
    public static final int BRANCH = 10;
    public static final int CHECK = 11;
    public static final int REFRESH = 12;
    public static final int PLUS = 13;
    public static final int BACK = 14;
    /** 命令面板：提示符 ">_"（VS Code 的命令面板图标也是这个意向） */
    public static final int PALETTE = 15;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private final int type;
    private final float iconDp;
    private int color = Theme.TEXT_DIM;

    public ToolIcon(Context c, int type, float iconDp) {
        super(c);
        this.type = type;
        this.iconDp = iconDp;
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
    }

    public void setColor(int c) {
        if (color == c) return;
        color = c;
        p.setColor(c);
        invalidate();
    }

    public int getIconColor() {
        return color;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float size = Theme.dpf(getContext(), iconDp);
        float s = size / 24f;
        canvas.save();
        canvas.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
        canvas.scale(s, s);
        p.setColor(color);

        switch (type) {
            case MENU:
                stroke(2f);
                line(canvas, 4, 7, 20, 7);
                line(canvas, 4, 12, 20, 12);
                line(canvas, 4, 17, 20, 17);
                break;

            case FOLDER:
                stroke(1.7f);
                path.reset();
                path.moveTo(3.2f, 19.6f);
                path.lineTo(3.2f, 6.4f);
                path.lineTo(9.4f, 6.4f);
                path.lineTo(11.6f, 9.2f);
                path.lineTo(20.8f, 9.2f);
                path.lineTo(20.8f, 19.6f);
                path.close();
                canvas.drawPath(path, p);
                break;

            case HAMMER:
                /* 锤头是个斜放的矩形，柄从中间斜向下伸出去 */
                stroke(1.7f);
                path.reset();
                path.moveTo(12.2f, 3.6f);
                path.lineTo(21.0f, 12.4f);
                path.lineTo(17.2f, 16.2f);
                path.lineTo(8.4f, 7.4f);
                path.close();
                canvas.drawPath(path, p);
                p.setStrokeWidth(2.9f);
                line(canvas, 13.4f, 11.6f, 5.4f, 19.6f);
                break;

            case TERMINAL:
                stroke(1.7f);
                rect.set(3f, 4.6f, 21f, 19.4f);
                canvas.drawRoundRect(rect, 2.6f, 2.6f, p);
                path.reset();
                path.moveTo(7.4f, 9.4f);
                path.lineTo(10.6f, 12.2f);
                path.lineTo(7.4f, 15.0f);
                canvas.drawPath(path, p);
                line(canvas, 13.2f, 15.1f, 17.2f, 15.1f);
                break;

            case SLIDERS:
                stroke(1.6f);
                line(canvas, 4, 7, 20, 7);
                line(canvas, 4, 12, 20, 12);
                line(canvas, 4, 17, 20, 17);
                fill();
                circle(canvas, 9f, 7f, 2.1f);
                circle(canvas, 15f, 12f, 2.1f);
                circle(canvas, 8f, 17f, 2.1f);
                break;

            case MORE:
                fill();
                circle(canvas, 6.2f, 12f, 1.9f);
                circle(canvas, 12f, 12f, 1.9f);
                circle(canvas, 17.8f, 12f, 1.9f);
                break;

            case RUN:
                fill();
                path.reset();
                path.moveTo(7.2f, 4.4f);
                path.lineTo(19.6f, 12f);
                path.lineTo(7.2f, 19.6f);
                path.close();
                canvas.drawPath(path, p);
                break;

            case CLOSE:
                stroke(2f);
                line(canvas, 7.6f, 7.6f, 16.4f, 16.4f);
                line(canvas, 16.4f, 7.6f, 7.6f, 16.4f);
                break;

            case CHEVRON:
                stroke(2f);
                path.reset();
                path.moveTo(7f, 9.6f);
                path.lineTo(12f, 14.6f);
                path.lineTo(17f, 9.6f);
                canvas.drawPath(path, p);
                break;

            case EXPAND:
                stroke(1.8f);
                /* 四个角的直角括号 */
                path.reset();
                path.moveTo(4f, 9f);  path.lineTo(4f, 4f);   path.lineTo(9f, 4f);
                path.moveTo(15f, 4f); path.lineTo(20f, 4f);  path.lineTo(20f, 9f);
                path.moveTo(20f, 15f); path.lineTo(20f, 20f); path.lineTo(15f, 20f);
                path.moveTo(9f, 20f); path.lineTo(4f, 20f);  path.lineTo(4f, 15f);
                canvas.drawPath(path, p);
                break;

            case BRANCH:
                /* git 分支：竖干两个节点，右边一条曲线汇进来 */
                stroke(1.7f);
                line(canvas, 7f, 8.9f, 7f, 15.1f);
                path.reset();
                path.moveTo(17f, 9.9f);
                path.cubicTo(17f, 14.4f, 12.8f, 14.0f, 9.5f, 14.0f);
                canvas.drawPath(path, p);
                fill();
                circle(canvas, 7f, 6.5f, 2.3f);
                circle(canvas, 7f, 17.5f, 2.3f);
                circle(canvas, 17f, 7.5f, 2.3f);
                break;

            case CHECK:
                stroke(2.1f);
                path.reset();
                path.moveTo(5.6f, 12.6f);
                path.lineTo(10.0f, 17.0f);
                path.lineTo(18.6f, 7.4f);
                canvas.drawPath(path, p);
                break;

            case REFRESH: {
                stroke(1.9f);
                float cx = 12f, cy = 12f, r = 7f;
                rect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(rect, -55f, 295f, false, p);
                /* 在圆弧末端（240°）补一个箭头 */
                double a = Math.toRadians(240);
                float px = cx + r * (float) Math.cos(a);
                float py = cy + r * (float) Math.sin(a);
                float tx = -(float) Math.sin(a);
                float ty = (float) Math.cos(a);
                float nx = (float) Math.cos(a);
                float ny = (float) Math.sin(a);
                fill();
                path.reset();
                path.moveTo(px + tx * 2.4f, py + ty * 2.4f);
                path.lineTo(px + nx * 2.3f - tx * 0.8f, py + ny * 2.3f - ty * 0.8f);
                path.lineTo(px - nx * 2.3f - tx * 0.8f, py - ny * 2.3f - ty * 0.8f);
                path.close();
                canvas.drawPath(path, p);
                break;
            }

            case PLUS:
                stroke(2f);
                line(canvas, 12f, 5.4f, 12f, 18.6f);
                line(canvas, 5.4f, 12f, 18.6f, 12f);
                break;

            case BACK:
                stroke(2f);
                path.reset();
                path.moveTo(14.4f, 5.6f);
                path.lineTo(8.2f, 12f);
                path.lineTo(14.4f, 18.4f);
                canvas.drawPath(path, p);
                break;

            case PALETTE:
                stroke(2f);
                path.reset();
                path.moveTo(5.4f, 6.4f);
                path.lineTo(11.2f, 12f);
                path.lineTo(5.4f, 17.6f);
                canvas.drawPath(path, p);
                line(canvas, 13.4f, 17.6f, 18.8f, 17.6f);
                break;

            default:
                break;
        }
        canvas.restore();
    }

    private void stroke(float w) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w);
    }

    private void fill() {
        p.setStyle(Paint.Style.FILL);
    }

    private void line(Canvas c, float x1, float y1, float x2, float y2) {
        c.drawLine(x1, y1, x2, y2, p);
    }

    private void circle(Canvas c, float x, float y, float r) {
        c.drawCircle(x, y, r, p);
    }
}
