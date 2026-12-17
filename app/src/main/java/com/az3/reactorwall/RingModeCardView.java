package com.az3.reactorwall;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 光环模式选择卡：底图同样是那张 3D 渲染图，光环用橙色椭圆压在照片上。
 * 版式与 {@link RiseCardView} 一致：圆点在卡外上方，卡框内 contain 放图不裁切。
 *
 * <pre>
 *   经典 → 三道橙环同时存在（表示一道没扫完就叠下一道）
 *   全程 → 只留外侧一道实环 + 内侧淡残影（表示扫到边缘散完再起）
 * </pre>
 */
final class RingModeCardView extends View {

    static final int CLASSIC = 0;   // 一道没扫完就叠下一道
    static final int FULL = 1;      // 一道扫到边缘散完再起下一道

    private final int mode;
    private boolean checked;

    private Bitmap photo;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF dst = new RectF();
    private final RectF oval = new RectF();
    private final Rect src = new Rect();
    private final Path clip = new Path();
    private final float d;

    RingModeCardView(Context c, int mode) {
        super(c);
        this.mode = mode;
        d = getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        ring.setStyle(Paint.Style.STROKE);
        title.setTextAlign(Paint.Align.CENTER);
        title.setTextSize(13f * d);
        title.setFakeBoldText(true);
        setClickable(true);
    }

    void setChecked(boolean on) {
        if (checked != on) {
            checked = on;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        float r = 20f * d;
        float cardTop = 34f * d;
        rect.set(1.5f * d, cardTop, w - 1.5f * d, h - 1.5f * d);

        if (photo == null) {
            photo = BitmapFactory.decodeResource(getResources(),
                    mode == CLASSIC ? R.drawable.rise_inner : R.drawable.rise_outer);
        }
        bmp.setColor(0xFF061019);
        cv.drawRoundRect(rect, r, r, bmp);
        bmp.setColor(0xFFFFFFFF);
        if (photo != null) {
            float vw = rect.width(), vh = rect.height();
            float scale = Math.min(vw / photo.getWidth(), vh / photo.getHeight());
            float dw = photo.getWidth() * scale, dh = photo.getHeight() * scale;
            src.set(0, 0, photo.getWidth(), photo.getHeight());
            dst.set(rect.centerX() - dw / 2f, rect.centerY() - dh / 2f,
                    rect.centerX() + dw / 2f, rect.centerY() + dh / 2f);
            clip.reset();
            clip.addRoundRect(rect, r, r, Path.Direction.CW);
            cv.save();
            cv.clipPath(clip);
            cv.drawBitmap(photo, src, dst, bmp);
            scrim.setShader(new LinearGradient(0, rect.bottom - rect.height() * 0.22f,
                    0, rect.bottom, 0x00000000, 0xC6050B13, Shader.TileMode.CLAMP));
            cv.drawRect(rect, scrim);
            scrim.setShader(null);
            cv.restore();
        }

        // 光环示意：橙色椭圆
        float ecx = w / 2f, ecy = h * 0.46f, rmax = w * 0.34f;
        if (mode == CLASSIC) {
            float[] rs = {0.46f, 0.72f, 0.97f};
            int[] as = {235, 150, 90};
            for (int i = 0; i < 3; i++) {
                ring.setColor(0xFFF0A63C);
                ring.setAlpha(as[i]);
                ring.setStrokeWidth((i == 0 ? 2.4f : 1.8f) * d);
                oval.set(ecx - rmax * rs[i], ecy - rmax * rs[i] * 0.40f,
                        ecx + rmax * rs[i], ecy + rmax * rs[i] * 0.40f);
                cv.drawOval(oval, ring);
            }
        } else {
            float[] rs = {0.30f, 0.50f, 0.70f};
            for (int i = 0; i < 3; i++) {
                ring.setColor(0xFFF0A63C);
                ring.setAlpha(40 - i * 9);
                ring.setStrokeWidth(1.4f * d);
                oval.set(ecx - rmax * rs[i], ecy - rmax * rs[i] * 0.40f,
                        ecx + rmax * rs[i], ecy + rmax * rs[i] * 0.40f);
                cv.drawOval(oval, ring);
            }
            ring.setColor(0xFFF5B14A);
            ring.setAlpha(245);
            ring.setStrokeWidth(2.6f * d);
            oval.set(ecx - rmax * 0.97f, ecy - rmax * 0.97f * 0.40f,
                    ecx + rmax * 0.97f, ecy + rmax * 0.97f * 0.40f);
            cv.drawOval(oval, ring);
        }
        ring.setAlpha(255);

        // 外发光 + 细描边
        if (checked) {
            stroke.setStrokeWidth(4f * d);
            stroke.setColor(0x3384DCF7);
            cv.drawRoundRect(rect, r, r, stroke);
        }
        stroke.setStrokeWidth((checked ? 1.4f : 1f) * d);
        stroke.setColor(checked ? 0xFF9BE4FA : 0xFF2A4A63);
        cv.drawRoundRect(rect, r, r, stroke);

        // 单选圆点：卡框外面正上方
        drawRadio(cv, w / 2f, 15f * d);

        // 标题
        title.setColor(checked ? 0xFFF4FCFF : 0xFFD3E2EC);
        cv.drawText(mode == CLASSIC ? "经典" : "全程", w / 2f, h - 14f * d, title);
    }

    /** 参考图那种圆点：选中 = 青色光盘（中心偏白、边缘偏深）+ 亮环 + 柔光；未选中 = 细灰环。 */
    private void drawRadio(Canvas cv, float cx, float cy) {
        float r = 8f * d;
        if (checked) {
            dot.setStyle(Paint.Style.FILL);
            dot.setShader(new android.graphics.RadialGradient(cx, cy, r * 2.0f,
                    new int[]{0x6687E2FF, 0x2A5FC0E8, 0x00000000},
                    new float[]{0.35f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, r * 2.0f, dot);
            dot.setShader(null);

            dot.setShader(new android.graphics.RadialGradient(cx - r * 0.25f, cy - r * 0.3f, r * 1.25f,
                    new int[]{0xFFB4F1FF, 0xFF62D4F2, 0xFF3FB2D6},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, r, dot);
            dot.setShader(null);

            stroke.setStrokeWidth(1.6f * d);
            stroke.setColor(0xFF9BE9FB);
            cv.drawCircle(cx, cy, r + 1.2f * d, stroke);
        } else {
            stroke.setStrokeWidth(1.3f * d);
            stroke.setColor(0xFFA8BCCB);
            cv.drawCircle(cx, cy, r, stroke);
        }
    }
}
