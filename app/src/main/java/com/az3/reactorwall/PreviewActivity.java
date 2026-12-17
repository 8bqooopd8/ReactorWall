package com.az3.reactorwall;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** 全屏预览：和壁纸用同一个 Scene，参数实时读 Prefs，所见即所得。 */
public class PreviewActivity extends Activity {

    private GLSurfaceView gl;
    private TextView styleTag;

    @Override
    /**
     * 全屏预览：一条 GLSurfaceView + 同一份 {@link Scene}，参数与壁纸同源，所见即所得。
     * 顶部提示行 3 秒后淡出；onPause 里 release，不做常驻。
     */
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#050B13"));

        gl = new GLSurfaceView(this);
        gl.setEGLContextClientVersion(2);
        gl.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        renderer = new Renderer(this);
        gl.setRenderer(renderer);
        gl.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        root.addView(gl, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));

        styleTag = new TextView(this);
        styleTag.setTextColor(Color.parseColor("#8FD9F5"));
        styleTag.setTextSize(12);
        styleTag.setText(styleName());
        bar.addView(styleTag, new LinearLayout.LayoutParams(0, -2, 1f));

        Button sw = new Button(this);
        sw.setText("切换风格");
        sw.setAllCaps(false);
        sw.setTextSize(13);
        sw.setTextColor(Color.parseColor("#E6F1F8"));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor("#16202A"));
        d.setCornerRadius(dp(10));
        d.setStroke(dp(1), Color.parseColor("#26333F"));
        sw.setBackground(d);
        sw.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = (Prefs.style(PreviewActivity.this) + 1) % 4;
                Prefs.setStyle(PreviewActivity.this, next);
                styleTag.setText(styleName());
            }
        });
        bar.addView(sw, new LinearLayout.LayoutParams(dp(110), dp(42)));

        Button sh = new Button(this);
        sh.setText("摇一下");
        sh.setAllCaps(false);
        sh.setTextSize(13);
        sh.setTextColor(Color.parseColor("#E6F1F8"));
        GradientDrawable ds = new GradientDrawable();
        ds.setColor(Color.parseColor("#16202A"));
        ds.setCornerRadius(dp(10));
        ds.setStroke(dp(1), Color.parseColor("#26333F"));
        sh.setBackground(ds);
        sh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (renderer != null) {
                    renderer.shake(1f, 0f);      // 往右推一下，看回弹
                }
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(88), dp(42));
        slp.leftMargin = dp(8);
        bar.addView(sh, slp);

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-1, -2);
        blp.gravity = Gravity.BOTTOM;
        root.addView(bar, blp);

        TextView tip = new TextView(this);
        tip.setText("预览模式 · 按返回键退出");
        tip.setTextColor(Color.parseColor("#66757F"));
        tip.setTextSize(11);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2);
        tlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tlp.topMargin = dp(40);
        root.addView(tip, tlp);

        gl.setOnTouchListener(new View.OnTouchListener() {
            private float lastX, lastY;
            private float lastSpan;
            private boolean free;
            private long downAt;
            private float downX, downY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                free = Prefs.view(PreviewActivity.this) == 6;   // 6=自由（5 现在是中央视角）
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    downAt = System.currentTimeMillis();
                    downX = e.getX();
                    downY = e.getY();
                    moved = false;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE
                        && Math.hypot(e.getX() - downX, e.getY() - downY) > 18f) {
                    moved = true;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    boolean tap = !moved && System.currentTimeMillis() - downAt < 260L;
                    if (tap && Prefs.layout(PreviewActivity.this) == 0
                            && Prefs.funRipple(PreviewActivity.this) && renderer != null) {
                        int vw = Math.max(1, v.getWidth()), vh = Math.max(1, v.getHeight());
                        renderer.ripple(e.getX() / vw, e.getY() / vh);
                    }
                }
                if (!free) {
                    return true;          // 非自由视角只吃轻点，不吃拖动
                }
                if (e.getPointerCount() >= 2) {
                    float span = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_POINTER_DOWN
                            || lastSpan == 0f) {
                        lastSpan = span;
                        return true;
                    }
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE && lastSpan > 1f) {
                        float k = span / lastSpan;
                        lastSpan = span;
                        int cur = Math.round(Prefs.camDist(PreviewActivity.this) * 100f);
                        Prefs.setCamDist(PreviewActivity.this, Math.round(cur / k));
                    }
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_POINTER_UP) {
                        lastSpan = 0f;
                    }
                    return true;
                }
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        lastX = e.getX();
                        lastY = e.getY();
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float dx = e.getX() - lastX;
                        float dy = e.getY() - lastY;
                        lastX = e.getX();
                        lastY = e.getY();
                        int th = Math.round(Prefs.camTheta(PreviewActivity.this) + dy * 0.25f);
                        Prefs.setCamTheta(PreviewActivity.this, th);
                        int d = Math.round((Prefs.camDist(PreviewActivity.this) - dx * 0.01f) * 100f);
                        Prefs.setCamDist(PreviewActivity.this, d);
                        break;
                    }
                    default:
                        break;
                }
                return true;
            }
        });

        setContentView(root);
    }

    private Renderer renderer;

    private String styleName() {
        switch (Prefs.style(this)) {
            case Prefs.STYLE_VOXEL: return "方块阶梯";
            case Prefs.STYLE_CHAMPAGNE: return "香槟金柱林";
            case Prefs.STYLE_BRONZE: return "古铜金穹顶";
            default: return "针状穹顶";
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onResume() {
        super.onResume();
        gl.onResume();
    }

    @Override
    protected void onPause() {
        gl.onPause();
        super.onPause();
    }

    static class Renderer implements GLSurfaceView.Renderer {

        private final Context ctx;
        private final Scene scene = new Scene();
        private int vw = 1, vh = 1;

        void ripple(float nx, float ny) {
            scene.ripple(nx, ny, vw, vh);
        }

        void shake(float ax, float az) {
            scene.shake(ax, az);
        }
        private long t0 = System.nanoTime();
        private int w = 1, h = 1;

        Renderer(Context c) {
            this.ctx = c.getApplicationContext();
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig cfg) {
            t0 = System.nanoTime();
            GLES20.glClearColor(0.012f, 0.018f, 0.026f, 1f);
            scene.init(ctx);
            scene.setTint(Prefs.hue(ctx), Prefs.sat(ctx));
            scene.setGradient(Prefs.gradOn(ctx), Prefs.gradA_Hue(ctx), Prefs.gradA_Sat(ctx),
                    Prefs.gradB_Hue(ctx), Prefs.gradB_Sat(ctx));
            scene.setLayout(Prefs.layout(ctx), Prefs.gridView(ctx));
            scene.setGrid(Prefs.gridCount(ctx), Prefs.gridRows(ctx),
                    Prefs.gridSizePct(ctx), Prefs.gridWidthPct(ctx), Prefs.gridGap(ctx));
            scene.setGridRing(Prefs.gridRingPct(ctx));
            scene.setGridDist(Prefs.gridDist(ctx));
            scene.setFill(ctx != null && Prefs.layout(ctx) == 1
                    ? Prefs.fillGrid(ctx) : Prefs.fillDisc(ctx));
            loadBg();
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            w = Math.max(1, width);
            h = Math.max(1, height);
            vw = w;
            vh = h;
            GLES20.glViewport(0, 0, w, h);
        }

        /** 预览页也显示自定义背景：只解一次，切到后台回来不重解。 */
        private void loadBg() {
            final String uri = Prefs.bgUri(ctx);
            if (uri.length() == 0) {
                scene.setBackgroundBitmap(null);
                return;
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    android.graphics.Bitmap bmp = null;
                    try {
                        android.content.ContentResolver cr = ctx.getContentResolver();
                        android.net.Uri u = android.net.Uri.parse(uri);
                        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                        o.inJustDecodeBounds = true;
                        java.io.InputStream i1 = cr.openInputStream(u);
                        android.graphics.BitmapFactory.decodeStream(i1, null, o);
                        i1.close();
                        int sample = 1;
                        while (Math.max(o.outWidth, o.outHeight) / sample > 2048) {
                            sample *= 2;
                        }
                        android.graphics.BitmapFactory.Options o2 = new android.graphics.BitmapFactory.Options();
                        o2.inSampleSize = sample;
                        java.io.InputStream i2 = cr.openInputStream(u);
                        bmp = android.graphics.BitmapFactory.decodeStream(i2, null, o2);
                        i2.close();
                    } catch (Throwable ignored) {
                    }
                    scene.setBackgroundBitmap(bmp);
                }
            }, "pv-bg").start();
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            // 每帧同步一次布局与铺满开关（内部有变化判定），这样在预览页里拨开关能立刻看到
            scene.setLayout(Prefs.layout(ctx), Prefs.gridView(ctx));
            scene.setFill(Prefs.layout(ctx) == 1 ? Prefs.fillGrid(ctx) : Prefs.fillDisc(ctx));
            scene.setSpikeRate(Prefs.gridSpikeRate(ctx));
            scene.setSpikeNear(Prefs.gridSpikeNear(ctx));
            scene.setTapSpike(Prefs.gridTapSpike(ctx));
            scene.draw(w, h, (System.nanoTime() - t0) / 1.0e9f,
                    Prefs.sens(ctx), Prefs.ring(ctx), Prefs.count(ctx),
                    Prefs.width(ctx), Prefs.tight(ctx) / 100f, Prefs.style(ctx), Prefs.rise(ctx),
                    Prefs.layout(ctx) == 1 ? Prefs.gridRingFull(ctx) : Prefs.ringFull(ctx), Prefs.view(ctx),
                    new float[]{Prefs.camDist(ctx), Prefs.camTheta(ctx), Prefs.camTargetY(ctx)},
                    Prefs.spin(ctx),
                    Prefs.layout(ctx) == 1 ? Prefs.gridFunFlags(ctx) : Prefs.funFlags(ctx),
                    Prefs.rings(ctx), Prefs.size(ctx));
        }
    }
}