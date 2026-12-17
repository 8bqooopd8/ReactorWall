package com.az3.reactorwall;

import android.content.Context;

/**
 * 一帧要用到的全部参数，从 SharedPreferences 一次性读出来打包。
 * 以前每帧二十来次 Prefs.xxx() 查询（SharedPreferences 内部有锁），
 * 现在改成「设置变化时才重新打包」，帧循环只读一个 volatile 引用。
 */
final class Params {

    float sens = 1.6f;
    float width = 0.02f;
    float tight = 1.04f;
    float ring = 0.85f;
    int count = 1100;
    int rings = 17;
    float size = 1.0f;
    int hue = 0;
    int sat = 100;
    int layout = 0;              // 0 圆盘 1 网格
    int gridView = 0;            // 网格视角 0 斜俯 1 低斜 2 俯视 3 掠地 4 中高 5 对角 6 远眺
    int gSpikeRate = 10;         // 尖刺频率（每秒几根）
    boolean gSpikeNear = false;  // 尖刺只在屏幕内生成
    boolean gTapSpike = false;   // 点一下弹一根尖刺
    boolean fill = false;        // 圆盘铺满全屏
    boolean gFill = false;       // 网格铺满全屏
    int gGap = 86;               // 网格形状（缝隙 %）
    int gCount = 5000;           // 网格格子数
    int gRows = 0;               // 网格纵深行数，0 = 自动
    int gSize = 100;             // 网格占屏 %
    int gWidth = 100;            // 网格柱粗 %
    int gRing = 100;             // 网格光环亮度 %
    boolean gRingFull = true;    // 网格光环模式
    int gFun = 5;                // 网格趣味位：1 涟漪 / 4 点头
    int gDist = 0;               // 网格分布：0 内→外 / 1 外→内 / 2 尖刺 / 3 纯尖刺
    boolean gradOn = false;
    int gaH = 40, gaS = 118;      // 柱尖色
    int gbH = 196, gbS = 105;     // 柱根色
    String bgUri = "";
    int style = 0;
    int view = 1;
    int fps = 45;
    int rise = 0;
    boolean ringFull = false;
    boolean spin = true;
    int fun = 0;
    float camD = 2.6f;
    float camTheta = -6f;
    float camY = 0.58f;

    static Params load(Context c) {
        Params p = new Params();
        p.sens = Prefs.sens(c);
        p.width = Prefs.width(c);
        p.tight = Prefs.tight(c) / 100.0f;
        p.ring = Prefs.ring(c);
        p.count = Prefs.count(c);
        p.rings = Prefs.rings(c);
        p.size = Prefs.size(c);
        p.hue = Prefs.hue(c);
        p.sat = Prefs.sat(c);
        p.layout = Prefs.layout(c);
        p.gridView = Prefs.gridView(c);
        p.gSpikeRate = Prefs.gridSpikeRate(c);
        p.gSpikeNear = Prefs.gridSpikeNear(c);
        p.gTapSpike = Prefs.gridTapSpike(c);
        p.fill = Prefs.fillDisc(c);
        p.gFill = Prefs.fillGrid(c);
        p.gGap = Prefs.gridGap(c);
        p.gCount = Prefs.gridCount(c);
        p.gRows = Prefs.gridRows(c);
        p.gSize = Prefs.gridSizePct(c);
        // 柱粗两档各存各的：铺满档读 gwidthfill（实际乘 2.4），普通档读原来那份
        p.gWidth = Prefs.fillGrid(c) ? Prefs.gridWidthFill(c) : Prefs.gridWidthPct(c);
        p.gRing = Prefs.gridRingPct(c);
        p.gRingFull = Prefs.gridRingFull(c);
        p.gFun = Prefs.gridFunFlags(c);
        p.gDist = Prefs.gridDist(c);
        p.gDist = Prefs.gridDist(c);
        p.gradOn = Prefs.gradOn(c);
        p.gaH = Prefs.gradA_Hue(c);
        p.gaS = Prefs.gradA_Sat(c);
        p.gbH = Prefs.gradB_Hue(c);
        p.gbS = Prefs.gradB_Sat(c);
        p.bgUri = Prefs.bgUri(c);
        p.style = Prefs.style(c);
        p.view = Prefs.view(c);
        p.fps = Prefs.fps(c);
        p.rise = Prefs.rise(c);
        p.ringFull = Prefs.ringFull(c);
        p.spin = Prefs.spin(c);
        p.fun = Prefs.funFlags(c);
        p.camD = Prefs.camDist(c);
        p.camTheta = Prefs.camTheta(c);
        p.camY = Prefs.camTargetY(c);
        return p;
    }
}