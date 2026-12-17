package com.az3.reactorwall;

import android.content.Context;
import android.content.SharedPreferences;

/** 所有可调参数集中在这里，壁纸服务与界面共用同一份 SharedPreferences。 */
final class Prefs {

    static final String FILE = "reactor_wall";

    static final String K_SENS = "sens";
    static final String K_RING = "ringpct";
    static final String K_COUNT = "count";
    /** 同心圈层数。以前写死 17，现在可调：圈多一点像密纹唱片，圈少一点像阶梯。 */
    static final String K_RINGS = "rings";
    /** 占屏比例（百分数）：缩放外圈半径，100 = 原始构图。 */
    static final String K_SIZE = "size";
    /** 自定义背景图（SAF uri 字符串），空 = 用内置深空底。 */
    static final String K_BG = "bg";
    /** 调色：色相 0..359，饱和度 50..160（百分数）。0/100 等于不调色。 */
    static final String K_HUE = "hue";
    static final String K_SAT = "sat";
    /** 双色渐变：0/1 开关，A 是柱尖色、B 是柱根色，色相与饱和沿用上面那套范围。 */
    static final String K_GRAD_ON = "gradon";
    static final String K_GA_H = "gah";
    static final String K_GA_S = "gas";
    static final String K_GB_H = "gbh";
    static final String K_GB_S = "gbs";
    /** 布局：0 = 圆盘同心环（原样），1 = 网格方阵铺满整屏。 */
    static final String K_LAYOUT = "layout";
    /** 网格视角：0 贴屏幕（柱朝观众）/ 1 躺地面斜看 / 2 正上方俯视。 */
    static final String K_GRIDVIEW = "gridview";
    static final String K_FILL = "filld";       // 圆盘：铺满全屏（不露壁纸）
    static final String K_G_FILL = "gfill";     // 网格：铺满全屏（各自独立）
    static final String K_G_SPIKE_RATE = "gspikerate";  // 尖刺频率：每秒几根
    static final String K_G_SPIKE_NEAR = "gspikenear";  // 尖刺只在屏幕内生成
    static final String K_G_TAP_SPIKE = "gtapspike";     // 点一下在落点弹一根尖刺
    static final String K_G_WIDTH_FILL = "gwidthfill";   // 铺满档专用柱粗（滑杆原值 30..100，实际 ×2.4）
    static final String K_G_GAP = "ggap";       // 网格形状：留缝（%），100 = 严丝合缝
    static final String K_G_COUNT = "gcount";   // 网格柱数（格子数）
    static final String K_G_ROWS = "grows";     // 网格行数（纵深），0 = 按屏幕比例自动
    static final String K_G_SIZE = "gsize";     // 网格占屏（%）
    static final String K_G_WIDTH = "gwidth";   // 网格柱粗（占格边长的 %）
    static final String K_G_RING = "gring";     // 网格光环亮度（%）
    static final String K_G_RINGFULL = "gringfull"; // 网格光环模式：true = 全程散完再起
    static final String K_G_DIST = "gdist";     // 网格分布：0 由内向外 / 1 由外向内 / 2 尖刺（随机点位）
    static final String K_G_RIP = "grip";       // 网格点击涟漪（跟圆盘那条各存各的）
    static final String K_G_BOB = "gbob";       // 网格低频点头
    static final String K_G_CHK = "gcheck";     // 网格棋盘翻面（奇偶格反相起伏）
    static final String K_G_SCAN = "gscan";     // 网格雷达扫描线
    static final String K_G_FLASH = "gflash";   // 网格踩点闪顶
    static final String K_TIGHT = "tight";
    static final String K_LOWPOWER = "lowpower";   // 旧键，只用于迁移
    static final String K_FPS = "fpsmode2";       // 0 省电 30 / 1 均衡 45 / 2 极致 60
    static final String K_FPSMIG = "fpsmig";      // 迁移标记
    static final String K_STYLE = "style";
    static final String K_WIDTH = "w";   // w0 / w1，按风格分开存滑杆位置
    static final String K_RINGFULL = "ringfull"; // 1 = 一道光环扫到边缘散完再起下一道
    static final String K_NOTICE = "noticeseen"; // 已读公告版本号，用来决定铃铛上那个小点要不要亮
    static final String K_ECHO = "echo2";     // 整机混音时尝试同时外放（实验）
    static final String K_LOCAL = "localuri";   // 本地音乐文件 uri（兼容旧版，取第一首）
    static final String K_LOCAL_LIST = "locallist"; // 本地音乐列表，换行分隔
    static final String K_LOCAL_OUT = "localout"; // 本地音乐是否同时外放
    static final String K_SRC = "src";     // 0 = 整机混音（失败转录屏）/ 1 = 麦克风 / 2 = 只走录屏
    static final String K_MICSEN = "micsen"; // 麦克风灵敏度 0=低 1=中 2=高
    static final String K_FUN_RIP = "funrip";     // 点击涟漪（默认开）
    static final String K_FUN_SHAKE = "funshake"; // 摇晃联动（默认关）
    static final String K_FUN_BOB = "funbob";     // 低频点头（默认开）
    static final String K_HIDE_NOTI = "hidenoti"; // 采集通知尽量低调：最低优先级静音渠道 + 延迟出现 + 可划掉
    static final String K_FUN_DBL = "fundbl";     // 双击切换风格（默认开；关掉后双击就只是两次涟漪）
    static final String K_FUN_BLAST = "funblast"; // 长按蓄力爆裂（默认关：怕误触，用户明确要求默认关）
    static final String K_FUN_QUIET = "funquiet"; // 安静时收拢成小环（默认开：8 秒没声音收成小环，一有声立刻散开）
    static final String K_FUNDEF = "fundef3";   // 迁移：定调一整套趣味默认，只推一次
    static final String K_SPIN = "spin";   // 1 = 跟随音乐转圈（默认开）
    static final String K_LIFT = "lift";   // 1 = 全柱抬升（压窄频宽 + 分段自动增益）
    static final String K_RISE = "rise"; // 0 = 由内向外（默认），1 = 由外向内
    static final String K_VIEW = "view"; // 0 = 平视，1 = 低角（默认），2 = 俯视中央
    static final String K_VIEWDEF = "viewdef_low"; // 迁移标记：默认值从平视改成低角，只强推一次
    static final String K_CAMD = "camd";  // 自由视角：距离，存 x100
    static final String K_CAMT = "camt";  // 自由视角：仰角（度）
    static final String K_CAMY = "camy";  // 自由视角：目标高度，存 x100
    static final String K_AUTO = "autook";   // 用户在手机管家里开过自启动、并在这里亲口确认过一次
    static final String K_WANT = "wantcap"; // 上次退出时用户是不是让采集开着：开机广播只在这种情况才拉一次

    static final int STYLE_NEEDLE = 0;      // 针状穹顶
    static final int STYLE_VOXEL = 1;       // 方块阶梯环
    static final int STYLE_CHAMPAGNE = 2;   // 香槟金柱林
    static final int STYLE_BRONZE = 3;      // 古铜金穹顶

    private Prefs() {
    }

    /** 统一入口：整个 App 只有这一个 SharedPreferences 文件（reactor_wall），壁纸与控制台共享。 */
    /** 进程内缓存这一份实例：Scene 每帧要读几十个键，省掉反复按名字查表。 */
    private static SharedPreferences cached;

    static SharedPreferences get(Context c) {
        SharedPreferences s = cached;
        if (s == null) {
            s = c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
            cached = s;
        }
        return s;
    }

    static int style(Context c) {
        int v = get(c).getInt(K_STYLE, STYLE_NEEDLE);
        return (v < 0 || v > 3) ? STYLE_NEEDLE : v;
    }

    /** 自启动是否已手动确认开启（系统不开放读取，只能用户点一次记下来）。 */
    static boolean autostartOk(Context c) { return get(c).getBoolean(K_AUTO, false); }

    static void setAutostartOk(Context c, boolean v) { get(c).edit().putBoolean(K_AUTO, v).apply(); }

    /** 采集中标记：开机广播读它，用户主动停掉后就不再自动拉起。 */
    static boolean wantCapture(Context c) { return get(c).getBoolean(K_WANT, false); }

    static void setWantCapture(Context c, boolean v) { get(c).edit().putBoolean(K_WANT, v).apply(); }

    static void setStyle(Context c, int v) {
        get(c).edit().putInt(K_STYLE, v).apply();
    }

    static int view(Context c) {
        SharedPreferences p = get(c);
        if (!p.getBoolean(K_VIEWDEF, false)) {
            // 默认视角从平视改成低角，升级后第一次进来强推一次，之后尊重用户选择
            p.edit().putInt(K_VIEW, 1).putBoolean(K_VIEWDEF, true).apply();
            return 1;
        }
        // v8.21 在「自由」前面插了「中央视角」：老的 5（自由）要挪到 6，
        // 只迁移一次，否则用户主动选回 5（中央视角）会被反复改回 6。
        if (!p.getBoolean("viewmig6", false)) {
            if (p.getInt(K_VIEW, 1) == 5) {
                p.edit().putInt(K_VIEW, 6).apply();
            }
            p.edit().putBoolean("viewmig6", true).apply();
        }
        int v = p.getInt(K_VIEW, 1);
        return (v < 0 || v > 6) ? 1 : v;
    }

    static void setView(Context c, int v) {
        get(c).edit().putInt(K_VIEW, v).apply();
    }

    /** 自由视角的距离，世界单位。 */
    static float camDist(Context c) {
        return get(c).getInt(K_CAMD, 260) * 0.01f;
    }

    static void setCamDist(Context c, int v100) {
        get(c).edit().putInt(K_CAMD, Math.max(160, Math.min(700, v100))).apply();
    }

    /** 自由视角的仰角，负数=往上仰望，0 平视，80 接近正上方俯视。 */
    static float camTheta(Context c) {
        return get(c).getInt(K_CAMT, -6);
    }

    static void setCamTheta(Context c, int deg) {
        get(c).edit().putInt(K_CAMT, Math.max(-25, Math.min(85, deg))).apply();
    }

    /** 相机看向的高度（环阵中心/柱顶之间）。 */
    static float camTargetY(Context c) {
        return get(c).getInt(K_CAMY, 58) * 0.01f;
    }

    static void setCamTargetY(Context c, int v100) {
        get(c).edit().putInt(K_CAMY, Math.max(0, Math.min(120, v100))).apply();
    }

    /** 抬升方向：0 由内向外（内圈=低频，先起），1 由外向内（外圈=低频）。 */
    static int rise(Context c) {
        return get(c).getInt(K_RISE, 0) == 1 ? 1 : 0;
    }

    static void setRise(Context c, int v) {
        get(c).edit().putInt(K_RISE, v == 1 ? 1 : 0).apply();
    }

    static float sens(Context c) {
        float f = get(c).getFloat(K_SENS, 1.6f);
        return Math.max(0.8f, Math.min(4.0f, f));
    }

    /**
     * 柱数。上限从 1400 提到 1600：Scene.buildPillars 内部本来就夹到 1600，
     * 之前 UI 上限更低，等于把可选项白放着。默认 800 → 1100（外圈柱距 0.080 → 0.058）。
     */
    static int count(Context c) {
        // 商店版默认 5000 根（上架观感），自用版维持 1100 不动。
        // 上限从 1600 提到 5000 与 Scene.buildPillars 的夹取保持一致，
        // 否则滑杆拖到底也只会得到 1600。
        int def = 1100;
        int v = get(c).getInt(K_COUNT, def);
        return Math.max(200, Math.min(5000, v));
    }

    /** 圈层数，夹在 6..40。低于 6 会退化成几道同心圆看不出层次，高于 40 每圈柱子太少反而不成形。 */
    static int rings(Context c) {
        int v = get(c).getInt(K_RINGS, 17);
        return Math.max(6, Math.min(40, v));
    }

    /**
     * 占屏比例，返回倍数（0.6..1.6）。只缩放外圈半径 r1，内圈 r0 跟着等比走，
     * 所以柱子之间的相对疏密不变，只是整个盘变大或变小。
     * 默认 1.0：老用户升级后构图与之前完全一致。
     */
    static float size(Context c) {
        int v = get(c).getInt(K_SIZE, 100);
        return Math.max(60, Math.min(160, v)) / 100.0f;
    }

    /** 自定义背景图的 uri；空串表示用内置深空底。 */
    static String bgUri(Context c) {
        String v = get(c).getString(K_BG, "");
        return v == null ? "" : v;
    }

    static int hue(Context c) {
        return Math.max(0, Math.min(359, get(c).getInt(K_HUE, 0)));
    }

    static int sat(Context c) {
        return Math.max(50, Math.min(160, get(c).getInt(K_SAT, 100)));
    }

    /** 渐变是否开启。 */
    static boolean gradOn(Context c) {
        return get(c).getBoolean(K_GRAD_ON, false);
    }

    /** 柱尖色 / 柱根色，默认金黄 → 深青，和现在的金色调子接得上。 */
    static int gradA_Hue(Context c) { return clampHue(get(c).getInt(K_GA_H, 40)); }
    static int gradA_Sat(Context c) { return clampSat(get(c).getInt(K_GA_S, 118)); }
    static int gradB_Hue(Context c) { return clampHue(get(c).getInt(K_GB_H, 196)); }
    static int gradB_Sat(Context c) { return clampSat(get(c).getInt(K_GB_S, 105)); }

    static int layout(Context c) {
        return get(c).getInt(K_LAYOUT, 0) == 1 ? 1 : 0;
    }

    static int gridView(Context c) {
        return Math.max(0, Math.min(6, get(c).getInt(K_GRIDVIEW, 0)));   // 七档机位，0/1/2 沿用旧编号
    }

    /** 色相夹到 0–359、饱和度夹到 50–160。删网格参数时把这两个辅助方法一起删了，补回来。 */
    private static int clampHue(int v) { return Math.max(0, Math.min(359, v)); }

    private static int clampSat(int v) { return Math.max(50, Math.min(160, v)); }

    // 网格自己的一套参数，和圆盘那套完全分开存
    /** 圆盘铺满全屏（不看壁纸照片）。 */
    static boolean fillDisc(Context c) {
        return get(c).getBoolean(K_FILL, false);
    }

    /** 网格铺满全屏：缝隙归零、方阵撑到屏幕外。 */
    static boolean fillGrid(Context c) {
        return get(c).getBoolean(K_G_FILL, false);
    }

    static int gridGap(Context c) {
        return Math.max(60, Math.min(100, get(c).getInt(K_G_GAP, 86)));
    }

    /** 网格格子数：cols×rows 的总量，夹取区间与 Scene.buildGrid 一致。 */
    static int gridCount(Context c) {
        return Math.max(200, Math.min(5000, get(c).getInt(K_G_COUNT, 5000)));
    }

    /** 网格纵深行数。0 表示按屏幕比例自动推，>0 时按这个行数反推列数。 */
    static int gridRows(Context c) {
        return Math.max(0, Math.min(120, get(c).getInt(K_G_ROWS, 0)));
    }

    static int gridSizePct(Context c) {
        return Math.max(60, Math.min(160, get(c).getInt(K_G_SIZE, 100)));
    }

    /** 网格柱粗：方块占格边长的百分比，100 = 撑满格子（再由「形状」决定留缝）。 */
    /** 点一下屏幕就在落点弹一根尖刺（跟点击涟漪互相独立）。 */
    static boolean gridTapSpike(Context c) {
        return get(c).getBoolean(K_G_TAP_SPIKE, false);
    }

    /** 尖刺只在屏幕看得到的地方生成（落点往中间收）。 */
    static boolean gridSpikeNear(Context c) {
        return get(c).getBoolean(K_G_SPIKE_NEAR, false);
    }

    /** 尖刺频率：每秒最多冒几根（2~100），默认 10。 */
    static int gridSpikeRate(Context c) {
        return Math.max(2, Math.min(100, get(c).getInt(K_G_SPIKE_RATE, 10)));
    }

    /** 铺满档专用柱粗：滑杆原值，实际粗细 = 它 × 2.4（默认 81 → 约 195%）。 */
    static int gridWidthFill(Context c) {
        return Math.max(30, Math.min(100, get(c).getInt(K_G_WIDTH_FILL, 81)));
    }

    static int gridWidthPct(Context c) {
        return Math.max(30, Math.min(100, get(c).getInt(K_G_WIDTH, 100)));
    }

    static int gridRingPct(Context c) {
        return Math.max(0, Math.min(100, get(c).getInt(K_G_RING, 100)));
    }

    static boolean gridRingFull(Context c) {
        return get(c).getBoolean(K_G_RINGFULL, true);
    }

    /** 网格分布三档：0 由内向外（默认）/ 1 由外向内 / 2 尖刺（高音随机冒尖刺，旧的慢慢缩回）。 */
    static int gridDist(Context c) {
        return Math.max(0, Math.min(3, get(c).getInt(K_G_DIST, 0)));   // 0 内→外 / 1 外→内 / 2 尖刺 / 3 纯尖刺
    }

    /** 网格只开这两样趣味：点击涟漪、低频点头。蓄力爆裂/双击切风格/摇晃/安静收拢都不接。 */
    static boolean gridRipple(Context c) {
        return get(c).getBoolean(K_G_RIP, true);
    }

    static boolean gridBob(Context c) {
        return get(c).getBoolean(K_G_BOB, true);
    }

    static boolean gridCheck(Context c) {
        return get(c).getBoolean(K_G_CHK, false);
    }

    static boolean gridScan(Context c) {
        return get(c).getBoolean(K_G_SCAN, false);
    }

    static boolean gridFlash(Context c) {
        return get(c).getBoolean(K_G_FLASH, false);
    }

    /** 网格的趣味位：1 涟漪 / 4 点头 / 32 棋盘翻面 / 64 雷达扫描 / 128 踩点闪顶。 */
    static int gridFunFlags(Context c) {
        int f = 0;
        if (gridRipple(c)) f |= 1;
        if (gridBob(c)) f |= 4;
        if (gridCheck(c)) f |= 32;
        if (gridScan(c)) f |= 64;
        if (gridFlash(c)) f |= 128;
        return f;
    }

    static int tight(Context c) {
        int v = get(c).getInt(K_TIGHT, 104);
        return Math.max(60, Math.min(140, v));
    }

    static int ringPct(Context c) {
        int v = get(c).getInt(K_RING, 85);
        return Math.max(0, Math.min(100, v));
    }

    static float ring(Context c) {
        return ringPct(c) / 100.0f;
    }

    static boolean ringFull(Context c) {
        return get(c).getBoolean(K_RINGFULL, true);   // 默认全程扩散
    }

    static String localUri(Context c) { return get(c).getString(K_LOCAL, ""); }
    static java.util.List<String> localList(Context c) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        String raw = get(c).getString(K_LOCAL_LIST, "");
        if (raw.length() > 0) {
            for (String one : raw.split("\n")) {
                if (one.trim().length() > 0) {
                    out.add(one.trim());
                }
            }
        }
        if (out.isEmpty()) {
            String single = get(c).getString(K_LOCAL, "");
            if (single.length() > 0) {
                out.add(single);
            }
        }
        return out;
    }

    static void setLocalList(Context c, java.util.List<String> list) {
        StringBuilder b = new StringBuilder();
        for (String one : list) {
            if (b.length() > 0) {
                b.append('\n');
            }
            b.append(one);
        }
        get(c).edit().putString(K_LOCAL_LIST, b.toString())
                .putString(K_LOCAL, list.isEmpty() ? "" : list.get(0)).apply();
    }

    static boolean echoLocal(Context c) { return get(c).getBoolean(K_LOCAL_OUT, false); }
    static void setEchoLocal(Context c, boolean v) { get(c).edit().putBoolean(K_LOCAL_OUT, v).apply(); }

    /**
     * 首次安装默认给「麦克风」：它不需要模块、不需要录屏，给完 RECORD_AUDIO 就能用。
     * 老用户已经存过 k_src 的不受影响（走下面的迁移标记只推一次）。
     */
    /**
     * 音频通道 0=整机混音 1=麦克风 2=录屏 3=本地音乐。
     * 首次安装默认给麦克风（不需要模块、不需要录屏授权），用 srcdef_mic 标记只推一次；
     * 老用户存过 K_SRC 的完全不受影响——这是本项目所有「改默认值」的统一做法。
     */
    static int src(Context c) {
        SharedPreferences p = get(c);
        if (p.contains(K_SRC)) {
            return p.getInt(K_SRC, 1);
        }
        if (!p.getBoolean("srcdef_mic", false)) {
            p.edit().putInt(K_SRC, 1).putBoolean("srcdef_mic", true).apply();
            return 1;
        }
        return p.getInt(K_SRC, 1);
    }
    static void setSrc(Context c, int v) { get(c).edit().putInt(K_SRC, v < 0 || v > 3 ? 0 : v).apply(); }

    static boolean echo(Context c) { return get(c).getBoolean(K_ECHO, false); }
    static void setEcho(Context c, boolean v) { get(c).edit().putBoolean(K_ECHO, v).apply(); }

    static int micSens(Context c) {
        int v = get(c).getInt(K_MICSEN, 1);
        return v < 0 || v > 2 ? 1 : v;
    }
    static void setMicSens(Context c, int v) { get(c).edit().putInt(K_MICSEN, v).apply(); }

    static boolean hideNoti(Context c) { return get(c).getBoolean(K_HIDE_NOTI, false); }

    static boolean funDouble(Context c) { return get(c).getBoolean(K_FUN_DBL, true); }

    static boolean funRipple(Context c) { return get(c).getBoolean(K_FUN_RIP, true); }
    static boolean funShake(Context c) {
        ensureFunDefaults(c);
        return get(c).getBoolean(K_FUN_SHAKE, false);
    }

    /** 定调一整套趣味默认：涟漪开 / 双击切风格开 / 蓄力爆裂关 / 安静收拢开 / 摇晃关 / 低频点头开。
     *  只强推一次，之后用户怎么改就怎么存。 */
    static void ensureFunDefaults(Context c) {
        SharedPreferences p = get(c);
        if (p.getBoolean(K_FUNDEF, false)) return;
        p.edit().putBoolean(K_FUN_RIP, true)
                .putBoolean(K_FUN_DBL, true)
                .putBoolean(K_FUN_BLAST, false)
                .putBoolean(K_FUN_QUIET, true)
                .putBoolean(K_FUN_SHAKE, false)
                .putBoolean(K_FUN_BOB, true)
                .putBoolean(K_FUNDEF, true).apply();
    }
    static boolean funBob(Context c) { return get(c).getBoolean(K_FUN_BOB, true); }
    static boolean funBlast(Context c) { return get(c).getBoolean(K_FUN_BLAST, false); }
    static boolean funQuiet(Context c) { return get(c).getBoolean(K_FUN_QUIET, true); }

    static final String K_DISCDEF = "discdef2";   // 迁移：圆盘七项回滚到 v8.36 那套，只跑一次

    /** v8.37 误把圆盘七项强推成满值（柱数 5000 / 圈层 40 / 占屏 160% / 柱粗拉满），
     *  实机上柱顶叠成一片、看着像一堵金墙。这里回滚到 v8.36 那套：
     *  柱数 1100 / 圈层 17 / 占屏 100% / 柱粗滑杆 10 / 紧凑度 104% / 光环 85%。只跑一次。 */
    static void ensureDiscDefaults(Context c) {
        SharedPreferences p = get(c);
        if (p.getBoolean(K_DISCDEF, false)) return;
        if (!p.getBoolean("discdef1", false)) {
            // 没装过 v8.37 的机器：参数从没被冲过，一个都不碰，只打标记
            p.edit().putBoolean(K_DISCDEF, true).apply();
            return;
        }
        p.edit().putInt(K_COUNT, 1100)
                .putInt(K_RINGS, 17)
                .putInt(K_SIZE, 100)
                .putInt(K_WIDTH + STYLE_NEEDLE, 10)
                .putInt(K_TIGHT, 104)
                .putInt(K_RING, 85)
                .putBoolean(K_RINGFULL, true)
                .putBoolean(K_DISCDEF, true).apply();
    }

    /** 渲染器的趣味位：1 涟漪 / 2 摇晃 / 4 点头 / 8 蓄力爆裂 / 16 安静收拢 */
    static int funFlags(Context c) {
        int f = 0;
        if (funRipple(c)) f |= 1;
        if (funShake(c)) f |= 2;
        if (funBob(c)) f |= 4;
        if (funBlast(c)) f |= 8;
        if (funQuiet(c)) f |= 16;
        return f;
    }

    static boolean spin(Context c) { return get(c).getBoolean(K_SPIN, true); }
    static void setSpin(Context c, boolean v) { get(c).edit().putBoolean(K_SPIN, v).apply(); }

    static boolean lift(Context c) {
        return get(c).getBoolean(K_LIFT, false);
    }

    /** 帧率档位：0 省电 30 / 1 均衡 45 / 2 极致 60 */
    static int fpsMode(Context c) {
        SharedPreferences p = get(c);
        if (!p.getBoolean(K_FPSMIG, false)) {
            // 旧版只有「省电 15 / 正常 30」，15 太卡；升级后统一落到均衡 45，只推一次
            p.edit().putInt(K_FPS, 1).putBoolean(K_FPSMIG, true).apply();
            return 1;
        }
        int v = p.getInt(K_FPS, 1);
        return (v < 0 || v > 2) ? 1 : v;
    }

    static void setFpsMode(Context c, int v) {
        get(c).edit().putInt(K_FPS, v < 0 || v > 2 ? 1 : v).apply();
    }

    /** 公告版本：改一次公告就把这个数字 +1，铃铛上的未读点会自动重新亮起来。 */
    static final int NOTICE_VER = 98;   // 98：公告加了灵感来源署名

    static int noticeSeen(Context c) {
        return get(c).getInt(K_NOTICE, 0);
    }

    static void setNoticeSeen(Context c, int v) {
        get(c).edit().putInt(K_NOTICE, v).apply();
    }

    static int fps(Context c) {
        int m = fpsMode(c);
        return m == 0 ? 30 : (m == 2 ? 60 : 45);
    }

    /** 当前风格的柱粗滑杆位置，0..100。 */
    static int widthSlider(Context c) {
        int st = style(c);
        return get(c).getInt(K_WIDTH + st, st == STYLE_NEEDLE ? 10 : (st == STYLE_CHAMPAGNE ? 26 : 56));
    }

    static void setWidthSlider(Context c, int v) {
        get(c).edit().putInt(K_WIDTH + style(c), Math.max(0, Math.min(100, v))).apply();
    }

    /** 滑杆位置换算成真实柱体宽度（世界坐标下的整根宽度）。 */
    static float width(Context c, int slider, int style) {
        if (style == STYLE_CHAMPAGNE) {
            return 0.010f + slider * 0.000420f;  // 细柱，0.010 .. 0.052
        }
        if (style == STYLE_VOXEL || style == STYLE_BRONZE) {
            return 0.014f + slider * 0.000575f;  // 0.014 .. 0.072
        }
        return 0.0015f + slider * 0.000115f; // 0.0015 .. 0.013
    }

    static float width(Context c) {
        return width(c, widthSlider(c), style(c));
    }
}