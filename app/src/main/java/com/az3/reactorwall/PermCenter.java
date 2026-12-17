package com.az3.reactorwall;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.PackageManager;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 权限与身份的唯一查询入口。
 *
 * <p>为什么单开一个类：
 * <ul>
 *   <li>界面每 500ms 刷一次七行状态，原先每一轮都要 stat 8 条 su 路径、查 sourceDir、
 *       反射 AppOps、再走一次 binder 拉包列表——这些在 UI 线程上全是白烧；</li>
 *   <li>同一份判定被 ④ 区、状态卡、② 区通道、权限合集四处各抄一遍，
 *       改一处忘一处就会自相矛盾（历史上出过「状态说已装、按钮说没装」）。</li>
 * </ul>
 *
 * <p>做法：所有判定收在这里 + 1.5 秒 TTL 缓存。权限变化只可能由用户操作触发，
 * 所以装/卸模块、onResume 时调 {@link #invalidate()} 立刻失效，其余时间直接读缓存。
 */
final class PermCenter {

    private static final long TTL_MS = 1500L;
    private static final String PERM_CAPTURE = "android.permission.CAPTURE_AUDIO_OUTPUT";

    /** MIUI / HyperOS 的自启动是私有 appop，编号固定 10046。 */
    private static final int OP_AUTO_START = 10046;

    private static long rootAt = -1L;
    private static boolean rootHit;

    private static long privAt = -1L;
    private static boolean privHit;

    private static long autoAt = -1L;
    private static int autoMode = -1;

    private PermCenter() {
    }

    /** 装/卸模块、从系统设置返回时调用：丢掉全部缓存，下一次查询重新算。 */
    static synchronized void invalidate() {
        rootAt = -1L;
        privAt = -1L;
        autoAt = -1L;
    }

    /** 有没有 root：只查 su 文件在不在（不执行、不弹面具框）。 */
    static synchronized boolean hasRoot(Context c) {
        long now = System.currentTimeMillis();
        if (rootAt >= 0 && now - rootAt < TTL_MS) {
            return rootHit;
        }
        rootHit = RootCheck.findSu() != null;
        rootAt = now;
        return rootHit;
    }

    /**
     * 自己是不是系统应用（priv-app）。
     *
     * <p>两条判据都要：模块装法下文件就在 /system/priv-app；但系统应用被"更新"过之后
     * sourceDir 会指向 /data/app，只看目录会误判成普通应用，所以补一条文件存在性判断。
     */
    static synchronized boolean isPrivApp(Context c) {
        long now = System.currentTimeMillis();
        if (privAt >= 0 && now - privAt < TTL_MS) {
            return privHit;
        }
        boolean hit = false;
        try {
            hit = new java.io.File("/system/priv-app/ReactorWall/ReactorWall.apk").exists();
        } catch (Throwable ignored) {
        }
        if (!hit) {
            try {
                String dir = c.getPackageManager()
                        .getApplicationInfo(c.getPackageName(), 0).sourceDir;
                hit = dir != null && dir.startsWith("/system/priv-app");
            } catch (Throwable ignored) {
            }
        }
        privHit = hit;
        privAt = now;
        return hit;
    }

    /** 整机混音那条特权权限拿到没有（只有 priv-app + 白名单才会是 granted）。 */
    static boolean hasPrivilegedCapture(Context c) {
        try {
            return c.checkSelfPermission(PERM_CAPTURE) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 运行时权限：麦克风。 */
    static boolean hasMic(Context c) {
        try {
            return c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 运行时权限：通知（13 以下视为无需）。 */
    static boolean hasNotification(Context c) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 33) {
                return true;
            }
            return c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 自启动状态：0 已允许 / 1 已禁止 / -1 查不到。
     *
     * <p>关键在"查不到"这三个字：HyperOS 对<b>从未记录过</b>的 appop 会默认返回
     * MODE_ALLOWED，直接采信就会画出假绿勾（v8.9 踩过）。所以先用
     * {@code getPackagesForOps} 确认系统真的记过本包，记过才相信返回值。
     */
    static synchronized int autostart(Context c) {
        long now = System.currentTimeMillis();
        if (autoAt >= 0 && now - autoAt < TTL_MS) {
            return autoMode;
        }
        autoMode = probeAutostart(c);
        autoAt = now;
        return autoMode;
    }

    private static int probeAutostart(Context c) {
        try {
            String m = (android.os.Build.MANUFACTURER + " " + android.os.Build.BRAND)
                    .toLowerCase();
            if (!m.contains("xiaomi") && !m.contains("redmi") && !m.contains("poco")) {
                return -1;                       // 别的系统没这个开关，别装懂
            }
            AppOpsManager am = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (am == null) {
                return -1;
            }
            Method check = am.getClass()
                    .getMethod("checkOpNoThrow", int.class, int.class, String.class);
            Object r = check.invoke(am, OP_AUTO_START, android.os.Process.myUid(),
                    c.getPackageName());
            if (!(r instanceof Integer)) {
                return -1;
            }
            int mode = ((Integer) r).intValue();
            if (mode != 0 && mode != 1) {
                return -1;
            }
            return opRecorded(am, c.getPackageName()) ? mode : -1;
        } catch (Throwable t) {
            return -1;                           // 反射被拦或版本变了，当查不到
        }
    }

    /** 系统里是否真的存在本包的自启动记录。查不到就返回 false，宁可显示"待确认"。 */
    private static boolean opRecorded(AppOpsManager am, String pkg) {
        try {
            Method g = AppOpsManager.class.getMethod("getPackagesForOps", int[].class);
            Object list = g.invoke(am, new Object[]{new int[]{OP_AUTO_START}});
            if (!(list instanceof List)) {
                return false;
            }
            for (Object item : (List<?>) list) {
                if (item == null) {
                    continue;
                }
                try {
                    Object name = item.getClass().getMethod("getPackageName").invoke(item);
                    if (pkg.equals(name)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
