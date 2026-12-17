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
 * 抬升方向选择卡：卡面用用户给的那张 3D 渲染图（左半 = 由内向外，右半 = 由外向内）。
 *
 * <p>v7.5 起照参考图重排：单选圆点移到卡框<b>外面正上方</b>，卡框只装图。
 * 图按 contain 居中（不裁切，整圈柱阵都看得见），卡内垫深底；
 * 选中靠淡青细描边 + 外发光 + 圆点发光区分。</p>
 */
final class RiseCardView extends View {

    static final int INNER_HIGH = 0;   // 由内向外抬升（内圈先起）
    static final int OUTER_HIGH = 1;   // 由外向内抬升（外圈先起）

    private final int mode;
    private boolean checked;

    private Bitmap photo;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF dst = new RectF();
    private final Rect src = new Rect();
    private final Path clip = new Path();
    private final float d;

    RiseCardView(Context c, int mode) {
        super(c);
        this.mode = mode;
        d = getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(12f * d);
        text.setFakeBoldText(true);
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
        float cardTop = 34f * d;                 // 上面留给圆点
        rect.set(1.5f * d, cardTop, w - 1.5f * d, h - 1.5f * d);

        // 圆角内的照片：center-crop 铺满
        if (photo == null) {
            photo = BitmapFactory.decodeResource(getResources(),
                    mode == INNER_HIGH ? R.drawable.rise_inner : R.drawable.rise_outer);
        }
        // 卡内深底（图片 contain 后四周的留白靠它补）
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
            // 底部压暗，给文字留对比
            scrim.setShader(new LinearGradient(0, rect.bottom - rect.height() * 0.24f,
                    0, rect.bottom, 0x00000000, 0xC6050B13, Shader.TileMode.CLAMP));
            cv.drawRect(rect, scrim);
            scrim.setShader(null);
            cv.restore();
        }

        // 外发光 + 细描边
        if (checked) {
            stroke.setStrokeWidth(4f * d);
            stroke.setColor(0x3384DCF7);
            cv.drawRoundRect(rect, r, r, stroke);
        }
        stroke.setStrokeWidth((checked ? 1.4f : 1f) * d);
        stroke.setColor(checked ? 0xFF9BE4FA : 0xFF2A4A63);
        cv.drawRoundRect(rect, r, r, stroke);

        // 单选圆点：卡框外面正上方，照参考图做成"发光滑圆 + 亮环"
        drawRadio(cv, w / 2f, 15f * d);

        // 标题
        text.setColor(checked ? 0xFFF4FCFF : 0xFFD3E2EC);
        cv.drawText(mode == INNER_HIGH ? "由内向外" : "由外向内", w / 2f, h - 12f * d, text);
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
