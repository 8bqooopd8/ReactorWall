package com.az3.reactorwall;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * root 状态查询，两层：
 * ① findSu()：只查文件在不在，不执行任何进程 —— 毫秒级、绝不弹面具框，可以随便调；
 * ② probe()：真跑一次 su -c id，会触发面具授权框（没授权过时），必须放后台线程。
 */
final class RootCheck {

    /** 常见的 su 位子，各家 Magisk 版本不一样。 */
    static final String[] PATHS = {
            "su",                    // 先尝试默认的 PATH
            "/system/bin/su",
            "/system/xbin/su",
            "/debug_ramdisk/su",     // 新版 Magisk 常见路径
            "/product/bin/su",       // 新版 Magisk 常见路径
            "/system_ext/bin/su",
            "/sbin/su"
    };

    private RootCheck() {
    }

    /** 只查文件存在性，不执行。返回命中的路径，找不到返回 null。 */
    /**
     * 第一层：只看文件在不在，不执行任何进程。
     * 打开 App 时调它，毫秒级返回、绝不弹面具框——这是「检查 root」和「申请 root」的分界线。
     */
    static String findSu() {
        for (String p : PATHS) {
            if (p.indexOf('/') < 0) {
                continue;                       // "su" 靠 PATH 解析，文件判断不了
            }
            try {
                if (new File(p).exists()) {
                    return p;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 探测结果。 */
    static final class Result {
        final boolean granted;
        final String path;
        final String text;

        Result(boolean granted, String path, String text) {
            this.granted = granted;
            this.path = path;
            this.text = text;
        }
    }

    /** 真跑一次 su -c id，阻塞最多 25 秒（等用户在面具里点允许/拒绝）。调用方必须在后台线程。 */
    /**
     * 第二层：真跑一次 su -c id，会触发面具授权框（没授权过时），必须放后台线程。
     * 读输出用独立读线程 + 主线程轮询 exitValue（最多 25 秒），
     * 不能像早期版本那样两路 readLine 互等——那会表现为「su 明明有权限却一直没响应」。
     */
    static Result probe() {
        Process process = null;
        String used = null;
        for (String path : PATHS) {
            try {
                process = new ProcessBuilder(path, "-c", "id").redirectErrorStream(true).start();
                used = path;
                break;                          // 成功启动，跳出循环
            } catch (Exception e) {
                // 当前路径失败，继续尝试下一个
            }
        }
        if (process == null) {
            return new Result(false, null, "5 条 su 路径都启动不了（这台机器没有 su / 没装面具）");
        }

        final Process fp = process;
        final StringBuffer sb = new StringBuffer();
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                BufferedReader r = null;
                try {
                    r = new BufferedReader(new InputStreamReader(fp.getInputStream()));
                    String l;
                    while ((l = r.readLine()) != null) {
                        sb.append(l).append('\n');
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (r != null) {
                        try {
                            r.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
        reader.setDaemon(true);
        reader.start();

        boolean finished = false;
        for (int i = 0; i < 250; i++) {
            try {
                process.exitValue();
                finished = true;
                break;
            } catch (IllegalThreadStateException still) {
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException ignored) {
                }
            }
        }
        if (!finished) {
            try {
                process.destroy();
            } catch (Throwable ignored) {
            }
        }
        try {
            reader.join(600L);
        } catch (InterruptedException ignored) {
        }

        String out = sb.toString().trim();
        if (out.contains("uid=0")) {
            return new Result(true, used, "已拥有 root 权限（" + used + " → uid=0）");
        }
        if (!finished) {
            return new Result(false, used, "su 起来了（" + used + "）但 25 秒没回话 → 授权框没点，或被设成拒绝");
        }
        if (out.length() == 0) {
            return new Result(false, used, "su 退出且零输出（" + used + "）→ 去面具「超级用户」把本应用改成允许");
        }
        return new Result(false, used, "su 返回：" + out.replace('\n', ' ') + "（" + used + "）");
    }

    /** 跑一段 su 脚本，返回合并后的输出（最多等 timeoutMs）。调用方必须在后台线程。 */
    static String sh(String script, long timeoutMs) {
        Process process = null;
        for (String path : PATHS) {
            try {
                process = new ProcessBuilder(path, "-c", script).redirectErrorStream(true).start();
                break;
            } catch (Exception e) {
            }
        }
        if (process == null) {
            return "NO_SU";
        }
        final Process fp = process;
        final StringBuffer sb = new StringBuffer();
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                BufferedReader r = null;
                try {
                    r = new BufferedReader(new InputStreamReader(fp.getInputStream()));
                    String l;
                    while ((l = r.readLine()) != null) {
                        sb.append(l).append('\n');
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (r != null) {
                        try {
                            r.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
        reader.setDaemon(true);
        reader.start();

        long step = 100L;
        long waited = 0L;
        boolean finished = false;
        while (waited < timeoutMs) {
            try {
                process.exitValue();
                finished = true;
                break;
            } catch (IllegalThreadStateException still) {
                try {
                    Thread.sleep(step);
                } catch (InterruptedException ignored) {
                }
                waited += step;
            }
        }
        if (!finished) {
            try {
                process.destroy();
            } catch (Throwable ignored) {
            }
        }
        try {
            reader.join(800L);
        } catch (InterruptedException ignored) {
        }
        return sb.toString().trim();
    }

    /**
     * 用 root 把本应用写成 Magisk 模块（priv-app + 白名单），重启后整机混音即可用。
     * 不依赖用户手动刷 zip —— 有 root 就能一步到位。
     */
    /**
     * 用 root 把本应用写成 Magisk 模块（priv-app + 白名单 xml），重启即生效。
     * 文件先落在 cacheDir，再用 su 的 cp 搬进 /data/adb/modules/reactorwall_priv，
     * 避免在 shell 里做 XML 转义；写入前会清掉 disable/remove 标记，避免模块被禁用状态继承。
     * 注意：这里只做「写文件」，真正的挂载发生在下次开机，所以必须重启。
     */
    /**
     * 撤销系统应用身份：只删 Magisk 模块目录，不动 /data 里正常安装的那份。
     *
     * <pre>
     *   /data/adb/modules/reactorwall_priv        已启用的模块
     *   /data/adb/modules_update/reactorwall_priv 上次开机前写入、尚未生效的更新
     * </pre>
     * 返回字符串里带 RW_UNPRIV_OK / RW_UNPRIV_NONE，调用方据此分辨"删掉了"和"本来就没有"。
     * 注意：这里只删文件，真正的卸载发生在下次开机（Magisk 不再挂载）。
     */
    static String removePrivApp() {
        try {
            String script = "M=/data/adb/modules/reactorwall_priv; "
                    + "U=/data/adb/modules_update/reactorwall_priv; "
                    + "R=0; "
                    + "[ -d $M ] && rm -rf $M && R=1; "
                    + "[ -d $U ] && rm -rf $U && R=1; "
                    + "if [ $R -eq 1 ]; then echo RW_UNPRIV_OK; else echo RW_UNPRIV_NONE; fi";
            String out = sh(script, 30000L);
            if (out.contains("RW_UNPRIV_OK")) {
                return "已删除 /data/adb/modules/reactorwall_priv，重启后恢复成普通应用";
            }
            if (out.contains("RW_UNPRIV_NONE")) {
                return "没找到模块目录：当前可能已经是普通应用，或模块名被改过";
            }
            return "删除失败：" + (out.length() == 0 ? "su 没返回内容" : out.replace('\n', ' '));
        } catch (Throwable t) {
            return "删除异常：" + t.getClass().getSimpleName() + " " + t.getMessage();
        }
    }

    static String installAsPrivApp(android.content.Context c, String apkPath, String vn, int vc) {
        try {
            java.io.File dir = new java.io.File(c.getCacheDir(), "privmod");
            if (!dir.exists() && !dir.mkdirs()) {
                return "写不了缓存目录";
            }
            java.io.File prop = new java.io.File(dir, "module.prop");
            java.io.File xml = new java.io.File(dir, "privapp-permissions-reactorwall.xml");
            writeText(prop, "id=reactorwall_priv\n"
                    + "name=ReactorWall 整机混音\n"
                    + "version=v" + vn + "\n"
                    + "versionCode=" + vc + "\n"
                    + "author=ReactorWall\n"
                    + "description=把堆顶频谱装进 /system/priv-app 并授予 CAPTURE_AUDIO_OUTPUT\n");
            writeText(xml, "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<permissions>\n"
                    + "    <privapp-permissions package=\"com.az3.reactorwall\">\n"
                    + "        <permission name=\"android.permission.CAPTURE_AUDIO_OUTPUT\"/>\n"
                    + "    </privapp-permissions>\n"
                    + "</permissions>\n");

            String script = "M=/data/adb/modules/reactorwall_priv; "
                    + "mkdir -p $M/system/etc/permissions $M/system/priv-app/ReactorWall && "
                    + "cp '" + prop.getAbsolutePath() + "' $M/module.prop && "
                    + "cp '" + xml.getAbsolutePath() + "' $M/system/etc/permissions/privapp-permissions-reactorwall.xml && "
                    + "cp '" + apkPath + "' $M/system/priv-app/ReactorWall/ReactorWall.apk && "
                    + "chmod 644 $M/module.prop $M/system/etc/permissions/privapp-permissions-reactorwall.xml "
                    + "$M/system/priv-app/ReactorWall/ReactorWall.apk && "
                    + "rm -f $M/disable $M/remove && "
                    + "echo RW_PRIV_OK";

            String out = sh(script, 60000L);
            if (out.contains("RW_PRIV_OK")) {
                return "已写入 /data/adb/modules/reactorwall_priv，重启后生效";
            }
            return "写入失败：" + (out.length() == 0 ? "su 没返回内容" : out.replace('\n', ' '));
        } catch (Throwable t) {
            return "写入异常：" + t.getClass().getSimpleName() + " " + t.getMessage();
        }
    }

    private static void writeText(java.io.File f, String text) throws java.io.IOException {
        java.io.FileOutputStream o = new java.io.FileOutputStream(f, false);
        try {
            o.write(text.getBytes("UTF-8"));
        } finally {
            try {
                o.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
