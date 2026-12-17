package com.az3.reactorwall;

import android.app.Activity;
import android.app.Dialog;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Locale;

/** 控制台：所有开关、授权与滑杆都在这一页。 */
/**
 * 控制台：单 Activity + 手写 LinearLayout，没有 RecyclerView、没有资源布局文件。
 *
 * <p>为什么这么写：这个 App 只有一个页面、十来个开关，用 XML 布局 + 适配器反而更难维护；
 * 全部在 {@link #buildUi()} 里顺序拼出来，改顺序就是改代码顺序，一眼能看懂。</p>
 *
 * <p>页面分区（与界面上的 ①②③④⑤ 一一对应）：</p>
 * <pre>
 *   ① 先看效果  预览卡片 + 风格/视角选择 + 六根滑杆
 *   ② 音频      四条通道 + 灵敏度 + 外放/音乐列表
 *   ③ 设为壁纸  唤起系统壁纸选择器
 *   ④ root      检查/申请/装成系统应用 + 自检弹窗
 *   ⑤ 趣味合集  涟漪 / 摇晃 / 点头 / 蓄力爆裂 / 安静收拢 / 跟随旋转 / 帧率
 * </pre>
 *
 * <p>线程约定：UI 线程只做界面，root 探测、装模块、切通道全部丢到后台线程，
 * 回主线程只做 setText/toast；{@link #tick()} 每 700ms 刷一次状态行。</p>
 */
public class MainActivity extends Activity {

    /** 权限用途说明：文案与清单里的权限一一对应，审核时可直接引用这一段。 */
    private static final String PERM_PURPOSE =
            "\n\n· 麦克风（RECORD_AUDIO）\n"
            + "  用途：采集手机所处环境的声音强弱，驱动桌面柱阵的高低。\n"
            + "  处理方式：只在内存里算出 8 个频段的能量值，音频不做录制、不写文件、不上传。\n"
            + "  关闭方式：不授权也能用「本地音乐」通道，壁纸照常跳动。\n"
            + "\n· 通知（POST_NOTIFICATIONS）\n"
            + "  用途：采集运行时显示一条常驻通知，这是 Android 对后台采集的强制要求；\n"
            + "  关掉通知会让系统降级甚至杀掉采集，壁纸就不动了。\n"
            + "\n· 电池优化白名单（REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）\n"
            + "  用途：不把自己加进白名单，系统会在息屏后限制后台采集。\n"
            + "  说明：只申请跳转到系统设置页，不申请静默修改。\n"
            + "\n· 开机广播（RECEIVE_BOOT_COMPLETED）\n"
            + "  用途：开机后恢复上次选择的音频通道。\n"
            + "\n· 网络与存储\n"
            + "  本应用不声明 INTERNET 权限，也不申请任何存储权限；\n"
            + "  本地音乐通过系统文件选择器（SAF）读取，只拿到你选中的那一个文件。";

    private static final int REQ_PERM = 1003;
    private static final int REQ_PROJECTION = 1001;
    private static final int REQ_PICK = 1004;
    private static final int REQ_SAVE_ZIP = 1006;   // 导出模块 zip 时的保存位置
    /** 模块状态行：装没装、版本对不对、白名单在不在，一眼看全。 */
    private TextView moduleState;
    private static final int REQ_PICK_ADD = 1005;
    private static final int REQ_BG = 1007;

    // —— 冷蓝玻璃配色（v7.2 统一，取自用户给的参考图：深蓝黑 + 淡蓝描边 + 冷白字）——
    private static final int C_BG = 0xFF050B13;
    private static final int C_CARD = 0xFF0A1622;
    private static final int C_CARD_LINE = 0xFF22425A;
    private static final int C_GLASS_TOP = 0xFF0C1D2E;
    private static final int C_GLASS_BOT = 0xFF061019;
    private static final int C_GLASS_TOP_ON = 0xFF123048;
    private static final int C_GLASS_BOT_ON = 0xFF081420;
    private static final int C_LINE = 0xFF23445C;
    private static final int C_LINE_ON = 0xFF8FD9F5;
    private static final int C_ON_TEXT = 0xFFF2FBFF;
    private static final int C_TITLE = 0xFFFFFFFF;
    private static final int C_SUB = 0xFF6E8CA3;
    private static final int C_SECTION = 0xFF8FD9F5;
    private static final int C_TEXT = 0xFFC6D9E6;
    private static final int C_HINT = 0xFF5B7386;
    private static final int C_ACCENT = 0xFF8FD9F5;
    private static final int C_OK = 0xFF5ED98A;
    private static final int C_WARN = 0xFFFFB13D;
    private static final int C_BAD = 0xFFFF8A65;
    private static final int C_DIV = 0xFF1B3245;   // 弹窗里那条 1px 分隔线

    private TextView status;
    private ScrollView scroll;      // 记住它，重建界面时用来还原滚动位置

    // 就地刷新用的引用：改风格/视角/方向不再重建整页，直接改这几个控件的状态
    private Button[] styleBtns = new Button[4];
    private Button[] viewBtns = new Button[6];
    private RiseCardView[] riseCards = new RiseCardView[2];
    private TextView styleTipView;
    private LinearLayout freeBox;       // 自由视角的三根滑杆，靠 visibility 显隐
    private TextView widthCap;
    private SeekBar widthBar;
    private TextView modeState;
    private TextView rootState;
    private TextView authState;
    private TextView wpState;
    private TextView localName;
    private TextView localOutToggle;

    private boolean pendingWp = false;
    private boolean pendingAuto = false;      // 「一键申请」进行中：运行时权限回来后再续录屏
    private final TextView[] permState = new TextView[7];
    private static final String K_PERM_DONE = "permdone";
    private volatile boolean checkingRoot = false;

    private final Handler ui = new Handler(Looper.getMainLooper());

    /**
     * 文本没变就不 setText：TextView.setText 会触发 requestLayout + invalidate，
     * 这七行状态每 500ms 刷一次，电平数字虽然一直变，但"未在采集"这种状态没必要重排。
     */
    private static void setTextIfChanged(TextView t, CharSequence s) {
        if (t == null || s == null) {
            return;
        }
        if (!s.toString().contentEquals(t.getText())) {
            t.setText(s);
        }
    }

    /**
     * 700ms 心跳：只刷状态文字（通道、授权、壁纸是否在跑），不碰布局；
     * 自己 re-post 自己，isFinishing/窗口不可见时停。
     */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) {
                return;                       // 已销毁就别再刷，也别再 postDelayed
            }
            if (status != null) {
                final String text;
                final int color;
                if (!AudioHub.active) {
                    text = "未在采集  ·  " + AudioHub.status;
                    color = C_WARN;
                } else if (AudioHub.isStale()) {
                    text = "采集中  ·  当前静音  ·  " + AudioHub.status;
                    color = C_WARN;
                } else {
                    text = String.format(Locale.US, "采集中  ·  电平 %.0f%%  ·  %s",
                            AudioHub.level * 100f, AudioHub.status);
                    color = C_OK;
                }
                setTextIfChanged(status, text);
                if (status.getCurrentTextColor() != color) {
                    status.setTextColor(color);
                }
            }
            setTextIfChanged(authState, authLine());
            updatePermStates();
            updateModuleState();
            ui.postDelayed(this, 500L);
        }
    };

    /** 三种授权一句话汇总，红黄只看有没有问题。 */
    private String authLine() {
        if (!BuildFlags.ENABLE_SYSTEM_AUDIO) {
            String mic0 = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == 0
                    ? "麦克风 ✓" : "麦克风 —";
            return "授权：" + mic0;
        }
        String priv = hasPrivilegedCapture() ? "整机混音 ✓" : (isPrivApp() ? "整机混音 ✗(白名单)" : "整机混音 —");
        String proj = AudioCaptureService.projectionData != null ? "录屏 ✓" : "录屏 —";
        String mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == 0 ? "麦克风 ✓" : "麦克风 —";
        return "授权：" + priv + "　" + proj + "　" + mic;
    }

    @Override
    /**
     * 入口：读设置 → 建界面 → 800ms 后兜底检查（首次安装若壁纸已在跑但采集没起，这里补一次）。
     * 用 postDelayed 而不是立刻调，是因为刚装完 WallpaperManager 还没绑定，太早查一定是 false。
     */
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 商店版没有系统音频通道：历史设置里的 0(整机混音)/2(录屏) 归一到 1(麦克风)，
        // 否则采集服务会反复去要一个清单里已不存在的权限。
        if (!BuildFlags.ENABLE_SYSTEM_AUDIO) {
            int src0 = Prefs.src(this);
            if (src0 == 0 || src0 == 2) {
                Prefs.setSrc(this, 1);
            }
        }
        Prefs.ensureFunDefaults(this);   // 先定调趣味默认，再建面板，保证开关显示与实跑一致
        Prefs.ensureDiscDefaults(this);  // 圆盘七项定调：柱数/圈层/占屏/柱粗/紧凑度/光环亮度/光环模式
        scroll = buildUi();
        setContentView(scroll);
        if (!Prefs.get(this).getBoolean(K_PERM_DONE, false)) {
            // 第一次打开：等界面画出来再一次性把权限问完，避免对话框盖在没画完的页面上
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) {
                        requestAllPermissions();
                    }
                }
            }, 600L);
            Prefs.get(this).edit().putBoolean(K_PERM_DONE, true).apply();
        } else {
            requestNeededPermissions();
        }
        if (!hasPrivilegedCapture()) {     // 特权已经生效就不用再问 su，省得每次开 App 弹一次授权
            refreshRoot();
        }
        ui.post(tick);
        updateLocalRow();
        if (Prefs.src(this) == 3) {
            LocalEngine.start(this);
        }
        // 麦克风：权限已经给过就不再问，打开 App 自动开始（开机那次前台服务可能被系统拦下）
        if (Prefs.src(this) == 1
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == 0
                && !AudioHub.active) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing() && !AudioHub.active) {
                        startCapture();
                    }
                }
            }, 800L);
        }
        // 选了「录屏采集」但还没有令牌：开机后第一次打开就直接把系统那个共享框弹出来，省得再找按钮
        if (Prefs.src(this) == 2 && AudioCaptureService.projectionData == null) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) {
                        requestProjection();
                    }
                }
            }, 700L);
        }
    }
    /**
     * 刷新 ④ 区：su 在哪、是否已授权、是否已是特权应用。
     * 只读缓存结果 + {@link RootCheck#findSu()} 的文件检查，不在这里跑 su，保证进页面不弹框。
     */

    private void requestNeededPermissions() {
        ArrayList<String> need = new ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
            need.add(android.Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != 0) {
            need.add(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        }
    }

    /**
     * 一次性把能弹的权限全弹出来：麦克风 → 通知（13+）→ 录屏共享 → 电池优化白名单。
     *
     * <p>顺序是硬性的：运行时权限对话框回来之前不能接着弹下一个，否则后一个会被吞掉，
     * 所以用 {@link #pendingAuto} 做接力，在 onRequestPermissionsResult 里继续。</p>
     */
    private void requestAllPermissions() {
        pendingAuto = true;
        ArrayList<String> need = new ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
            need.add(android.Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != 0) {
            need.add(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        if (need.isEmpty()) {
            pendingAuto = false;
            askNextAfterRuntime();
        } else {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        }
    }

    /** 运行时权限那一步结束（全给或全拒）之后，继续问录屏和电池优化。 */
    private void askNextAfterRuntime() {
        updatePermStates();
        if (AudioCaptureService.projectionData == null) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) {
                        requestProjection();
                    }
                }
            }, 350L);
        } else {
            askBatteryWhitelist();
        }
    }

    /** 电池优化白名单：不进这个名单，前台服务在 HyperOS 上很容易被顺手杀掉。 */
    private void askBatteryWhitelist() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) {
                updatePermStates();
                return;
            }
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------------------------------------------------------- root

    /** 打开 App 时只做静态检查：找 su 文件，不执行、不弹框、毫秒级返回。 */
    private void refreshRoot() {
        if (rootState == null) {
            return;
        }
        if (hasPrivilegedCapture()) {
            rootState.setText("root：不需要（整机混音已由模块授权，运行时不碰 su）");
            rootState.setTextColor(C_OK);
            return;
        }
        String su = RootCheck.findSu();
        if (su == null) {
            rootState.setText("root：未发现 su（没装面具）· 点「检查 root 授权」再试");
            rootState.setTextColor(C_BAD);
        } else {
            rootState.setText("root：发现 su（" + su + "）· 是否已授权未知，点「检查 root 授权」确认");
            rootState.setTextColor(C_WARN);
        }
    }

    /** 真执行一次 su -c id：没授权过会弹面具框，结果用弹窗告诉你。 */
    private void checkRootNow() {
        if (checkingRoot) {
            Toast.makeText(this, "正在检查中，稍等…", Toast.LENGTH_SHORT).show();
            return;
        }
        checkingRoot = true;
        if (rootState != null) {
            rootState.setText("root：检查中…（没授权过会弹面具框，请在框里点「允许」）");
            rootState.setTextColor(C_SUB);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final RootCheck.Result r = RootCheck.probe();
                checkingRoot = false;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (rootState != null) {
                            rootState.setText("root：" + (r.granted ? "✓ " : "✗ ") + r.text);
                            rootState.setTextColor(r.granted ? C_OK : C_BAD);
                        }
                        showNote("root 授权检查", null,
                                r.text + "\n\n"
                                        + (r.granted
                                        ? "已拥有 root 权限。"
                                        : "没有 root 也不影响用：整机混音靠模块，或直接用麦克风/录屏通道。"),
                                "知道了", null, "再查一次", new Runnable() {
                                    @Override
                                    public void run() {
                                        checkRootNow();
                                    }
                                });
                    }
                });
            }
        }, "rw-root-check").start();
    }

    /** 用 root 一步写模块目录（priv-app + 白名单），省掉手动刷 zip。 */
    /**
     * 真正执行「装成系统应用」：把 APK 与白名单 xml 写到模块目录，成功后提示重启。
     * 中间态文案写得很具体（写到哪一步失败），因为这条链路一旦失败只能是 root 或 SELinux 问题。
     */
    /**
     * 撤销系统应用身份前的确认：把代价说清楚，避免删完重启发现整机混音没了还以为是 bug。
     * <ul>
     *   <li>删除后 <b>CAPTURE_AUDIO_OUTPUT 立即失效</b>，整机混音通道不可用；</li>
     *   <li>如果当前通道就选着整机混音，这里顺手切到麦克风，重启后一打开就能用；</li>
     *   <li>若当初只装了模块、没单独装 APK，重启后应用会消失（等于卸载）。</li>
     * </ul>
     */
    private void confirmRemovePriv() {
        showNote("改回普通应用？", "这一步会删 Magisk 模块，重启后生效",
                "会删掉 /data/adb/modules/reactorwall_priv，重启后：\n\n"
                        + "· 回到普通安装的 App，不再是系统应用\n"
                        + "· 整机混音（永久免授权抓声音）失效，只能改用麦克风或录屏\n"
                        + "· 如果你当初只装了模块、没单独装过 APK，应用会被一起删掉\n\n"
                        + "要现在就做吗？",
                "删掉模块", new Runnable() {
                    @Override
                    public void run() {
                        doRemovePriv();
                    }
                }, "取消", null);
    }

    /** 后台删模块，回主线程弹结果；成功且当前是整机混音通道时自动切麦克风。 */
    private void doRemovePriv() {
        Toast.makeText(this, "正在删除模块目录…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String r = RootCheck.removePrivApp();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        PermCenter.invalidate();
                        boolean ok = r.contains("重启");
                        if (ok && Prefs.src(MainActivity.this) == 0) {
                            Prefs.setSrc(MainActivity.this, 1);          // 整机混音没了，切到麦克风
                            restartCapture();
                        }
                        showNote("结果", null,
                                r + (ok
                                        ? "\n\n现在重启手机。重启后 ④ 区那行会回到「未装」，② 区通道已自动切到麦克风（若你原本用的是整机混音）。"
                                        : "\n\n常见原因：面具里把本应用的 su 权限收回了，或模块被别的工具锁住。"),
                                "知道了", null, null, null);
                        refreshRoot();
                    }
                });
            }
        }, "rw-priv-remove").start();
    }

    private void installPrivWithRoot() {
        showNote("用 root 装成系统应用", "写成 Magisk 模块，重启后整机混音可用",
                "把当前 APK 复制到 /data/adb/modules/reactorwall_priv/："
                        + "\n· system/priv-app/ReactorWall/ReactorWall.apk"
                        + "\n· system/etc/permissions/privapp-permissions-reactorwall.xml"
                        + "\n· module.prop"
                        + "\n\n写完重启一次，整机混音就能直接抓系统声音。不需要再手动刷 zip。"
                        + "\n\n注意：变成系统应用后，「自启动」那一项会变成「系统应用·默认放行」，"
                        + "在手机管家的自启动列表里也搜不到本应用——这是默认给过了，不是缺权限。",
                "开始写入", new Runnable() {
                    @Override
                    public void run() {
                        doInstallPriv();
                    }
                }, "取消", null);
    }

    private void doInstallPriv() {
        final String apk = getPackageCodePath();
        String vn = "?";
        int vc = 0;
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            vn = pi.versionName;
            vc = pi.versionCode;
        } catch (Throwable ignored) {
        }
        final String fvn = vn;
        final int fvc = vc;
        Toast.makeText(this, "正在写入 /data/adb/modules …", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String r = RootCheck.installAsPrivApp(MainActivity.this, apk, fvn, fvc);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        PermCenter.invalidate();
                        showNote("写入结果", null,
                                r + (r.contains("重启") ? "\n\n现在重启手机，回来打开 App 看 ④ 区那行应变成「不需要（已由模块授权）」。"
                                        : "\n\n常见原因：面具里把本应用设成了拒绝，或 su 授权只对当前会话有效。"),
                                "知道了", null, null, null);
                        refreshRoot();
                    }
                });
            }
        }, "rw-priv-install").start();
    }

    private boolean hasPrivilegedCapture() {
        return PermCenter.hasPrivilegedCapture(this);
    }

    private boolean isPrivApp() {
        return PermCenter.isPrivApp(this);
    }

    private void updateMode() {
        if (modeState == null) {
            return;
        }
        int src = Prefs.src(this);
        if (src == 1) {
            boolean mic = PermCenter.hasMic(this);
            modeState.setText("通道：麦克风（环境声 / 外放）· 授权：麦克风权限" + (mic ? "已授予" : "未授予"));
            modeState.setTextColor(mic ? C_OK : C_WARN);
            return;
        }
        if (src == 2) {
            modeState.setText("通道：录屏采集 · 授权：录屏令牌（每次重启失效，需重新授权）");
            modeState.setTextColor(C_SUB);
            return;
        }
        if (hasPrivilegedCapture()) {
            modeState.setText("通道：整机混音（REMOTE_SUBMIX）· 授权：系统特权权限，永久有效");
            modeState.setTextColor(C_OK);
        } else if (isPrivApp()) {
            modeState.setText("通道：整机混音 · 授权：模块已装但白名单没生效，重启试试");
            modeState.setTextColor(C_WARN);
        } else {
            modeState.setText("通道：录屏授权（AudioPlaybackCapture）· 重启后需重新授权");
            modeState.setTextColor(C_SUB);
        }
    }

    // ---------------------------------------------------------------- UI

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /**
     * 就地刷新风格选中态 + 风格说明 + 柱粗读数，<b>不重建页面</b>。
     *
     * <p>之前是调用 {@code recreate()} / {@code refreshUi()}：整页视图重新挂一遍，
     * 屏幕会闪一下（旧视图被摘掉到新视图绘制之间有一帧空窗）。现在只改这几个控件自己，
     * 没有 setContentView，所以点下去是"立刻变色"，不会有闪。</p>
     */
    private void paintStyle(boolean updateTip) {
        int cur = Prefs.style(this);
        for (int i = 0; i < styleBtns.length; i++) {
            Button b = styleBtns[i];
            if (b == null) continue;
            boolean on = i == cur;
            b.setTextColor(on ? C_ON_TEXT : C_TEXT);
            b.setBackground(glass(on, 12));
        }
        if (updateTip && styleTipView != null) {
            styleTipView.setText(styleTipText());
        }
        if (widthCap != null && widthBar != null) {
            widthCap.setText(String.format(Locale.US, "柱粗  %.4f",
                    Prefs.width(this, widthBar.getProgress(), cur)));
        }
    }

    /** 就地刷新视角选中态 + 自由视角滑杆的显隐。 */
    private void paintView() {
        int cur = Prefs.view(this);
        for (int i = 0; i < viewBtns.length; i++) {
            Button b = viewBtns[i];
            if (b == null) continue;
            boolean on = i == cur;
            b.setTextColor(on ? C_ON_TEXT : C_TEXT);
            b.setBackground(glass(on, 12));
        }
        if (freeBox != null) {
            freeBox.setVisibility(cur == 6 ? View.VISIBLE : View.GONE);
        }
    }

    /** 就地刷新两张方向卡的单选态。 */
    private void paintRise() {
        if (riseCards[0] == null || riseCards[1] == null) return;
        int cur = Prefs.rise(this);
        riseCards[0].setChecked(cur == 0);
        riseCards[1].setChecked(cur == 1);
    }

    /** 四种风格各一句说明，切风格时就地换文字。 */
    private String styleTipText() {
        switch (Prefs.style(this)) {
            case Prefs.STYLE_VOXEL:
                return "方块阶梯：柱粗越大方块越厚，紧凑度往上拉是往中心收拢。";
            case Prefs.STYLE_CHAMPAGNE:
                return "香槟金柱林：贴近地面平视，柱棱上带镜面反光，中心有一团暖光；柱粗调小更像柱林。";
            case Prefs.STYLE_BRONZE:
                return "古铜金穹顶：柱根压进暗部，只有柱顶一圈暖光，背景中心有更重的橙光。";
            default:
                return "针状穹顶：柱粗越小越像针，越大越像柱；紧凑度往上拉是往中心收拢，调小会散开。";
        }
    }

    /**
     * 原地重建界面并<b>保留滚动位置</b>。
     *
     * <p>改风格/视角/方向过去是调 {@code recreate()}，那是整页 Activity 重建：
     * ScrollView 的高度、位置全丢，所以每次点一下就被弹回最顶端——这就是用户看到的现象。
     * 现在改成：先记下 scrollY → 重新拼一遍视图 → setContentView → post 里滚动回原处。
     * post 是必须的，刚 setContentView 时子视图还没测量，直接 scrollTo 会被布局重置掉。</p>
     */
    private void refreshUi() {
        final int y = scroll == null ? 0 : scroll.getScrollY();
        scroll = buildUi();
        setContentView(scroll);
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.scrollTo(0, y);
            }
        });
    }

    /**
     * 手写整页：ScrollView + LinearLayout，严格按 ①②③④⑤ 顺序 addView。
     * 所有卡片走统一的 card()（面板 0xFF0C131A、描边 0xFF1F2E3A、圆角 16dp），保持一致观感。
     */
    private ScrollView buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        scroll.setFillViewport(true);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(30), dp(20), dp(40));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        // 全面屏 / 边到边时内容会顶到状态栏下面，这里把系统栏高度补成内边距；
        // 老式（非边到边）窗口拿到的是 0，等于没变，不会出现双倍留白。
        scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                root.setPadding(dp(20), dp(30) + ins.getSystemWindowInsetTop(),
                        dp(20), dp(40) + ins.getSystemWindowInsetBottom());
                return ins;
            }
        });

        // 标题 + 右上角铃铛（公告）。标题撑满，铃铛固定 40dp，点击开公告
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("堆顶频谱");
        title.setTextColor(C_TITLE);
        title.setTextSize(26);
        headRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        final BellView bell = new BellView();
        bell.setDot(Prefs.noticeSeen(this) < Prefs.NOTICE_VER);
        bell.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showNotice((BellView) v);
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(40), dp(40));
        headRow.addView(bell, blp);
        root.addView(headRow);

        TextView sub = new TextView(this);
        sub.setText("随手机内部播放的声音起伏的动态壁纸");
        sub.setTextColor(C_SUB);
        sub.setTextSize(12);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        root.addView(statusCard());

        // ⓪ 权限合集：一眼看清每一项给没给，没给的当场去给
        root.addView(section("⓪ 权限合集"));
        root.addView(primary("一键申请全部权限", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestAllPermissions();
            }
        }));
        if (BuildFlags.ENABLE_SYSTEM_AUDIO) {
            root.addView(hint(rootOk()
                    ? "点了会依次弹出：麦克风 → 通知 → 录屏共享 → 电池优化白名单。"
                      + "整机混音和 root 不是弹窗能给的，得装模块，下面那两行会告诉你缺什么。"
                    : "点了会依次弹出：麦克风 → 通知 → 录屏共享 → 电池优化白名单。"
                      + "这四项都不需要 root。没有 root 时整机混音那条路走不通，"
                      + "用麦克风或录屏一样能让壁纸跳。"));
        } else {
            root.addView(hint("点了会依次弹出：麦克风 → 通知 → 电池优化白名单。都不需要 root。"));
        }

        LinearLayout permBox = new LinearLayout(this);
        permBox.setOrientation(LinearLayout.VERTICAL);
        permBox.setPadding(0, dp(6), 0, 0);

        permRow(permBox, 0, "麦克风", "采集环境声，② 区选「麦克风」时要用", "去授权",
                new Runnable() {
                    @Override
                    public void run() {
                        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_PERM);
                    }
                });
        permRow(permBox, 1, "通知", "采集时的那条常驻通知，关掉容易被系统降级", "去授权",
                new Runnable() {
                    @Override
                    public void run() {
                        if (Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM);
                        } else {
                            openAppNotificationSettings();
                        }
                    }
                });
        // 商店版没有 CAPTURE_AUDIO_OUTPUT / MediaProjection，这两行会变成永远失败的按钮，整块不摆
        if (BuildFlags.ENABLE_SYSTEM_AUDIO) {
            permRow(permBox, 2, "录屏共享", "旁路监听系统播放的声音，可边放歌边跳（每次开机要重给）", "去授权",
                    new Runnable() {
                        @Override
                        public void run() {
                            requestProjection();
                        }
                    });
            final boolean rk = rootOk();
            permRow(permBox, 3, "整机混音（特权）",
                    rk ? "免授权抓全机音频，必须装进 priv-app 才生效"
                       : "需要 root 才能装进 priv-app；没有也能用，走麦克风或录屏",
                    rk ? "装模块" : "看说明",
                    new Runnable() {
                        @Override
                        public void run() {
                            if (rk) {
                                installPrivWithRoot();
                            } else {
                                showNoRootNote();
                            }
                        }
                    });
            permRow(permBox, 4, "root", "只在装/卸模块时用，日常运行不需要", "检查",
                    new Runnable() {
                        @Override
                        public void run() {
                            checkRootNow();
                        }
                    });
        }
        permRow(permBox, 5, "电池优化白名单", "不进白名单，前台服务会被系统顺手杀掉", "去设置",
                new Runnable() {
                    @Override
                    public void run() {
                        askBatteryWhitelist();
                    }
                });
        final boolean privNow = isPrivApp();
        permRow(permBox, 6,
                privNow ? "自启动（系统应用，默认放行）" : "自启动（手机管家手动开）",
                privNow ? "装成系统应用后不受自启动限制，列表里搜不到本应用是正常的"
                        : "在手机管家打开后回到本页会自动打勾；读不到就点一次「我已开启」记住", "说明",
                new Runnable() {
                    @Override
                    public void run() {
                        showAutostartFlow();
                    }
                });
        root.addView(permBox);

        // 权限用途说明：应用商店审核要求「权限声明」与「用途说明」能对上，
        // 所以这条不藏在折叠里，直接摆在权限区下面，点开是一段可截图提交的说明。
        root.addView(normal("为什么需要这些权限？", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showNote("权限用途说明", "本应用不联网、不读存储、不收集任何数据", PERM_PURPOSE
                        + (BuildFlags.ENABLE_SYSTEM_AUDIO ? "" : ""), "知道了", null, null, null);
            }
        }));

        permIdentity = new TextView(this);
        permIdentity.setTextSize(12);
        permIdentity.setTextColor(C_SUB);
        permIdentity.setPadding(0, dp(10), 0, 0);
        root.addView(permIdentity);

        updatePermStates();

        // ① 先看效果
        root.addView(section("① 先看效果"));
        root.addView(primary("预览动画（不用设壁纸）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, PreviewActivity.class));
            }
        }));

        // ② 音频
        root.addView(section("② 让壁纸听到声音"));

        Switch echoSw = new Switch(this);
        echoSw.setText("整机混音时尝试同时外放（实验，多数机型无效）");
        echoSw.setTextColor(C_TEXT);
        echoSw.setTextSize(13);
        echoSw.setPadding(0, dp(2), 0, dp(2));
        echoSw.setChecked(Prefs.echo(this));
        echoSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.setEcho(MainActivity.this, v);
                restartCapture();          // 重开通道让回声立即生效
                Toast.makeText(MainActivity.this,
                        v ? "已尝试开启外放：系统若仍把声音吸走，请改用「录屏采集」通道"
                          : "已关闭外放：整机混音抓声音时手机自身不出声",
                        Toast.LENGTH_SHORT).show();
            }
        });
        if (rootOk()) {
            root.addView(echoSw);   // 整机混音专用实验项，没 root 时不摆出来
        }
        if (BuildFlags.ENABLE_SYSTEM_AUDIO) {
            root.addView(hint("想「边外放边跳动」：把通道切到「录屏采集」。它是旁路监听，不抢扬声器，声音照常外放；"
                    + "代价是每次开机后要重新点一次屏幕共享授权。\n"
                    + "整机混音是永久免授权，但系统会把所有播放改路到虚拟声卡，扬声器就静音了——这是 Android 的机制，改不掉。"));
        }

        // 通道选择：整机混音 → 麦克风 → 录屏，三个并排
        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(2);
        srcRow.setLayoutParams(rlp);
        final String[] srcNames = {"整机混音", "麦克风", "录屏", "本地音乐"};
        // 商店版只留「麦克风 / 本地音乐」：src 取值（0/1/2/3）与按钮下标不再相等，
        // 所以另用 srcIds 做映射，按钮文案、点击、选中态都按 srcIds 走。
        final int[] srcIds = BuildFlags.ENABLE_SYSTEM_AUDIO
                ? new int[]{0, 1, 2, 3}
                : new int[]{1, 3};
        final TextView[] chips = new TextView[srcIds.length];
        for (int i = 0; i < srcIds.length; i++) {
            final int idx = srcIds[i];
            TextView t = new TextView(this);
            t.setText(srcNames[idx]);
            t.setTextSize(12);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(11), 0, dp(11));
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) {
                lp2.leftMargin = dp(8);
            }
            t.setLayoutParams(lp2);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx == 0 && !rootOk()) {
                        Prefs.setSrc(MainActivity.this, 1);
                        paintSrcChips(chips, srcIds, Prefs.src(MainActivity.this));
                        Toast.makeText(MainActivity.this,
                                "没有 root，整机混音装不进系统；已留在麦克风通道", Toast.LENGTH_LONG).show();
                        restartCapture();
                        return;
                    }
                    Prefs.setSrc(MainActivity.this, idx);
                    paintSrcChips(chips, srcIds, Prefs.src(MainActivity.this));
                    if (idx == 1 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
                        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_PERM);
                    }
                    if (idx == 3 && Prefs.localUri(MainActivity.this).length() == 0) {
                        pickMusic();            // 第一次切过来就把选文件框弹出来
                    } else {
                        restartCapture();
                    }
                    if (idx == 3) {
                        updateLocalRow();
                    }
                }
            });
            chips[i] = t;
            srcRow.addView(t);
        }
        root.addView(srcRow);
        paintSrcChips(chips, srcIds, Prefs.src(this));
        root.addView(hint(BuildFlags.ENABLE_SYSTEM_AUDIO
                ? "整机混音：装了 Magisk 模块才有，抓全机混音，免授权，但外放会被系统静音。\n"
                  + "麦克风：不用 root，抓手机外放和屋里的声音，说话也会跳；有回声/底噪正常。\n"
                  + "录屏采集：旁路监听，外放正常，每次重启要重新授权。\n"
                  + "本地音乐：选自己手机里的音频文件，静音也能让壁纸跳；可另开外放。"
                : "麦克风：抓手机外放和屋里的声音，说话也会跳；有回声/底噪正常。\n"
                  + "本地音乐：选自己手机里的音频文件，静音也能让壁纸跳；可另开外放。"));

        // 本地音乐：多选 / 追加 / 切歌 / 外放
        LinearLayout localRow = new LinearLayout(this);
        localRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.topMargin = dp(2);
        localRow.setLayoutParams(llp);
        localRow.addView(normal("选择音频（可多选）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickMusic();
            }
        }));
        root.addView(localRow);

        // 歌单编辑：追加 / 删除（删除会列出曲目让你勾，勾完点「删除所选」）
        LinearLayout editRow = new LinearLayout(this);
        editRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
        elp.topMargin = dp(2);
        editRow.setLayoutParams(elp);

        Button addMore = normal("追加…", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                appendMusic();
            }
        });
        addMore.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1f));
        editRow.addView(addMore);

        Button delBtn = normal("删除…", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deleteMusic();
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        dlp.leftMargin = dp(8);
        delBtn.setLayoutParams(dlp);
        editRow.addView(delBtn);
        root.addView(editRow);

        LinearLayout playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.topMargin = dp(2);
        playRow.setLayoutParams(plp);

        TextView prevB = new TextView(this);
        prevB.setText("◀ 上一首");
        prevB.setTextSize(12);
        prevB.setGravity(Gravity.CENTER);
        prevB.setTextColor(C_ACCENT);
        prevB.setPadding(0, dp(10), 0, dp(10));
        LinearLayout.LayoutParams lpPrev = new LinearLayout.LayoutParams(0, -2, 1f);
        prevB.setLayoutParams(lpPrev);
        prevB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LocalEngine.prev();
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateLocalRow();
                    }
                }, 500L);
            }
        });
        playRow.addView(prevB);

        TextView outToggle = new TextView(this);
        outToggle.setTextSize(12);
        outToggle.setGravity(Gravity.CENTER);
        outToggle.setPadding(0, dp(10), 0, dp(10));
        LinearLayout.LayoutParams lpOut = new LinearLayout.LayoutParams(0, -2, 1f);
        lpOut.leftMargin = dp(8);
        lpOut.rightMargin = dp(8);
        outToggle.setLayoutParams(lpOut);
        outToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setEchoLocal(MainActivity.this, !Prefs.echoLocal(MainActivity.this));
                updateLocalRow();
                restartCapture();
            }
        });
        playRow.addView(outToggle);

        TextView nextB = new TextView(this);
        nextB.setText("下一首 ▶");
        nextB.setTextSize(12);
        nextB.setGravity(Gravity.CENTER);
        nextB.setTextColor(C_ACCENT);
        nextB.setPadding(0, dp(10), 0, dp(10));
        nextB.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        nextB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LocalEngine.next();
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateLocalRow();
                    }
                }, 500L);
            }
        });
        playRow.addView(nextB);
        root.addView(playRow);

        localName = new TextView(this);
        localName.setTextSize(11);
        localName.setTextColor(C_HINT);
        localName.setPadding(0, dp(4), 0, 0);
        root.addView(localName);
        localOutToggle = outToggle;

        root.addView(micSensRow());
        root.addView(hint("低：只认 1 米内的说话、拍手，十米外的电视和空调底噪直接吃掉。\n"
                + "中（默认）：正常大小的说话和手机外放能带动，远处小声基本不动。\n"
                + "高：十米外的电视、隔壁的动静都能带动，代价是安静时会有轻微抖。"));

        root.addView(normal("授权内部音频（录屏）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestProjection();
            }
        }));
        final Button capBtn = normal("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (AudioHub.active) {
                    Prefs.setWantCapture(MainActivity.this, false);
                    Intent i = new Intent(MainActivity.this, AudioCaptureService.class);
                    i.setAction(AudioCaptureService.ACTION_STOP);
                    startService(i);
                } else {
                    startCapture();
                }
            }
        });
        capBtn.setText(AudioHub.active ? "停止采集" : "开始采集");
        root.addView(capBtn);

        Switch hideN = new Switch(this);
        hideN.setText("隐藏采集通知（尽量低调，系统仍会留一条）");
        hideN.setTextColor(C_TEXT);
        hideN.setTextSize(13);
        hideN.setPadding(0, dp(12), 0, dp(2));
        hideN.setChecked(Prefs.hideNoti(this));
        hideN.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.get(MainActivity.this).edit().putBoolean(Prefs.K_HIDE_NOTI, v).apply();
                if (AudioHub.active) {
                    restartCapture();       // 换渠道要重开前台服务才生效
                }
            }
        });
        root.addView(hideN);
        root.addView(hint("系统规定：只要在后台录音/录音频，就必须挂一条常驻通知，任何 App 都删不掉。\n"
                + "打开这个开关能做三件事：换到最低优先级的静音渠道（不响、不震、不冒头）、\n"
                + "正文只写「后台运行中」不写「正在读取手机内部声音」、\n"
                + "Android 13 起允许你直接把那条通知划掉（服务还在跑，下拉任务管理器里仍能看到）。\n"
                + "划掉之后如果系统把服务也收了，回到这里点一次「开始采集」即可。"));

        // ③ 设为壁纸
        root.addView(section("③ 设为壁纸"));
        wpState = new TextView(this);
        wpState.setTextSize(12);
        wpState.setTextColor(C_SUB);
        wpState.setText("当前壁纸：检测中…");
        wpState.setPadding(0, 0, 0, dp(6));
        root.addView(wpState);

        root.addView(primary("设为动态壁纸", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWallpaperPicker();
            }
        }));
        root.addView(normal("打开系统壁纸设置（手动选）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSystemWallpaperSettings();
            }
        }));
        root.addView(hint("打不开就手动走：系统设置 → 壁纸与个性化 → 动态壁纸 → 堆顶频谱"));

        // ④ root
        // 商店版没有 priv-app 通道，整块「装模块」入口不摆
        if (BuildFlags.ENABLE_SYSTEM_AUDIO) {
        root.addView(section("④ 整机混音（装模块才需要）"));

        moduleState = new TextView(this);
        moduleState.setTextSize(12);
        moduleState.setTextColor(C_SUB);
        moduleState.setPadding(0, dp(2), 0, dp(8));
        root.addView(moduleState);

        root.addView(normal("用 root 直接写入并安装（重启生效）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                installPrivWithRoot();
            }
        }));
        root.addView(normal("导出自带模块 zip（不 root 也能用）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportModuleZip();
            }
        }));
        root.addView(normal("查看白名单协议（给了什么权限）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPrivPermissionXml();
            }
        }));
        root.addView(normal("从系统应用改回普通应用（重启生效）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRemovePriv();
            }
        }));
        root.addView(normal("检查 root 授权（会弹面具框）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkRootNow();
            }
        }));
        root.addView(hint("为什么这里没有「拿到 root」的按钮：\n"
                + "整机混音要的是系统签名级权限 CAPTURE_AUDIO_OUTPUT，普通 App 就算拿到 su 也授不上。"
                + "唯一办法是把 App 装进 /system/priv-app 并写进 privapp-permissions 白名单——这一步只能在 Magisk 里刷模块完成，"
                + "装完重启，App 会自动切到整机混音。\n\n"
                + "想反悔：点上面第二个按钮「从系统应用改回普通应用」，删掉模块重启即可，"
                + "代价是整机混音失效（通道会自动切到麦克风）。"));
        }

        // 外观
        root.addView(section("外观"));

        // 背景与调色：两件事都在"外观"里，但一个是换底图、一个是换整体色相，各给入口
        LinearLayout lookRow = new LinearLayout(this);
        lookRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView bgBtn = normal("背景壁纸", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBackgroundSheet();
            }
        });
        lookRow.addView(bgBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView tintBtn = normal("调色", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTintSheet();
            }
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.leftMargin = dp(8);
        lookRow.addView(tintBtn, tlp);
        root.addView(lookRow);

        root.addView(slider("灵敏度", 8, 40, Math.round(Prefs.sens(this) * 10f),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putFloat(Prefs.K_SENS, p * 0.1f).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "灵敏度  %.1f", p * 0.1f);
                    }
                }));

        root.addView(label("布局"));
        root.addView(layoutSwitch());

        // ——— 风格是圆盘与网格共用的一段：它改的是柱体形态和光照，两套布局吃的是同一份参数，
        //     所以放在布局卡正下方，不挂 discBox / gridBox，选哪种布局都能看见并切换 ———
        root.addView(label("风格（圆盘 / 网格共用）"));
        root.addView(styleSwitch());
        styleTipView = hint(styleTipText());
        root.addView(styleTipView);

        // ——— 面板分家：圆盘那套设置全挂 discBox，网格那套挂 gridBox ———
        discBox = new LinearLayout(this);
        discBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(discBox);

        discBox.addView(label("视角"));
        discBox.addView(viewSwitch());
        discBox.addView(riseSwitch());

        discBox.addView(slider("柱数", 2, 50, Math.round(Prefs.count(this) / 100f),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_COUNT, p * 100).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "柱数  %d", p * 100);
                    }
                }));

        // 圈层数：影响"同心圈"的层数，不改变圆盘外径，只改变层次感
        discBox.addView(slider("圈层", 6, 40, Prefs.rings(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_RINGS, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "圈层  %d", p);
                    }
                }));

        // 占屏：直接缩放整个盘的外径（不是拉相机），所有视角一起变大变小
        discBox.addView(slider("占屏", 60, 160, Math.round(Prefs.size(this) * 100f),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_SIZE, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "占屏  %d%%", p);
                    }
                }));

        View wSlider = slider("柱粗", 0, 100, Prefs.widthSlider(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.setWidthSlider(MainActivity.this, p);
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        float w = Prefs.width(MainActivity.this, p, Prefs.style(MainActivity.this));
                        return String.format(Locale.US, "柱粗  %.4f", w);
                    }
                });

        discBox.addView(wSlider);
        widthCap = (TextView) ((LinearLayout) wSlider).getChildAt(0);
        widthBar = (SeekBar) ((LinearLayout) wSlider).getChildAt(1);

        discBox.addView(slider("紧凑度", 60, 140, Prefs.tight(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_TIGHT, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "紧凑度  %d%%", p);
                    }
                }));

        discBox.addView(slider("光环亮度", 0, 100, Prefs.ringPct(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_RING, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return p == 0 ? "光环亮度  关" : String.format(Locale.US, "光环亮度  %d%%", p);
                    }
                }));

        discBox.addView(hint("光环只跟鼓点走：每检测到一次重音就从圆心生一道钠黄光。"
                + "上面那条滑杆只调亮度，0 就是关掉。"));

        discBox.addView(ringModeRow(false));

        Switch lift = new Switch(this);
        lift.setText("全柱抬升（外圈也会动）");
        lift.setTextColor(C_TEXT);
        lift.setPadding(0, dp(12), 0, dp(4));
        lift.setChecked(Prefs.lift(this));
        lift.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.get(MainActivity.this).edit().putBoolean(Prefs.K_LIFT, v).apply();
            }
        });
        discBox.addView(lift);

        discBox.addView(hint("打开后 8 个频段从 40Hz–14kHz 收窄到 40Hz–5.2kHz，并按每段自己的峰值自动补增益，"
                + "最外圈也会被顶起来；代价是低频的强弱对比被压平一点，鼓点没那么砸。"));

        Switch spin = new Switch(this);
        spin.setText("跟随音乐旋转（整场绕中轴转）");
        spin.setTextColor(C_TEXT);
        spin.setPadding(0, dp(12), 0, dp(4));
        spin.setChecked(Prefs.spin(this));
        spin.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.setSpin(MainActivity.this, v);
            }
        });
        discBox.addView(spin);

        discBox.addView(hint("柱子整体绕着中间缓慢转圈，转得有多快取决于当前音乐的能量：鼓点一起来加速，安静时几乎停住；"
                + "关掉后会自动转回正面。柱子高光跟着一起转，不会出现“亮光卡住不动”的假旋转。"));

        gridBox = new LinearLayout(this);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(gridBox);

        gridBox.addView(label("网格方阵"));

        // 视角：三档机位
        TextView gvLabel = label("视角");
        gvLabel.setPadding(0, dp(10), 0, dp(6));
        gridBox.addView(gvLabel);
        gridBox.addView(gridViewRow());

        // 分布：由内向外（旧）/ 由外向内 / 尖刺 / 纯尖刺（地面全平，只抬刺）
        TextView distL = label("分布");
        distL.setPadding(0, dp(14), 0, dp(4));
        gridBox.addView(distL);
        gridBox.addView(gridDistRow());
        gridBox.addView(hint("由内向外 / 由外向内：中心与四角谁吃低频谁吃高频，反过来就是外圈先动。\n"
                + "尖刺：方阵会跟着歌轻轻起伏（压到 60%），随机位置不停往外弹出尖刺、周围带一圈矮的跟着，"
                + "旧的约 2 秒缩回，最多同时 100 根。只要有声音就一直在弹，声音越响弹得越密（频率见下面那条）。\n"
                + "纯尖刺：地面彻底平死，除了刺本身，其他方块一格都不升降 —— 只看刺连着弹，不看整片墙呼吸。\n"
                + "尖刺档的光环也跟着变：每根刺抬一次就从它脚下发一道环，最多同时 8 道各自往外扩，互不吞并。\n"
                + "整机混音 / 麦克风 / 录屏 / 本地音乐四种音源都能用：判据是「比你平常的音量亮了一截」，"
                + "不认绝对音量，所以麦克风小声唱、本地音乐大声放都会冒。"));

        // 尖刺频率：每秒最多冒几根，只对「尖刺 / 纯尖刺」两档有效
        gridBox.addView(slider("尖刺频率", 2, 100, Prefs.gridSpikeRate(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_SPIKE_RATE, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "尖刺频率  %d 根/秒", p);
                    }
                }));
        gridBox.addView(funSwitch("尖刺只在屏幕内生成（落点往中间收，别撒到看不见的地方）",
                Prefs.K_G_SPIKE_NEAR, Prefs.gridSpikeNear(this)));
        gridBox.addView(hint("铺满后方阵要铺出去十几米，随机撒点会有大半落在画面外、白弹了。"
                + "打开这条，落点收在中间那一片，并且越靠中间概率越高，刺就都弹在你眼里。"));

        gridBox.addView(hint("这条只管「尖刺」「纯尖刺」两档：每秒最多冒这么多根，声音越大间隔再压短一点。"
                + "「由内向外 / 由外向内」和圆盘都不受影响。"));

        // 颜色：跟圆盘共用同一套调色面板（色相 / 饱和度 / 单色或双色渐变）
        TextView colorBtn = normal("颜色", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTintSheet();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(10);
        gridBox.addView(colorBtn, clp);

        // 柱数：网格的格子总量，和圆盘那条各存各的键
        gridBox.addView(slider("柱数", 5, 50, Math.round(Prefs.gridCount(this) / 100f),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_COUNT, p * 100).apply();
                        quitGridFill();   // 手动改数量就自动退出铺满（铺满时数量是自动算的）
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        // 铺满开着的时候柱数是自动的（按格子大小反算），滑杆上的数字没意义
                        if (Prefs.fillGrid(MainActivity.this)) {
                            return "柱数  自动";
                        }
                        return String.format(Locale.US, "柱数  %d", p * 100);
                    }
                }));

        // 行数：网格的「圈层」类比项，0 表示按屏幕比例自动推
        gridBox.addView(slider("行数", 0, 60, Prefs.gridRows(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_ROWS, p).apply();
                        quitGridFill();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return p == 0 ? "行数  自动" : String.format(Locale.US, "行数  %d 行", p);
                    }
                }));

        gridBox.addView(slider("占屏", 60, 160, Prefs.gridSizePct(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_SIZE, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return String.format(Locale.US, "占屏  %d%%", p);
                    }
                }));

        // 柱粗：普通档和铺满档各存一份数值（铺满档实际粗细 = 滑杆值 × 2.4），
        // 切换铺满开关时这条滑杆自己跳到对应那份，关掉铺满就回到你原来设的那个数
        gridBox.addView(widthSlider());

        // 形状：方块之间的缝隙，100% 是严丝合缝
        TextView shapeL = label("形状");
        shapeL.setPadding(0, dp(14), 0, dp(2));
        gridBox.addView(shapeL);
        gridBox.addView(slider("形状", 60, 100, Prefs.gridGap(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_GAP, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return p >= 100 ? "严丝合缝" : String.format(Locale.US, "留缝  %d%%", 100 - p);
                    }
                }));

        gridBox.addView(slider("光环亮度", 0, 100, Prefs.gridRingPct(this),
                new IntSetter() {
                    @Override
                    public void set(int p) {
                        Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_RING, p).apply();
                    }
                },
                new IntLabel() {
                    @Override
                    public String label(int p) {
                        return p == 0 ? "光环亮度  关" : String.format(Locale.US, "光环亮度  %d%%", p);
                    }
                }));

        gFillSw = funSwitch("铺满全屏（方阵一直铺到看不到头，不露壁纸）", Prefs.K_G_FILL,
                Prefs.fillGrid(this), new Runnable() {
                    @Override
                    public void run() {
                        syncGridWidthBar();
                    }
                });
        gridBox.addView(gFillSw);
        gridBox.addView(hint("打开后：柱数变成自动（近处格子按你手调的密度铺，越远格子自动放大，"
                + "所以一路铺到视野尽头也不会变大方块，实际约 17000 格），"
                + "缝隙还是按上面的「形状」留，方块照样一格一格看得清；最远一段加一层薄雾化进地面，所以看不到方阵的边。"
                + "背景照片同时不画。\n"
                + "注意：铺满时柱数/行数是自动的，你一动这两条滑杆，铺满就会自动关掉、回到你手调的数量（最多 5000）。\n"
                + "铺满时「形状」不管用（固定严丝合缝），但「柱粗」照常能调，而且这条在铺满档单独放大 2.4 倍（默认约 195%）："
                + "铺满档和普通档的柱粗各存一份，关掉铺满就跳回你原来那个数，"
                + "相邻柱子会互相吃掉一点，柱顶连成一整块厚墙；往小了拉就变成一根根分开的细柱。"));

        gridBox.addView(hint("网格的光环从画面中心往外推，只跟鼓点走；上面那条只调亮度，0 就是关掉。"));

        gridBox.addView(ringModeRow(true));

        // 网格趣味：涟漪 / 点按弹刺 / 低频点头 / 棋盘翻面 / 雷达扫描 / 踩点闪顶
        // （蓄力爆裂 / 双击切风格 / 摇晃 / 安静收拢 这四项网格不接）
        TextView funL = label("趣味");
        funL.setPadding(0, dp(14), 0, dp(2));
        gridBox.addView(funL);
        gridBox.addView(funSwitch("点击涟漪（点桌面从落点起一圈波）", Prefs.K_G_RIP, Prefs.gridRipple(this)));
        gridBox.addView(hint("手指在桌面上轻点一下，从落点扩散出一圈抬升波。有些桌面不转发点击事件，那就只能在预览页里点。"));
        gridBox.addView(funSwitch("点一下弹尖刺（落点直接冒一根刺）", Prefs.K_G_TAP_SPIKE, Prefs.gridTapSpike(this)));
        gridBox.addView(hint("手指点哪，那个位置就当场冒出一根 0.85 高的尖刺（受同时 100 根的上限约束）。"
                + "只在「尖刺」「纯尖刺」两档看得出来。"
                + "跟上面那条「点击涟漪」各开各的：可以只留波纹、只冒刺，也可以两个一起开。"));
        gridBox.addView(funSwitch("低频点头（鼓点来了镜头沉一下）", Prefs.K_G_BOB, Prefs.gridBob(this)));
        gridBox.addView(hint("低音一起来，整个镜头往下沉一点点再回弹，幅度很小，不遮挡柱阵。"));

        gridBox.addView(funSwitch("棋盘翻面（奇偶格反着起伏）", Prefs.K_G_CHK, Prefs.gridCheck(this)));
        gridBox.addView(hint("竖向、横向挨着的格子相位相反：一半抬起来的时候另一半正往下沉，"
                + "正弦来回扫，整屏像在翻牌。低音越狠抬得越高。只对「由内向外 / 由外向内」两档有效，"
                + "尖刺两档的地面要保持死平，不接这个。"));

        gridBox.addView(funSwitch("雷达扫描线（一条亮线绕中心转）", Prefs.K_G_SCAN, Prefs.gridScan(this)));
        gridBox.addView(hint("一条青白亮线从中心往四周转，扫到哪一列的那一下会亮起来、柱顶抬一点点，"
                + "转一圈约 10 秒。四档分布、所有机位都能用，跟自转叠加像扫描仪。"));

        gridBox.addView(funSwitch("踩点闪顶（鼓点砸下来闪一片白）", Prefs.K_G_FLASH, Prefs.gridFlash(this)));
        gridBox.addView(hint("低音砸下来的那一下，随机约六成方块顶面瞬间发白再褪回去，不改高度、只改亮度，"
                + "所以密集铺满时也不会乱。四档分布、所有机位都能用。"));

        gridBox.addView(hint("网格这些趣味跟圆盘各自独立：这里关掉不影响圆盘那边的涟漪和点头，也不影响圆盘的回弹。"));

        gridBox.addView(hint("「斜俯」40° 全景，看得出每块方块也有纵深；「低斜」20° 站在方块林子里，起伏最凶；"
                + "「俯视」从头顶看纯马赛克，高低只能靠明暗；「掠地」12° 几乎贴地，只剩一片柱林剪影；"
                + "「中高」62° 顶面为主，每格多高一眼清楚；「对角」沿 45° 斜着看，方阵变成菱形、纵深最强；"
                + "「远眺」26° 拉远，整片缩成一座小城。\n"
                + "行数留「自动」时按屏幕比例推，格子尽量接近正方形；填了行数就按它反推列数，"
                + "格子会变成扁长方形，40 行以上会明显压缩。\n"
                + "形状拉到最右是真的严丝合缝，但相邻柱顶同色会糊成一整块金、看不出方块矩阵，"
                + "所以默认留 14% 的缝；柱粗是方块占格子的比例，跟形状叠着用。"));

        // 帧率三档
        TextView fl = label("帧率");
        fl.setPadding(0, dp(14), 0, dp(6));
        root.addView(fl);

        LinearLayout fpsRow = new LinearLayout(this);
        fpsRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] fpsNames = {"省电 30", "均衡 45", "极致 60"};
        final TextView[] fpsChips = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(fpsNames[i]);
            t.setTextSize(13);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(11), 0, dp(11));
            LinearLayout.LayoutParams lp4 = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) {
                lp4.leftMargin = dp(8);
            }
            t.setLayoutParams(lp4);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.setFpsMode(MainActivity.this, idx);
                    paintChips(fpsChips, Prefs.fpsMode(MainActivity.this));
                }
            });
            fpsChips[i] = t;
            fpsRow.addView(t);
        }
        root.addView(fpsRow);
        paintChips(fpsChips, Prefs.fpsMode(this));
        root.addView(hint("省电 30：柱阵起伏和转圈都还顺，日常挂桌面用这个最省电。\n"
                + "均衡 45（默认）：涟漪扩散和旋转明显更滑，功耗比 30 高一半左右。\n"
                + "极致 60：跟屏幕同刷，只有快速甩动、涟漪扩散这种动作才看得出和 45 的差别，费电最凶。"));

        root.addView(funSwitch("铺满全屏（柱子盖住整屏，看不到壁纸）", Prefs.K_FILL, Prefs.fillDisc(this)));
        root.addView(hint("打开后：圆盘整盘外扩到屏幕四角之外，中间那个洞也填掉，柱宽同比放大所以疏密不变；"
                + "背景照片不画，地面换成实心暗面，整屏只剩柱阵。只管圆盘，网格那边有自己的一条。"));

        // ⑤ 趣味合集只给圆盘：网格那套几何没有圆心、没有涟漪，先整块收起，以后再单独做
        funBox = new LinearLayout(this);
        funBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(funBox);

        // ⑤ 趣味合集（放最下面）
        funBox.addView(section("⑤ 趣味合集（实验）"));

        Switch fRip = funSwitch("点击涟漪（点桌面从落点起一圈波）", Prefs.K_FUN_RIP, Prefs.funRipple(this));
        funBox.addView(fRip);
        funBox.addView(hint("手指在桌面上轻点一下，从落点扩散出一圈抬升波和一道钠黄亮边。"
                + "手势：轻点 = 涟漪，按住 = 蓄力（默认关），松手 = 爆裂，双击 = 切风格。"
                + "有些桌面不转发点击事件，那就只能在预览页里点。"));

        Switch fDbl = new Switch(this);
        fDbl.setText("双击切换风格（四种轮流：针状 → 方块 → 香槟金 → 古铜金）");
        fDbl.setTextColor(C_TEXT);
        fDbl.setTextSize(13);
        fDbl.setPadding(0, dp(12), 0, dp(2));
        fDbl.setChecked(Prefs.funDouble(this));
        fDbl.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.get(MainActivity.this).edit().putBoolean(Prefs.K_FUN_DBL, v).apply();
            }
        });
        funBox.addView(fDbl);
        funBox.addView(hint("每双击一次换到下一个风格，四种走完回到第一种，桌面和预览页都生效。"
                + "关掉之后双击不再切风格，只会起两次涟漪——有些人手快点桌面会被误切。"));


        Switch fBlast = funSwitch("长按蓄力爆裂（默认关；打开后按住吸向中心，松手炸开）", Prefs.K_FUN_BLAST, Prefs.funBlast(this));
        funBox.addView(fBlast);
        funBox.addView(hint("按住桌面 0.3 秒，柱阵往中心收、柱子同时压低，像被吸住；"
                + "松手后一圈冲量从中间推出去，柱子往外一荡再弹回。划走或抬手前离开屏幕算取消，不会炸。"));

        Switch fQuiet = funSwitch("安静时收拢成小环（8 秒没声音自动缩）", Prefs.K_FUN_QUIET, Prefs.funQuiet(this));
        funBox.addView(fQuiet);
        funBox.addView(hint("连续 8 秒几乎没有声音，柱阵会慢慢缩成中间一个小环、亮度一起降下来；"
                + "一有声音立刻散开。收得慢（1.6 秒）、散得快（0.45 秒），看起来像被叫醒。"));

        Switch fShake = funSwitch("摇晃联动（甩一下手机，柱阵跟着甩）", Prefs.K_FUN_SHAKE, Prefs.funShake(this));
        funBox.addView(fShake);
        final TextView shakeStat = new TextView(this);
        shakeStat.setTextColor(C_SUB);
        shakeStat.setTextSize(11);
        shakeStat.setPadding(0, dp(2), 0, dp(2));
        shakeStat.setText("已检测到 0 次晃动（开关打开后甩一下手机，这个数字会加）");
        funBox.addView(shakeStat);
        final Handler shakeH = new Handler(Looper.getMainLooper());
        shakeH.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                if (!Prefs.funShake(MainActivity.this)) {
                    shakeStat.setText("摇晃联动已关闭（其他趣味功能照常）");
                } else {
                    shakeStat.setText("已检测到 " + ShakeBus.hits + " 次晃动（甩一下手机，这个数字会加）");
                }
                shakeH.postDelayed(this, 700);
            }
        });
        funBox.addView(hint("检测到明显晃动才触发，轻放、走动不会误触；默认关，嫌烦就一直关着。"));

        Switch fBob = funSwitch("低频点头（鼓点来了镜头沉一下）", Prefs.K_FUN_BOB, Prefs.funBob(this));
        funBox.addView(fBob);
        funBox.addView(hint("低音一起来，整个镜头往下沉一点点再回弹，幅度很小，不遮挡柱阵。"));

        // 页底：制作人员（作者 + 两位助手），头像已经压成深底圆盘，直接贴不会有白边
        root.addView(section("制作"));
        LinearLayout makers = new LinearLayout(this);
        makers.setOrientation(LinearLayout.HORIZONTAL);
        makers.setGravity(Gravity.CENTER_VERTICAL);
        makers.setPadding(0, dp(2), 0, dp(2));
        String[][] crew = {
                {"作者", "鸽的传说"},
                {"助手", "豆包"},
                {"助手", "DeepSeek"},
        };
        int[] crewIcon = {R.drawable.maker_author, R.drawable.maker_doubao, R.drawable.maker_deepseek};
        for (int i = 0; i < crew.length; i++) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            ImageView iv = new ImageView(this);
            iv.setImageResource(crewIcon[i]);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            col.addView(iv, new LinearLayout.LayoutParams(dp(56), dp(56)));

            TextView nm = new TextView(this);
            nm.setText(crew[i][1]);
            nm.setTextColor(i == 0 ? C_ON_TEXT : C_TEXT);
            nm.setTextSize(13);
            if (i == 0) {
                nm.setTypeface(null, Typeface.BOLD);
            }
            nm.setPadding(0, dp(7), 0, 0);
            col.addView(nm);

            TextView role = new TextView(this);
            role.setText(crew[i][0]);
            role.setTextColor(i == 0 ? C_ACCENT : C_HINT);
            role.setTextSize(11);
            role.setPadding(0, dp(2), 0, 0);
            col.addView(role);

            makers.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        root.addView(makers);

        TextView credit = new TextView(this);
        credit.setText("灵感来源：B 站 UP 主 Distorted_W《基于切尔诺贝利反应堆堆芯控制棒的音频可视化项目》"
                + "（BV1CeYR65Evf）。本作借的是控制棒阵列随音频升降这个想法，代码为实现独立编写。");
        credit.setTextColor(C_HINT);
        credit.setTextSize(11);
        credit.setLineSpacing(dp(3), 1f);
        credit.setPadding(0, dp(14), 0, 0);
        root.addView(credit);

        TextView footer = new TextView(this);
        footer.setText("轻点=涟漪 · 双击=切风格 · 长按=蓄力(需在⑤开)  ·  v8.71");
        footer.setTextColor(C_HINT);
        footer.setTextSize(11);
        footer.setPadding(0, dp(18), 0, 0);
        root.addView(footer);

        // 所有分组容器都建好之后才统一判一次可见性。
        // 之前把这句放在网格组后面执行，那时 funBox 还没创建，导致「已经是网格」时
        // 首次进控制台⑤趣味合集仍然露出来——点一次布局卡才消失。
        applyLayoutVis();

        return scroll;
    }


    /** 光环模式：一行入口，点开是两张卡二选一。 */
    private View ringModeRow(final boolean forGrid) {
        final TextView row = new TextView(this);
        row.setTextSize(14);
        row.setTextColor(C_TEXT);
        row.setPadding(0, dp(14), 0, dp(4));
        refreshRingRow(row, forGrid);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRingModeDialog(row, forGrid);
            }
        });
        return row;
    }

    private void showRingModeDialog(final TextView row, final boolean forGrid) {
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        bg.setColors(new int[]{C_GLASS_TOP, C_GLASS_BOT});
        bg.setCornerRadius(dp(20));
        bg.setStroke(Math.max(1, (int) dp(1.6f)), C_LINE);
        box.setBackground(bg);
        int pad = (int) dp(16);
        box.setPadding(pad, pad, pad, (int) dp(12));

        TextView title = new TextView(this);
        title.setText("光环模式");
        title.setTextColor(C_TEXT);
        title.setTextSize(17);
        title.setPadding(0, 0, 0, (int) dp(2));
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("两道光的节奏，二选一");
        sub.setTextColor(C_HINT);
        sub.setTextSize(11.5f);
        sub.setPadding(0, 0, 0, (int) dp(14));
        box.addView(sub);

        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setGravity(android.view.Gravity.CENTER);

        final RingModeCardView classic = new RingModeCardView(this, RingModeCardView.CLASSIC);
        final RingModeCardView full = new RingModeCardView(this, RingModeCardView.FULL);
        boolean isFull = ringFullOf(forGrid);
        classic.setChecked(!isFull);
        full.setChecked(isFull);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, (int) dp(196), 1f);
        lp.setMargins((int) dp(4), 0, (int) dp(4), 0);
        cards.addView(classic, lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, (int) dp(196), 1f);
        lp2.setMargins((int) dp(4), 0, (int) dp(4), 0);
        cards.addView(full, lp2);
        box.addView(cards);

        classic.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setRingFull(forGrid, false);
                classic.setChecked(true);
                full.setChecked(false);
                refreshRingRow(row, forGrid);
                dlg.dismiss();
            }
        });
        full.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setRingFull(forGrid, true);
                classic.setChecked(false);
                full.setChecked(true);
                refreshRingRow(row, forGrid);
                dlg.dismiss();
            }
        });

        TextView foot = new TextView(this);
        foot.setText("点一张卡立即生效，不用重启壁纸");
        foot.setTextColor(C_HINT);
        foot.setTextSize(11);
        foot.setGravity(android.view.Gravity.CENTER);
        foot.setPadding(0, (int) dp(12), 0, 0);
        box.addView(foot);

        dlg.setContentView(box);
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams at = win.getAttributes();
            at.dimAmount = 0.62f;
            win.setAttributes(at);
            win.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.88f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void refreshRingRow(TextView row, boolean forGrid) {
        boolean full = forGrid ? Prefs.gridRingFull(this) : Prefs.ringFull(this);
        row.setText(full
                ? "光环模式　全程 · 散完再起　▸"
                : "光环模式　经典 · 叠着发　▸");
    }

    private void setRingFull(boolean forGrid, boolean v) {
        Prefs.get(this).edit().putBoolean(forGrid ? Prefs.K_G_RINGFULL : Prefs.K_RINGFULL, v).apply();
    }

    private boolean ringFullOf(boolean forGrid) {
        return forGrid ? Prefs.gridRingFull(this) : Prefs.ringFull(this);
    }

    private View styleSwitch() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(4), 0, dp(10));

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.addView(styleButton("针状穹顶", Prefs.STYLE_NEEDLE), new LinearLayout.LayoutParams(0, dp(46), 1f));
        View s1 = new View(this);
        r1.addView(s1, new LinearLayout.LayoutParams(dp(10), dp(46)));
        r1.addView(styleButton("方块阶梯", Prefs.STYLE_VOXEL), new LinearLayout.LayoutParams(0, dp(46), 1f));

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(styleButton("香槟金柱林", Prefs.STYLE_CHAMPAGNE), new LinearLayout.LayoutParams(0, dp(46), 1f));
        View s2 = new View(this);
        r2.addView(s2, new LinearLayout.LayoutParams(dp(10), dp(46)));
        r2.addView(styleButton("古铜金穹顶", Prefs.STYLE_BRONZE), new LinearLayout.LayoutParams(0, dp(46), 1f));

        col.addView(r1);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(8));
        col.addView(new View(this), gap);
        col.addView(r2);
        return col;
    }

    /** 视角：五档预设 + 自由，与风格各管各的。 */
    private View viewSwitch() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(4));

        String[] names = {"平视", "低角", "俯视中央", "斜俯45°", "贴地仰望", "中央视角", "自由"};
        int rows = (names.length + 2) / 3;      // 7 个机位排成 3 行，末行只放一个
        for (int row = 0; row < rows; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < 3; i++) {
                int idx = row * 3 + i;
                if (idx >= names.length) {
                    // 末行补一个空占位，保持按钮宽度与其他行一致
                    r.addView(new View(this), new LinearLayout.LayoutParams(0, dp(40), 1f));
                    continue;
                }
                if (i > 0) {
                    View sp = new View(this);
                    r.addView(sp, new LinearLayout.LayoutParams(dp(8), dp(40)));
                }
                r.addView(viewButton(names[idx], idx), new LinearLayout.LayoutParams(0, dp(40), 1f));
            }
            col.addView(r);
            if (row == 0) {
                col.addView(new View(this),
                        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)));
            }
        }

        // 自由视角的三根滑杆常驻，只切 visibility——这样切视角不会重建页面、也不会闪
        freeBox = new LinearLayout(this);
        freeBox.setOrientation(LinearLayout.VERTICAL);
        {
            freeBox.addView(slider("距离  " + String.format("%.2f", Prefs.camDist(this)),
                    160, 700, Math.round(Prefs.camDist(this) * 100f),
                    new IntSetter() {
                        @Override
                        public void set(int p) {
                            Prefs.setCamDist(MainActivity.this, p);
                        }
                    },
                    new IntLabel() {
                        @Override
                        public String label(int p) {
                            return "距离  " + String.format("%.2f", p * 0.01f);
                        }
                    }));

            freeBox.addView(slider("仰角  " + Math.round(Prefs.camTheta(this)) + "°",
                    -20, 80, Math.round(Prefs.camTheta(this)),
                    new IntSetter() {
                        @Override
                        public void set(int p) {
                            Prefs.setCamTheta(MainActivity.this, p);
                        }
                    },
                    new IntLabel() {
                        @Override
                        public String label(int p) {
                            return "仰角  " + p + "°";
                        }
                    }));

            freeBox.addView(slider("目标高度  " + String.format("%.2f", Prefs.camTargetY(this)),
                    0, 120, Math.round(Prefs.camTargetY(this) * 100f),
                    new IntSetter() {
                        @Override
                        public void set(int p) {
                            Prefs.setCamTargetY(MainActivity.this, p);
                        }
                    },
                    new IntLabel() {
                        @Override
                        public String label(int p) {
                            return "目标高度  " + String.format("%.2f", p * 0.01f);
                        }
                    }));
        }
        col.addView(freeBox);
        freeBox.setVisibility(Prefs.view(this) == 6 ? View.VISIBLE : View.GONE);
        return col;
    }

    private LayoutCardView[] layCards = new LayoutCardView[2];
    private Button[] gvBtns = new Button[7];
    /** 网格「铺满全屏」那个开关，柱数/行数一滑就要把它关掉，所以留个引用 */
    private Switch gFillSw;
    private SeekBar gWidthBar;
    private TextView gWidthCap;
    private Button[] distBtns = new Button[4];
    private LinearLayout gvRow;
    private LinearLayout discBox, gridBox;   // 两套设置各挂一个容器，按布局只显示一套
    private LinearLayout funBox;             // 趣味合集：网格暂时用不上，选网格时整块收起

    /** 布局：两张卡直接放该布局的 3D 缩略图，一眼看出圆盘 / 网格方阵的区别。 */
    private View layoutSwitch() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(6), 0, dp(4));

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            LayoutCardView card = new LayoutCardView(this, i);
            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.get(MainActivity.this).edit()
                            .putInt(Prefs.K_LAYOUT, idx).apply();
                    paintLayout();
                    applyLayoutVis();          // 面板整块换掉：选哪个就只出现哪个的设置
                }
            });
            layCards[i] = card;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(104), 1f);
            if (i > 0) lp.leftMargin = dp(8);
            r1.addView(card, lp);
        }
        col.addView(r1);
        paintLayout();
        return col;
    }

    /** 网格方阵的三档机位，只挂在网格组里，选圆盘时整块不出现。 */
    /** 网格「分布」四档：由内向外 / 由外向内 / 尖刺 / 纯尖刺。 */
    private LinearLayout gridDistRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"由内向外", "由外向内", "尖刺", "纯尖刺"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTextSize(13);
            b.setBackground(glass(false, 12));
            b.setTextColor(C_TEXT);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.get(MainActivity.this).edit().putInt(Prefs.K_G_DIST, idx).apply();
                    paintGridDist();
                }
            });
            distBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
            if (i > 0) lp.leftMargin = dp(8);
            row.addView(b, lp);
        }
        paintGridDist();
        return row;
    }

    private void paintGridDist() {
        int d = Prefs.gridDist(this);
        for (int i = 0; i < distBtns.length; i++) {
            if (distBtns[i] == null) continue;
            boolean on = d == i;
            distBtns[i].setBackground(glass(on, 12));
            distBtns[i].setTextColor(on ? C_ON_TEXT : C_TEXT);
        }
    }

    /** 七档机位，两行摆放（第一行 4 个、第二行 3 个）。0/1/2 保持旧编号，老用户选中的那档不会跳。 */
    private LinearLayout gridViewRow() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        gvRow = col;
        String[] gvNames = {"斜俯", "低斜", "俯视", "掠地", "中高", "对角", "远眺"};
        LinearLayout row = null;
        for (int i = 0; i < gvNames.length; i++) {
            if (i % 4 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rlp.topMargin = dp(8);
                col.addView(row, rlp);
            }
            final int idx = i;
            Button b = new Button(this);
            b.setText(gvNames[i]);
            b.setAllCaps(false);
            b.setTextSize(13);
            b.setBackground(glass(false, 12));
            b.setTextColor(C_TEXT);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.get(MainActivity.this).edit()
                            .putInt(Prefs.K_GRIDVIEW, idx).apply();
                    paintLayout();
                }
            });
            gvBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
            if (i % 4 != 0) lp.leftMargin = dp(8);
            row.addView(b, lp);
        }
        return col;
    }

    /** 面板分家：圆盘只显示圆盘那套，网格只显示网格那套，不留灰按钮。 */
    private void applyLayoutVis() {
        boolean grid = Prefs.layout(this) == 1;
        if (discBox != null) discBox.setVisibility(grid ? View.GONE : View.VISIBLE);
        if (gridBox != null) gridBox.setVisibility(grid ? View.VISIBLE : View.GONE);
        if (funBox != null) funBox.setVisibility(grid ? View.GONE : View.VISIBLE);
    }

    private void paintLayout() {
        int lay = Prefs.layout(this);
        int gv = Prefs.gridView(this);
        for (int i = 0; i < layCards.length; i++) {
            if (layCards[i] != null) layCards[i].setChecked((lay == 1 ? 1 : 0) == i);
        }
        for (int i = 0; i < gvBtns.length; i++) {
            if (gvBtns[i] == null) continue;
            boolean on = gv == i;
            gvBtns[i].setBackground(glass(on, 12));
            gvBtns[i].setTextColor(on ? C_ON_TEXT : C_TEXT);
        }
    }

    private Button viewButton(String text, final int cam) {
        boolean on = Prefs.view(this) == cam;
        Button b = new Button(this);
        if (cam >= 0 && cam < viewBtns.length) viewBtns[cam] = b;
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(on ? C_ON_TEXT : C_TEXT);
        b.setBackground(glass(on, 12));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Prefs.view(MainActivity.this) != cam) {
                    Prefs.setView(MainActivity.this, cam);
                    paintView();
                }
            }
        });
        return b;
    }

    /** 两张卡：由内向外 / 由外向内。 */
    private View riseSwitch() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), 0, dp(8));

        final RiseCardView a = new RiseCardView(this, RiseCardView.INNER_HIGH);
        final RiseCardView b = new RiseCardView(this, RiseCardView.OUTER_HIGH);
        riseCards[0] = a;
        riseCards[1] = b;
        final int cur = Prefs.rise(this);
        a.setChecked(cur == 0);
        b.setChecked(cur == 1);
        a.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Prefs.rise(MainActivity.this) != 0) {
                    Prefs.setRise(MainActivity.this, 0);
                    paintRise();
                }
            }
        });
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Prefs.rise(MainActivity.this) != 1) {
                    Prefs.setRise(MainActivity.this, 1);
                    paintRise();
                }
            }
        });
        row.addView(a, new LinearLayout.LayoutParams(0, dp(178), 1f));
        View sp = new View(this);
        row.addView(sp, new LinearLayout.LayoutParams(dp(10), dp(178)));
        row.addView(b, new LinearLayout.LayoutParams(0, dp(178), 1f));
        return row;
    }

    private Button styleButton(String text, final int style) {
        boolean on = Prefs.style(this) == style;
        Button b = new Button(this);
        if (style >= 0 && style < styleBtns.length) styleBtns[style] = b;
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(on ? C_ON_TEXT : C_TEXT);
        b.setBackground(glass(on, 12));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Prefs.style(MainActivity.this) != style) {
                    Prefs.setStyle(MainActivity.this, style);
                    paintStyle(true);
                }
            }
        });
        return b;
    }

    /** 状态总览：把「音频通道 / 授权形式 / root / 版本 / 问题」集中到一张卡上。 */
    private View statusCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable d = new GradientDrawable();
        d.setColor(C_CARD);
        d.setCornerRadius(dp(12));
        d.setStroke(dp(1), C_CARD_LINE);
        box.setBackground(d);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView head = new TextView(this);
        head.setText("状态总览");
        head.setTextSize(12);
        head.setTextColor(C_SUB);
        box.addView(head);

        status = new TextView(this);
        status.setText("采集中：未开始");
        status.setTextColor(C_WARN);
        status.setTextSize(12);
        status.setPadding(0, dp(4), 0, 0);
        box.addView(status);

        modeState = new TextView(this);
        modeState.setTextSize(12);
        modeState.setTextColor(C_SUB);
        modeState.setText("音频通道：检测中…");
        modeState.setPadding(0, dp(6), 0, 0);
        box.addView(modeState);

        authState = new TextView(this);
        authState.setTextSize(12);
        authState.setTextColor(C_SUB);
        authState.setText(authLine());
        authState.setPadding(0, dp(6), 0, 0);
        box.addView(authState);

        TextView check = new TextView(this);
        check.setText("状态与自检  ›");
        check.setTextSize(12);
        check.setTextColor(C_ACCENT);
        check.setPadding(0, dp(8), 0, 0);
        check.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSelfCheck();
            }
        });
        box.addView(check);

        rootState = new TextView(this);
        rootState.setTextSize(12);
        rootState.setTextColor(C_SUB);
        rootState.setText("root：检测中…");
        rootState.setPadding(0, dp(6), 0, 0);
        box.addView(rootState);

        TextView ver = new TextView(this);
        String vn;
        int vc;
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            vn = pi.versionName;
            vc = pi.versionCode;
        } catch (Throwable t) {
            vn = "?";
            vc = 0;
        }
        ver.setText("版本：" + vn + " (" + vc + ") · 模块：" + vn
                + (isPrivApp() ? " 已装" : " 未装"));
        ver.setTextSize(11);
        ver.setTextColor(C_HINT);
        ver.setPadding(0, dp(6), 0, 0);
        box.addView(ver);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        box.setLayoutParams(lp);
        return box;
    /**
     * 「状态与自检」弹窗：把平时藏起来的 6 项一次列清，用于排查「为什么不动」。
     * <pre>
     *   1 壁纸服务   2 音频通道实际走的是哪条   3 是否拿到 CAPTURE_AUDIO_OUTPUT
     *   4 su 可用性  5 模块是否装上       6 最近一次采集状态/错误
     * </pre>
     */
    }

    /** 模块里那份 APK 的版本，用来判断模块有没有落后于应用。 */
    private String moduleVersion() {
        String path = "/system/priv-app/ReactorWall/ReactorWall.apk";
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageArchiveInfo(path, 0);
            if (pi == null) {
                return "未安装在 priv-app";
            }
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "读不到";
        }
    }

    /** 一个窗口把授权、通道、版本、当前参数全列出来，出问题好对照。 */
    private void showSelfCheck() {
        StringBuilder b = new StringBuilder();
        b.append("【授权】\n");
        b.append("特权 CAPTURE_AUDIO_OUTPUT：").append(hasPrivilegedCapture() ? "✓ 已授予" : "✗ 未授予").append('\n');
        b.append("priv-app 内的 APK：").append(isPrivApp() ? "✓ 在" : "✗ 不在").append('\n');
        b.append("录屏授权：").append(AudioCaptureService.projectionData != null ? "✓ 已授权" : "✗ 未授权").append('\n');
        b.append("麦克风权限：").append(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == 0 ? "✓ 已授予" : "✗ 未授予").append('\n');
        b.append("\n【通道】\n");
        int src = Prefs.src(this);
        b.append("当前选择：").append(src == 1 ? "麦克风" : (src == 2 ? "录屏采集" : "整机混音（失败转录屏）")).append('\n');
        b.append("实际状态：").append(AudioHub.status).append(AudioHub.active ? "　采集中" : "　未采集").append('\n');
        if (src == 1) {
            b.append("麦克风灵敏度：").append(new String[]{"低", "中", "高"}[Prefs.micSens(this)]).append('\n');
        }
        b.append("\n【root】\n");
        b.append(rootState == null ? "尚未检测" : rootState.getText().toString()).append('\n');
        b.append("\n【版本】\n");
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            b.append("应用：").append(pi.versionName).append(" (").append(pi.versionCode).append(")\n");
        } catch (Throwable ignored) {
        }
        b.append("模块内 APK：").append(moduleVersion()).append('\n');
        b.append("\n【参数】\n");
        b.append("风格：").append(new String[]{"针状穹顶", "方块阶梯", "香槟金柱林", "古铜金穹顶"}[Prefs.style(this)]).append('\n');
        b.append("视角：").append(new String[]{"平视", "低角", "俯视中央", "斜俯45°", "贴地仰望", "中央视角", "自由"}[Prefs.view(this)]).append('\n');
        b.append("柱数：").append(Prefs.count(this)).append("　帧率：").append(Prefs.fps(this)).append(" fps\n");
        b.append("旋转：").append(Prefs.spin(this) ? "开" : "关")
                .append("　涟漪：").append(Prefs.funRipple(this) ? "开" : "关")
                .append("　点头：").append(Prefs.funBob(this) ? "开" : "关")
                .append("　摇晃：").append(Prefs.funShake(this) ? "开" : "关").append('\n');
        b.append("\n【可能的问题】\n").append(problems());

        showNote("状态与自检", "一次性把授权、通道、版本、参数列全", b.toString(),
                "关闭", null, "重新检测", new Runnable() {
                    @Override
                    public void run() {
                        checkRootNow();
                        ui.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (!isFinishing()) showSelfCheck();
                            }
                        }, 1200L);
                    }
                });
    }

    /** 把实际能查到的异常翻译成人话，没毛病就写「没发现问题」。 */
    private String problems() {
        StringBuilder p = new StringBuilder();
        if (!hasPrivilegedCapture() && !isPrivApp()) {
            p.append("· 整机混音没启用：没刷模块，或刷了没重启\n");
        } else if (!hasPrivilegedCapture() && isPrivApp()) {
            p.append("· 在 priv-app 但权限没生效：白名单 xml 没写对，或改动后没重启\n");
        }
        if (!AudioHub.active) {
            p.append("· 采集没跑起来：点「开始采集」，或换一个通道\n");
        }
        if (Prefs.src(this) == 2 && AudioCaptureService.projectionData == null) {
            p.append("· 选了录屏采集但没授权：点「授权内部音频（录屏）」\n");
        }
        if (Prefs.src(this) == 1 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
            p.append("· 选了麦克风但没权限：回上层点一下「麦克风」会弹权限\n");
        }
        if (p.length() == 0) {
            p.append("没发现问题");
        }
        return p.toString();
    }

    /** 小节内的细标签，比如「风格」「视角」。 */
    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(C_SUB);
        t.setPadding(0, dp(2), 0, dp(6));
        return t;
    }

    /**
     * 冷蓝玻璃底：竖向渐变 + 细描边，选中态提亮描边并加深底色。
     * 所有可选控件（通道 chip / 风格按钮 / 视角按钮 / 主按钮）都走它，保证一页里只有一种皮肤。
     */
    /** 控件染色：checked 用一个色、未选中用另一个色，避免系统主题色漏进来。 */
    private ColorStateList tint(int on, int off) {
        return new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{on, off});
    }

    private GradientDrawable glass(boolean on, int radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{on ? C_GLASS_TOP_ON : C_GLASS_TOP, on ? C_GLASS_BOT_ON : C_GLASS_BOT});
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(on ? dp(1.6f) : dp(1), on ? C_LINE_ON : C_LINE);
        return d;
    }

    // ------------------------------------------------------------ 冷蓝玻璃弹窗
    /**
     * 弹窗外壳：深底竖向渐变 + 1.6dp 细描边 + 20dp 圆角。
     *
     * <p>为什么要有这层：v8.1 之前所有提示框都是裸 {@code new AlertDialog.Builder(this)}，
     * 系统给的是 Theme.Material.Dialog.Alert——#303030 灰底、系统强调色按钮、系统单选圆圈，
     * 和整页冷蓝玻璃放一起像贴了别人的皮。这里用自绘 Dialog 替掉，颜色全部走同一套常量。</p>
     */
    private static final class Sheet {
        final Dialog dlg;
        final LinearLayout box;
        Sheet(Dialog d, LinearLayout b) {
            dlg = d;
            box = b;
        }
    }

    private Sheet sheet(String title, String sub) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{C_GLASS_TOP, C_GLASS_BOT});
        bg.setCornerRadius(dp(20));
        bg.setStroke(Math.max(1, (int) dp(1.6f)), C_LINE);
        box.setBackground(bg);
        box.setPadding(dp(20), dp(18), dp(20), dp(12));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(C_TITLE);
        t.setTextSize(17);
        t.setTypeface(null, Typeface.BOLD);
        box.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView sb = new TextView(this);
            sb.setText(sub);
            sb.setTextColor(C_HINT);
            sb.setTextSize(11.5f);
            sb.setPadding(0, dp(4), 0, 0);
            box.addView(sb);
        }
        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams at = w.getAttributes();
            at.dimAmount = 0.62f;
            w.setAttributes(at);
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.88f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return new Sheet(d, box);
    }

    /** 正文：13sp 冷白、行距放宽；太长的（自检那种）套一个最高 55% 屏高的滚动区。 */
    private void sheetBody(LinearLayout box, CharSequence body) {
        TextView t = new TextView(this);
        t.setText(body);
        t.setTextColor(C_TEXT);
        t.setTextSize(13);
        t.setLineSpacing(dp(4), 1f);
        t.setPadding(0, dp(10), 0, dp(6));
        if (body != null && body.length() > 380) {
            final ScrollView sc = new ScrollView(this);
            sc.setVerticalScrollBarEnabled(false);
            sc.addView(t, new ViewGroup.LayoutParams(-1, -2));
            box.addView(sc, new LinearLayout.LayoutParams(-1, -2));
            final int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
            sc.post(new Runnable() {                  // 先按内容量一次，超出才夹住，短文本不留空白
                @Override
                public void run() {
                    if (sc.getHeight() > maxH) {
                        ViewGroup.LayoutParams lp = sc.getLayoutParams();
                        lp.height = maxH;
                        sc.setLayoutParams(lp);
                    }
                }
            });
        } else {
            box.addView(t);
        }
    }

    /** 底部按钮排：左边次要（冷灰字）、右边主要（青色粗体），中间一条 1px 冷色分隔线。 */
    private void sheetButtons(final Sheet s, String negText, final Runnable neg,
                              String posText, final Runnable pos) {
        if (negText == null && posText == null) {
            return;
        }
        View line = new View(this);
        line.setBackgroundColor(C_DIV);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, Math.max(1, (int) dp(1)));
        llp.topMargin = dp(10);
        s.box.addView(line, llp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(4), 0, 0);

        if (negText != null) {
            TextView t = new TextView(this);
            t.setText(negText);
            t.setTextColor(C_SUB);
            t.setTextSize(14);
            t.setPadding(dp(14), dp(10), dp(14), dp(10));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    s.dlg.dismiss();
                    if (neg != null) neg.run();
                }
            });
            row.addView(t);
        }
        if (posText != null) {
            TextView t = new TextView(this);
            t.setText(posText);
            t.setTextColor(C_LINE_ON);
            t.setTextSize(14);
            t.setTypeface(null, Typeface.BOLD);
            t.setPadding(dp(14), dp(10), dp(14), dp(10));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    s.dlg.dismiss();
                    if (pos != null) pos.run();
                }
            });
            row.addView(t);
        }
        s.box.addView(row);
    }

    /** 提示框：标题 + 正文 + 至多两个按钮。pos 在右（主要），neg 在左（次要）。 */
    private void showNote(String title, String sub, CharSequence body,
                          String posText, Runnable pos, String negText, Runnable neg) {
        Sheet s = sheet(title, sub);
        sheetBody(s.box, body);
        sheetButtons(s, negText, neg, posText, pos);
        s.dlg.show();
    }

    /** 右上角铃铛：纯 Canvas 画（不引任何资源图），未读时右上角一个暖色小点。 */
    private final class BellView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean dot;

        BellView() {
            super(MainActivity.this);
        }

        void setDot(boolean v) {
            dot = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.8f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(C_ACCENT);

            // 钟体：上半圆穹顶 + 侧壁微外扩 + 一小段外翻底边（照真铃铛的轮廓，不做成大檐帽）
            float r = w * 0.33f;
            float cyD = h * 0.44f;
            android.graphics.Path body = new android.graphics.Path();
            body.addArc(new android.graphics.RectF(cx - r, cyD - r, cx + r, cyD + r), 180f, 180f);
            body.lineTo(cx + r * 1.03f, h * 0.63f);
            body.lineTo(cx + r * 1.16f, h * 0.705f);
            body.lineTo(cx - r * 1.16f, h * 0.705f);
            body.lineTo(cx - r * 1.03f, h * 0.63f);
            body.close();
            cv.drawPath(body, p);

            cv.drawCircle(cx, h * 0.105f, dp(1.4f), p);          // 顶部提钮
            p.setStyle(Paint.Style.FILL);
            cv.drawCircle(cx, h * 0.79f, dp(2.0f), p);           // 铃舌

            if (dot) {
                p.setColor(0xFFFFB13D);
                cv.drawCircle(w - dp(6), dp(6), dp(3.4f), p);
            }
        }
    }

    /** 权限合集里的一行：左边名字、右边状态，下面一句人话解释，最右一个文字按钮。 */
    private void permRow(LinearLayout parent, int idx, String name, String desc,
                         String action, final Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(11), 0, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(C_TEXT);
        t.setTextSize(13);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView st = new TextView(this);
        st.setTextSize(11.5f);
        head.addView(st);
        permState[idx] = st;

        TextView act = new TextView(this);
        act.setText(action);
        act.setTextColor(C_ACCENT);
        act.setTextSize(12);
        act.setPadding(dp(12), dp(2), dp(2), dp(2));
        act.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        head.addView(act);
        permAct[idx] = act;
        row.addView(head);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(C_HINT);
        d.setTextSize(11);
        d.setPadding(0, dp(3), 0, dp(9));
        row.addView(d);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));

        View line = new View(this);
        line.setBackgroundColor(0xFF16304A);
        parent.addView(line, new LinearLayout.LayoutParams(-1, 1));
    }

    /** 只有内容变了才 setText，避免每 500ms 让整页重新测量。 */
    private void setPermState(int idx, String txt, int color) {
        TextView v = permState[idx];
        if (v == null) {
            return;
        }
        if (!txt.contentEquals(v.getText())) {
            v.setText(txt);
        }
        if (v.getCurrentTextColor() != color) {
            v.setTextColor(color);
        }
    }

    /** 七行状态一次性刷一遍，tick 里每 500ms 调，任意时刻都是真值。 */
    /** 每行右侧的动作按钮：自启动那行的文案要跟着状态变（去开启 / 我已开启 / 说明）。 */
    private final TextView[] permAct = new TextView[7];

    /** 模块状态：读模块目录里的 module.prop 与白名单 xml，跟本机 APK 版本对比。 */
    private void updateModuleState() {
        if (moduleState == null) return;
        String ver = "";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        java.io.File dir = new java.io.File("/data/adb/modules/reactorwall_priv");
        boolean mod = dir.exists();
        boolean apk = new java.io.File(dir, "system/priv-app/ReactorWall/ReactorWall.apk").exists();
        boolean xml = new java.io.File(dir,
                "system/etc/permissions/privapp-permissions-reactorwall.xml").exists();
        String modVer = readFirstLine(new java.io.File(dir, "module.prop"), "version=");
        if (mod) {
            moduleState.setText("模块：已装" + (modVer.length() > 0 ? "（" + modVer + "）" : "")
                    + "　APK：" + (apk ? "✓" : "✗")
                    + "　白名单：" + (xml ? "✓" : "✗")
                    + (ver.length() > 0 && modVer.endsWith(ver) ? "　版本一致" : ""));
            moduleState.setTextColor(apk && xml ? C_OK : C_WARN);
        } else {
            moduleState.setText("模块：未装。点下面第二项导出 zip，用 Magisk 刷也一样，不必去别处找");
            moduleState.setTextColor(C_SUB);
        }
    }

    private String readFirstLine(java.io.File f, String prefix) {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            try {
                String l;
                while ((l = r.readLine()) != null) {
                    if (l.startsWith(prefix)) return l.substring(prefix.length()).trim();
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 白名单协议：把要给的权限、为什么必须要它，直接摊在弹窗里。 */
    private void showPrivPermissionXml() {
        StringBuilder b = new StringBuilder();
        b.append("<permissions>\n")
                .append("  <privapp-permissions package=\"com.az3.reactorwall\">\n")
                .append("    <permission name=\"android.permission.CAPTURE_AUDIO_OUTPUT\"/>\n")
                .append("  </privapp-permissions>\n")
                .append("</permissions>\n\n")
                .append("【为什么只有这一条】\n")
                .append("CAPTURE_AUDIO_OUTPUT 是 signature|privileged 级权限，普通 App 装不上，\n")
                .append("拿到 su 也没用——它得由系统在开机时按白名单授。\n")
                .append("所以整机混音不是\"要个 root 就行\"，而是\"装进 priv-app + 进白名单\"。\n\n")
                .append("【给了它会怎样】\n")
                .append("可以不经录屏授权直接抓 REMOTE_SUBMIX 全机声音；\n")
                .append("副作用是系统把所有播放改道到虚拟声卡，扬声器静音，这是 Android 机制。\n\n")
                .append("【怎么撤销】\n")
                .append("④ 区「从系统应用改回普通应用」删模块，重启后这条权限一起消失。");
        showNote("白名单协议", "只申请 CAPTURE_AUDIO_OUTPUT 一条", b.toString(),
                "知道了", null, null, null);
    }

    /** 把模块 zip 直接生成在本机：module.prop + priv-app APK + 白名单 xml + customize.sh。 */
    private void exportModuleZip() {
        String ver = "";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/zip");
            i.putExtra(Intent.EXTRA_TITLE, "ReactorWall-Priv-Module-v" + ver + ".zip");
            startActivityForResult(i, REQ_SAVE_ZIP);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开保存框：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 真正写 zip：全在本机完成，不联网、不依赖第三方仓库。 */
    private void writeModuleZip(final android.net.Uri out) {
        final String ver;
        int vc = 0;
        try {
            android.content.pm.PackageInfo pi =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            ver = pi.versionName;
            vc = pi.versionCode;
        } catch (Throwable t) {
            Toast.makeText(this, "读不到版本号", Toast.LENGTH_SHORT).show();
            return;
        }
        final int fvc = vc;                      // 匿名内部类只能读 final，先落一份
        new Thread(new Runnable() {
            @Override
            public void run() {
                java.util.zip.ZipOutputStream z = null;
                try {
                    java.io.OutputStream os = getContentResolver().openOutputStream(out, "w");
                    if (os == null) throw new java.io.IOException("打不开输出流");
                    z = new java.util.zip.ZipOutputStream(os);
                    String prop = "id=reactorwall_priv\n"
                            + "name=ReactorWall 整机混音（堆顶频谱）\n"
                            + "version=v" + ver + "\n"
                            + "versionCode=" + fvc + "\n"
                            + "author=AZ3\n"
                            + "description=把堆顶频谱装进 /system/priv-app 并白名单 CAPTURE_AUDIO_OUTPUT，"
                            + "启用 REMOTE_SUBMIX 整机混音。刷完重启生效。\n";
                    zipText(z, "module.prop", prop);
                    String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                            + "<permissions>\n"
                            + "    <privapp-permissions package=\"com.az3.reactorwall\">\n"
                            + "        <permission name=\"android.permission.CAPTURE_AUDIO_OUTPUT\"/>\n"
                            + "    </privapp-permissions>\n"
                            + "</permissions>\n";
                    zipText(z, "system/etc/permissions/privapp-permissions-reactorwall.xml", xml);
                    zipText(z, "customize.sh",
                            "# 只做一件事：把 priv-app APK 与白名单文件的权限摆正\n"
                            + "set_perm_recursive $MODPATH/system/priv-app 0 0 0755 0644\n"
                            + "chmod 644 $MODPATH/system/etc/permissions/privapp-permissions-reactorwall.xml\n");
                    String apk = getApplicationInfo().sourceDir;
                    java.io.FileInputStream in = new java.io.FileInputStream(apk);
                    try {
                        z.putNextEntry(new java.util.zip.ZipEntry(
                                "system/priv-app/ReactorWall/ReactorWall.apk"));
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            z.write(buf, 0, n);
                        }
                        z.closeEntry();
                    } finally {
                        in.close();
                    }
                    z.finish();
                    z.close();
                    z = null;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this,
                                    "模块已导出，文件名里带 v" + ver + "；Magisk 里刷它或直接重启生效",
                                    Toast.LENGTH_LONG).show();
                            updateModuleState();
                        }
                    });
                } catch (Throwable t) {
                    try {
                        if (z != null) z.close();
                    } catch (Throwable ignored) {
                    }
                    final String msg = t.getClass().getSimpleName() + " " + t.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, "导出失败：" + msg, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "mk-module-zip").start();
    }

    private void zipText(java.util.zip.ZipOutputStream z, String name, String text) throws java.io.IOException {
        z.putNextEntry(new java.util.zip.ZipEntry(name));
        z.write(text.getBytes("UTF-8"));
        z.closeEntry();
    }

    /** ⓪ 区底下那行「当前身份」：系统应用 / 普通应用，直接决定自启动这一项的语义。 */
    private TextView permIdentity;

    /** 有没有 root：只查 su 文件在不在（毫秒级、不弹面具框），界面按它决定哪几条路能走。 */
    private boolean rootOk() {
        return PermCenter.hasRoot(this);
    }

    private void updatePermStates() {
        boolean mic = PermCenter.hasMic(this);
        setPermState(0, mic ? "✓ 已授权" : "✗ 未授权", mic ? C_OK : C_BAD);

        if (Build.VERSION.SDK_INT >= 33) {
            boolean nf = PermCenter.hasNotification(this);
            setPermState(1, nf ? "✓ 已开" : "✗ 未开", nf ? C_OK : C_BAD);
        } else {
            setPermState(1, "— 系统无需", C_SUB);
        }

        boolean proj = AudioCaptureService.projectionData != null;
        setPermState(2, proj ? "✓ 已授权" : "✗ 未授权", proj ? C_OK : C_BAD);

        boolean priv = hasPrivilegedCapture();
        if (priv) {
            setPermState(3, "✓ 已生效", C_OK);
        } else if (!rootOk()) {
            setPermState(3, "— 无 root，用不上", C_SUB);
        } else {
            setPermState(3, "✗ 未生效", C_BAD);
        }

        boolean su = RootCheck.findSu() != null;
        setPermState(4, su ? "✓ 有 su" : "✗ 无 su", su ? C_OK : C_BAD);

        boolean bat = false;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            bat = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable ignored) {
        }
        setPermState(5, bat ? "✓ 已放行" : "✗ 未放行", bat ? C_OK : C_BAD);

        // 自启动：系统应用默认不受限；普通应用系统不给读接口，只能靠用户确认一次，确认过就打勾。
        boolean privApp = isPrivApp();
        int op = privApp ? 0 : PermCenter.autostart(this);   // 0 已允许 / 1 已禁止 / -1 查不到
        boolean autoOk = Prefs.autostartOk(this);
        if (privApp) {
            setPermState(6, "✓ 系统应用·默认放行", C_OK);
        } else if (op == 0 || autoOk) {
            setPermState(6, "✓ 已开启", C_OK);
        } else if (op == 1) {
            setPermState(6, "✗ 已关闭", C_BAD);
        } else {
            setPermState(6, "— 待确认", C_SUB);
        }
        if (permAct[6] != null) {
            boolean on = privApp || op == 0 || autoOk;
            permAct[6].setText(privApp ? "说明" : (on ? "改设置" : "去开启"));
        }

        if (permIdentity != null && !BuildFlags.ENABLE_SYSTEM_AUDIO) {
            String idText = "当前身份：普通应用（商店版）\n"
                    + "· 音频来源：麦克风 / 本地音乐\n"
                    + "· 自启动：由系统「应用管理 → 权限 → 自启动」管控\n"
                    + "· 不联网、不读存储、不收集任何数据";
            if (!idText.contentEquals(permIdentity.getText())) {
                permIdentity.setText(idText);
                permIdentity.setTextColor(C_TEXT);
            }
        } else if (permIdentity != null) {
            String idText = privApp
                    ? "当前身份：系统应用（priv-app）\n"
                      + "· 整机混音：可直接抓全机声音\n"
                      + "· 自启动：默认放行，不需要开关，列表里也搜不到\n"
                      + "· 想回到列表可见的普通应用，去 ④ 区改回即可"
                    : "当前身份：普通应用\n"
                      + "· 整机混音：不可用（要 root 装成系统应用）\n"
                      + "· 自启动：由手机管家管控，可在「应用管理 → 权限 → 自启动」里开\n"
                      + "· 麦克风 / 录屏 / 本地音乐：正常可用";
            if (!idText.contentEquals(permIdentity.getText())) {
                permIdentity.setText(idText);
                permIdentity.setTextColor(privApp ? C_OK : C_TEXT);
            }
        }
    }

    /** 没 root 时点「看说明」：讲清整机混音为什么装不进去、以及不用它照样能跑。 */
    private void showNoRootNote() {
        StringBuilder b = new StringBuilder();
        b.append("【这条路要什么】\n")
                .append("整机混音靠一个系统级权限 CAPTURE_AUDIO_OUTPUT，普通安装拿不到。\n")
                .append("唯一的办法是用 root 把 APK 写进 /data/adb/modules 当系统应用，\n")
                .append("重启后由系统直接授权，永久免弹框。\n\n")
                .append("【现在没有 root，所以】\n")
                .append("这一行不会变绿，点了也不会去写模块目录——写了也是失败，没有意义。\n\n")
                .append("【不用它能不能跑】\n")
                .append("能，而且是最常见的用法：\n")
                .append("· 麦克风：听手机外放和屋里的声音，一次授权永久有效，零 root\n")
                .append("· 录屏共享：旁路监听正在播的音频，不抢扬声器，重启后重给一次\n")
                .append("· 本地音乐：直接选手机里的歌，静音也能跳\n\n")
                .append("整机混音唯一比它们强的地方是「抓所有 App 的声音且不用授权」，\n")
                .append("代价是外放会被系统静音——对一块壁纸来说，不划算。");
        showNote("整机混音需要 root", "没有 root 就走麦克风或录屏，功能不缺", b.toString(),
                "知道了", null, null, null);
    }

    /** 自启动这一行点了之后走哪条路：系统应用只解释，普通应用给「去开启 + 我已开启」的确认流程。 */
    private void showAutostartFlow() {
        if (isPrivApp()) {
            showAutostartNote();
            return;
        }
        showNote("自启动在手机管家", "系统不给读接口，所以由你开、你确认一次",
                "1. 点下面「去手机管家」，在列表里找「堆顶频谱」\n"
                        + "2. 把它的自启动开关打开\n"
                        + "3. 回到本页，点「我已开启」，这一行就打勾并记住\n\n"
                        + "为什么不能自动检测：HyperOS 不对外开放自启动的读取接口，"
                        + "用 AppOps 反射去问，对没记录过的开关系统会默认回「允许」——"
                        + "那样打出来的勾是假的，比不打更糟。\n\n"
                        + "不确认也不影响使用：壁纸由系统壁纸服务常驻；"
                        + "重启后想接着采集，打开本应用点一下「开始采集」即可。",
                "去手机管家", new Runnable() {
                    @Override
                    public void run() {
                        openAutostartSettings();
                    }
                }, "我已开启", new Runnable() {
                    @Override
                    public void run() {
                        Prefs.setAutostartOk(MainActivity.this, true);
                        updatePermStates();
                        Toast.makeText(MainActivity.this, "已记下：自启动已开启", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    /** 自启动那段话：说清它是什么、为什么搜不到、以及对你其实没影响。 */
    private void showAutostartNote() {
        StringBuilder b = new StringBuilder();
        if (isPrivApp()) {
            b.append("【你现在是系统应用】\n")
                    .append("这个 APK 在 /system/priv-app/ReactorWall/ 里，由系统当预装应用加载。\n")
                    .append("系统应用默认不受「自启动」限制，也不需要在手机管家里拨开关，\n")
                    .append("所以那个列表里根本不会出现本应用——搜不到是正确结果。\n\n")
                    .append("【这不是少了权限】\n")
                    .append("自启动也不是 Android 权限，是 HyperOS 自己的 appop（编号 10046），\n")
                    .append("只对普通应用生效。系统应用不入表，就没有「已开/未开」可看。\n\n")
                    .append("【想让它重新出现在列表里】\n")
                    .append("去 ④ 区点「从系统应用改回普通应用」，重启后用本版 APK 重装一次，\n")
                    .append("那时列表里就能搜到「堆顶频谱」——因为 v8.9 起已声明开机广播。\n")
                    .append("代价是整机混音失效，通道会自动切到麦克风。");
            showNote("关于「自启动」", "系统应用默认放行，列表里搜不到是正常的", b.toString(),
                    "知道了", null, "仍去自启动页看看", new Runnable() {
                        @Override
                        public void run() {
                            openAutostartSettings();
                        }
                    });
            return;
        }
        b.append("【它是什么】\n")
                .append("自启动不是 Android 权限，是 HyperOS 自己的开关（私有 appop 10046），\n")
                .append("存在手机管家的数据库里，所以「权限管理器」里没有这一项，\n")
                .append("装 APK 时也不会、也不该弹出来。\n\n")
                .append("【为什么搜不到】\n")
                .append("那个列表由系统自己决定收录哪些应用，本应用没有被收录，\n")
                .append("所以在自启动里搜「堆顶频谱」只会得到「没有使用该权限的应用」。\n")
                .append("这不是你没授权，是系统里没有这条记录——没有记录就没有开关可拨。\n\n")
                .append("【对你有什么影响】\n")
                .append("几乎没影响。壁纸由系统壁纸服务常驻，不靠自启动；\n")
                .append("只有「重启手机后自动接着采集麦克风」这一件事用得上它，\n")
                .append("而 HyperOS 本来也不让第三方在开机后台起麦克风。\n")
                .append("重启后想接着采，打开本应用点一下「开始采集」就行。\n\n")
                .append("【v8.9 那个绿勾是误报】\n")
                .append("旧版本用 AppOps 反射去问 10046，系统对这种没记录过的开关\n")
                .append("默认返回「允许」，于是显示成「✓ 已开启」——现在这一行改成如实标注。");
        showNote("关于「自启动」", "它不在权限管理器里，这台机器也没收录本应用", b.toString(),
                "去自启动页看看", new Runnable() {
                    @Override
                    public void run() {
                        openAutostartSettings();
                    }
                }, "知道了", null);
    }

    private void openAppNotificationSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开通知设置，去系统设置里找「堆顶频谱」", Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 自启动：安全中心那一页没有公开 action，只能按组件名挨个试。
     * 全试不通就落到应用详情页，并直接告诉用户该走哪条路——
     * 因为这一项从来不在「权限管理器」里，只看权限页会以为应用根本没申请。
     */
    private void openAutostartSettings() {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent("miui.intent.action.OP_AUTO_START");
            i.addCategory(Intent.CATEGORY_DEFAULT);
            i.putExtra("extra_pkgname", getPackageName());
            startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.appmanager.ApplicationsDetailsActivity"));
            i.putExtra("package_name", getPackageName());
            startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        Toast.makeText(this,
                "自启动不在「权限管理器」里：手机管家 → 应用管理 → 权限 → 自启动 → 找「堆顶频谱」",
                Toast.LENGTH_LONG).show();
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /** 公告 + 按键说明书。内容直接写在代码里，改文案不用碰资源文件。 */
    private void showNotice(BellView bell) {
        Prefs.setNoticeSeen(this, Prefs.NOTICE_VER);
        if (bell != null) bell.setDot(false);

        StringBuilder b = new StringBuilder();
        b.append("【灵感来源】\n")
                .append("· 这个 App 的点子来自 B 站 UP 主「Distorted_W」的一条视频：\n")
                .append("  《【神人项目】基于切尔诺贝利反应堆堆芯控制棒的音频可视化项目》\n")
                .append("  视频地址 bilibili.com/video/BV1CeYR65Evf（2026-09-12 发布）\n")
                .append("· 他把反应堆控制棒阵列和实时频谱接在一起，做成了一个网页作品。\n")
                .append("  本作只借「控制棒阵列随声音升降」这个想法本身：Android 实现、着色器、\n")
                .append("  FFT 链路、界面全部是这个工程自己写的，跟原项目没有任何代码关系。\n")
                .append("· 原视频是灵感出处，也是这套观感的起点，特此署名。\n\n")
                .append("【本版更新 · v8.71】\n")
                .append("· 公告与页底补上灵感来源与原作者署名\n\n")
                .append("【本版更新 · v8.8】\n")
                .append("· 所有弹窗换成冷蓝玻璃皮，不再有系统灰框\n")
                .append("· 铃铛（这个）加了未读小点，改公告会重新亮\n")
                .append("· 开关、滑杆统一成冷青色，不再是系统主题色\n")
                .append("· 页底新增「制作」：作者鸽的传说 + 助手 豆包 / DeepSeek\n\n")
                .append("【v8.6 壁纸体验】\n")
                .append("· 左右翻桌面时镜头跟着横移，近处动得多、远处动得少\n")
                .append("· 系统壁纸选择器里显示真实画面缩略图，不再是应用图标\n")
                .append("· 选择器预览时自动喂合成波形，柱子会自己跳\n")
                .append("· 息屏 / AOD 立即停帧，亮屏自动恢复\n\n")
                .append("【v8.8 权限合集】\n")
                .append("· 页面最上面新增 ⓪ 权限合集：麦克风 / 通知 / 录屏 / 整机混音 / root /\n")
                .append("  电池白名单 / 自启动，七行实时显示给没给\n")
                .append("· 第一次打开会自动依次弹：麦克风 → 通知 → 录屏 → 电池白名单\n")
                .append("· 想补授权随时点那一行的按钮，状态 500ms 刷一次\n\n")
                .append("【v8.18 采集通知可以低调了】\n")
                .append("· ② 区新增「隐藏采集通知」开关：正文不再写「正在读取手机内部声音」\n")
                .append("· 打开后走最低优先级静音渠道、12+ 延迟 10 秒才出现、13+ 可直接划掉\n")
                .append("· 但要说实话：前台服务通知是系统强制的，任何 App 都删不掉，只能做到不吵你\n\n")
                .append("【v8.17 双击切风格成了正经开关】\n")
                .append("· ⑤ 区新增「双击切换风格」开关，默认开，可关（手快点桌面会被误切的那种人）\n")
                .append("· 双击不再只在针状/方块之间跳，改成四种挨个轮：针状 → 方块 → 香槟金 → 古铜金\n")
                .append("· 每切一次弹一句风格名，桌面和预览页同步生效\n\n")
                .append("【v8.14 自启动会自己认了】\n")
                .append("· 从手机管家回到本页，状态自动重算：开了就是绿勾，关了是红叉\n")
                .append("· 判据加了「系统有没有真的记过这条开关」，没记录就不瞎猜（上次假绿勾的根因）\n")
                .append("· 实在读不到（部分机型不开放）仍是「待确认」，点一次「我已开启」照样变绿\n\n")
                .append("【v8.13 自启动这行能打勾了】\n")
                .append("· 普通应用：点这一行 →「去手机管家」打开 → 回来点「我已开启」，立刻变绿勾\n")
                .append("· 系统应用：直接就是「✓ 系统应用·默认放行」，不用拨任何开关\n")
                .append("· 为什么不能自动检测：系统不开读接口，AppOps 反射对没记录的开关默认回「允许」，\n")
                .append("  那样打出来的勾是假的，所以改成你点一次、我记住\n\n")
                .append("【v8.12 说清「我是不是系统应用」】\n")
                .append("· ⓪ 区底下新增一行「当前身份」：系统应用 / 普通应用，连带说明自启动归谁管\n")
                .append("· 系统应用：自启动默认放行，列表里搜不到是正常；整机混音可直接用\n")
                .append("· 普通应用：整机混音不可用；自启动去手机管家手动开\n")
                .append("· 装模块前会提前告诉你：变成系统应用后自启动那行会改口\n\n")
                .append("【v8.11 没有 root 也能正常跑】\n")
                .append("· 整机混音那行改成「无 root，用不上」，按钮变「看说明」，不再假装能装\n")
                .append("· ② 区点「整机混音」会被拦下并留在麦克风，不会静默失败\n")
                .append("· 「整机混音时同时外放」实验开关在无 root 时不显示——它只对那条路有意义\n")
                .append("· 其余全部照常：四种风格、六视角、帧率、趣味合集、麦克风/录屏/本地音乐\n\n")
                .append("【v8.10 自启动这件事收尾了】\n")
                .append("· 那行绿勾是误报：AppOps 对没记录过的开关默认返回「允许」\n")
                .append("· 真相是系统压根没收录本应用，列表里搜不到就没有开关可拨\n")
                .append("· 不用管它：壁纸是系统服务常驻，不靠自启动；重启后点一下「开始采集」即可\n\n")
                .append("【v8.9 关于「自启动」】\n")
                .append("· 它不是一个 Android 权限，是 HyperOS 自己的开关，数据在安全中心里，\n")
                .append("  所以「权限管理器」里永远找不到，装 APK 时也不会弹\n")
                .append("· 那个列表只列声明了开机广播的应用，之前没声明，才连「堆顶频谱」都搜不到\n")
                .append("· v8.9 已声明开机广播：通道是麦克风、且你没手动停过，开机自动接着采\n")
                .append("· 路径：手机管家 → 应用管理 → 权限 → 自启动；本页那一行可以直接跳过去\n\n")
                .append("【v8.7 修的两个坑】\n")
                .append("· 桌面不支持滑动时（xOffsetStep=0），视差被算成恒定 -0.5，镜头被永久推偏，\n")
                .append("  画面整个跑到右下角还被裁掉 —— 现在这种情况直接不做视差\n")
                .append("· 安静时收拢改为默认关、幅度减半、且必须真的接着音源才计时，\n")
                .append("  以前桌面没声音 8 秒就缩成一张薄饼\n\n")
                .append("【桌面手势】\n")
                .append("轻点一下  →  从落点起一圈涟漪（⑤ 里可关）\n")
                .append("双击      →  针状穹顶 ↔ 方块阶梯 互换\n")
                .append("按住 0.3s →  蓄力（⑤ 里默认关，开了才有）\n\n")
                .append("【① 先看效果】\n")
                .append("预览动画：全屏预览，不用先设壁纸\n")
                .append("风格：针状穹顶 / 方块阶梯 / 香槟金柱林 / 古铜金穹顶\n")
                .append("方向：由内向外 / 由外向内，决定柱子从圆心长还是从外圈长\n")
                .append("视角：平视 / 低角 / 俯视中央 / 斜俯45° / 贴地仰望 / 中央视角 / 自由\n")
                .append("自由视角：三根滑杆分别调距离、仰角、目标高度\n")
                .append("圈层：只改「分成多少层」，不改盘子大小；想变大用占屏\n")
                .append("占屏：缩放整个盘的外径，100% 是原始构图，六个预设视角同时生效\n")
                .append("（中央视角例外：它按屏幕比例自动铺满，占屏对它不起作用）\n")
                .append("灵敏度：多小的声音才推柱子，越大越敏感\n")
                .append("柱数：200~5000 根，越多越密也越吃 GPU；3000 以上观感提升变缓，\n"
                        + "顶点缓冲会从约 1.5 MB 涨到 7 MB（宿主机内存，不吃 Java 堆）\n")
                .append("柱粗：单根柱子的粗细，方块阶梯里就是方块的厚薄\n")
                .append("紧凑度：整环往里收还是往外铺\n")
                .append("光环亮度：鼓点触发的那道钠黄环有多亮，0 = 关掉\n")
                .append("光环模式：经典（一道没扫完就叠下一道）/ 全程（扫到边缘散完再起）\n\n")
                .append("铺满全屏：圆盘整盘扩到屏幕外、填掉中心洞；网格柱数自动取上限 12000 格，摊成方格铺到视野尽头（缝隙照「形状」留）。"
                        + "两者都会不画背景照片，画面里看不到壁纸。\n\n")
                .append("【② 让壁纸听到声音】\n")
                .append("整机混音：抓全机声音，需装 Magisk 模块；代价是外放会被系统静音\n")
                .append("麦克风：零门槛，听环境声，适合外放场景\n")
                .append("录屏采集：旁路监听，不抢扬声器，可以边放歌边跳\n")
                .append("本地音乐：直接选手机里的歌，可多选、可循环，还能选外放\n")
                .append("麦克风灵敏度：低（1 米内）/ 中 / 高（收录更远更轻的声音）\n\n")
                .append("【③ 设为壁纸】\n")
                .append("设为动态壁纸：调系统选择器；HyperOS 拦了就走手动入口\n\n")
                .append("【④ 整机混音】\n")
                .append("用 root 装成系统应用：写 Magisk 模块，重启后永久免授权\n")
                .append("从系统应用改回普通应用：删模块，重启后回到普通安装\n")
                .append("检查 root 授权：真的执行一次 su，没授权会弹面具框\n")
                .append("状态与自检：授权、通道、版本、参数一次列全\n\n")
                .append("【⑤ 趣味合集】\n")
                .append("点击涟漪：轻点桌面起波\n")
                .append("长按蓄力爆裂：按住吸向中心，松手炸开（默认关）\n")
                .append("安静时收拢：8 秒没声音缩成小环，出声散开\n")
                .append("摇晃联动：甩手机柱阵跟着甩（默认关，易误触）\n")
                .append("低频点头：鼓点来了镜头沉一下\n")
                .append("全柱抬升：把 8 个频段压窄、给每段补增益，外圈也能动\n")
                .append("跟随音乐旋转：整场绕中轴转，越响转越快\n")
                .append("帧率：省电 30 / 均衡 45 / 极致 60");

        showNote("公告 · 按键说明书", "v8.3 · 每个开关在做什么，都在这儿", b.toString(),
                "知道了", null, null, null);
    }

    private TextView section(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(C_SECTION);
        t.setTextSize(13);
        t.setPadding(0, dp(18), 0, dp(8));
        return t;
    }

    private TextView hint(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(C_HINT);
        t.setTextSize(11);
        t.setPadding(0, dp(6), 0, dp(6));
        return t;
    }

    private Button primary(String s, View.OnClickListener l) {
        return mkButton(s, true, l);
    }

    private Button normal(String s, View.OnClickListener l) {
        return mkButton(s, false, l);
    }

    private Button mkButton(String s, boolean accent, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(accent ? C_ON_TEXT : C_TEXT);
        b.setBackground(glass(accent, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    /** 通道按钮上色：选中的填充青色，其余深底细描边。 */
    /** chips[i] 对应 srcIds[i]；选中态按真实 src 值比对，下标不再等值。 */
    private void paintSrcChips(TextView[] chips, int[] srcIds, int cur) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = srcIds[i] == cur;
            chips[i].setBackground(glass(on, 12));
            chips[i].setTextColor(on ? C_ON_TEXT : C_TEXT);
            chips[i].invalidate();
        }
    }

    private void paintChips(TextView[] chips, int cur) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = i == cur;
            chips[i].setBackground(glass(on, 12));
            chips[i].setTextColor(on ? C_ON_TEXT : C_TEXT);
            chips[i].invalidate();
        }
    }

    /** 麦克风灵敏度：低 / 中 / 高 三档，只在麦克风通道生效。 */
    private View micSensRow() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView lb = label("麦克风灵敏度");
        lb.setPadding(0, dp(10), 0, dp(6));
        box.addView(lb);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final String[] names = {"低", "中", "高"};
        final TextView[] chips = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(12);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(4), dp(11), dp(4), dp(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) {
                lp.leftMargin = dp(8);
    /**
     * 重新检查/切换通道时的重启：停服务 → 清 AudioHub → 起服务。
     * 清 AudioHub 是关键，否则上一通道残留的能量会让柱子卡在高位十几秒。
     */
            }
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.setMicSens(MainActivity.this, idx);
                    paintChips(chips, Prefs.micSens(MainActivity.this));
                }
            });
            chips[i] = t;
            row.addView(t);
        }
        box.addView(row);
        paintChips(chips, Prefs.micSens(this));
        return box;
    }

    /** 改通道后把采集服务重启一遍，不用杀壁纸。 */
    private void restartCapture() {
        LocalEngine.stop();                      // 本地音乐是进程内播放，先停掉
        Intent stop = new Intent(this, AudioCaptureService.class);
        stop.setAction(AudioCaptureService.ACTION_STOP);
        startService(stop);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                startCapture();
            }
        }, 400);
    }

    /** 趣味合集里的开关：直接写 Prefs 布尔值。 */
    /** 柱粗滑杆跳回"当前档位"该显示的那个数（切铺满开关时调）。 */
    private void syncGridWidthBar() {
        if (gWidthBar == null) {
            return;
        }
        boolean f = Prefs.fillGrid(this);
        int v = f ? Prefs.gridWidthFill(this) : Prefs.gridWidthPct(this);
        gWidthBar.setProgress(v - 30);
        if (gWidthCap != null) {
            gWidthCap.setText(gridWidthLabel(v));
        }
    }

    private String gridWidthLabel(int p) {
        if (Prefs.fillGrid(this)) {
            return String.format(Locale.US, "柱粗  %d%%（铺满档）", Math.round(p * 2.4f));
        }
        return String.format(Locale.US, "柱粗  %d%%", p);
    }

    /** 柱粗滑杆：两档数值分开存，切档时滑杆位置跟着换。 */
    private View widthSlider() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(4));

        final TextView cap = new TextView(this);
        cap.setTextColor(C_TEXT);
        cap.setTextSize(13);
        box.addView(cap);

        SeekBar bar = new SeekBar(this);
        bar.setProgressTintList(tint(C_ACCENT, C_ACCENT));
        bar.setThumbTintList(tint(C_ACCENT, C_ACCENT));
        bar.setProgressBackgroundTintList(tint(0xFF1B3245, 0xFF1B3245));
        bar.setMax(70);   // 30..100
        box.addView(bar);

        boolean f = Prefs.fillGrid(this);
        int init = f ? Prefs.gridWidthFill(this) : Prefs.gridWidthPct(this);
        bar.setProgress(init - 30);
        cap.setText(gridWidthLabel(init));
        gWidthBar = bar;
        gWidthCap = cap;

        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int real = p + 30;
                boolean fill = Prefs.fillGrid(MainActivity.this);
                Prefs.get(MainActivity.this).edit()
                        .putInt(fill ? Prefs.K_G_WIDTH_FILL : Prefs.K_G_WIDTH, real).apply();
                cap.setText(gridWidthLabel(real));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
        return box;
    }

    /** 网格铺满开着的时候，用户一滑柱数/行数就退出铺满（两套参数不打架）。 */
    private void quitGridFill() {
        if (!Prefs.fillGrid(this)) {
            return;
        }
        Prefs.get(this).edit().putBoolean(Prefs.K_G_FILL, false).apply();
        if (gFillSw != null) {
            gFillSw.setChecked(false);   // 勾选变化会顺带把柱粗滑杆切回普通档那份
        }
    }

    private Switch funSwitch(String text, final String key, boolean checked) {
        return funSwitch(text, key, checked, null);
    }

    /** 带回调版：切换后要顺手刷新别的控件（比如柱粗滑杆）时用。 */
    private Switch funSwitch(String text, final String key, boolean checked, final Runnable after) {
        Switch sw = new Switch(this);
        sw.setText(text);
        sw.setTextColor(C_TEXT);
        sw.setTextSize(13);
        sw.setPadding(0, dp(12), 0, dp(2));
        sw.setChecked(checked);
        // 系统 Switch 默认用主题强调色（深色主题下是发灰的蓝），这里染成同一套冷青
        sw.setThumbTintList(tint(C_ACCENT, 0xFF2A4358));
        sw.setTrackTintList(tint(0x8C8FD9F5, 0xFF14263A));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.get(MainActivity.this).edit().putBoolean(key, v).apply();
                if (after != null) {
                    after.run();
                }
            }
        });
        return sw;
    }

    interface IntSetter {
        void set(int p);
    }

    interface IntLabel {
        String label(int p);
    }

    private View slider(String name, final int min, final int max, int progress,
                        final IntSetter setter, final IntLabel lab) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(4));

        final TextView cap = new TextView(this);
        cap.setTextColor(C_TEXT);
        cap.setTextSize(13);
        box.addView(cap);

        SeekBar bar = new SeekBar(this);
        bar.setProgressTintList(tint(C_ACCENT, C_ACCENT));
        bar.setThumbTintList(tint(C_ACCENT, C_ACCENT));
        bar.setProgressBackgroundTintList(tint(0xFF1B3245, 0xFF1B3245));
        int span = max - min;
        bar.setMax(span);
        bar.setProgress(Math.max(0, Math.min(span, progress - min)));
        box.addView(bar);

        cap.setText(lab.label(progress));

        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int real = p + min;
                setter.set(real);
                cap.setText(lab.label(real));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
        return box;
    }

    // ---------------------------------------------------------------- 动作

    /** 背景壁纸面板：默认深空底 / 从相册选一张。 */
    private void showBackgroundSheet() {
        final Sheet sh = sheet("背景壁纸", Prefs.bgUri(this).length() == 0 ? "当前：内置深空底" : "当前：自定义图片");
        sh.box.addView(hint("内置深空底是纯色渐变，最省电，柱子的金色最干净；\n"
                + "换成自己的图片后，柱阵会浮在图片上，图像会压暗到 55% 以免盖住柱子。\n"
                + "建议选深色、构图简单的图，太亮的图会让金色变浑。"));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(14), 0, 0);
        row.addView(normal("从相册选择", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sh.dlg.dismiss();
                pickBackground();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView def = normal("用默认深空底", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.get(MainActivity.this).edit().putString(Prefs.K_BG, "").apply();
                sh.dlg.dismiss();
                Toast.makeText(MainActivity.this, "已切回内置深空底", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, -2, 1f);
        dlp.leftMargin = dp(8);
        row.addView(def, dlp);
        sh.box.addView(row);
        sh.dlg.show();
    }

    /** 调色面板：单色（整体色相旋转）/ 双色渐变（柱尖→柱根两色），确定才写入。 */
    private void showTintSheet() {
        final boolean[] grad = {Prefs.gradOn(this)};
        final int[] hue = {Prefs.hue(this)}, sat = {Prefs.sat(this)};
        final int[] gaH = {Prefs.gradA_Hue(this)}, gaS = {Prefs.gradA_Sat(this)};
        final int[] gbH = {Prefs.gradB_Hue(this)}, gbS = {Prefs.gradB_Sat(this)};

        final Sheet sh = sheet("调色", "单色是整体转色；渐变是柱尖一色、柱根一色");

        // ---------------- 单色组 ----------------
        final LinearLayout singleBox = new LinearLayout(this);
        singleBox.setOrientation(LinearLayout.VERTICAL);

        final View swatch = new View(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(46));
        slp.topMargin = dp(10);
        swatch.setLayoutParams(slp);

        Runnable paintSwatch = new Runnable() {
            @Override
            public void run() {
                int c = hsvColor(hue[0], sat[0]);
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{c, blendToDark(c), c});
                g.setCornerRadius(dp(12));
                swatch.setBackground(g);
            }
        };
        singleBox.addView(swatch);
        singleBox.addView(slider("色相", 0, 359, hue[0], new IntSetter() {
            @Override
            public void set(int p) {
                hue[0] = p;
                paintSwatch.run();
            }
        }, new IntLabel() {
            @Override
            public String label(int p) {
                return "色相  " + p + "°";
            }
        }));
        singleBox.addView(slider("饱和", 50, 160, sat[0], new IntSetter() {
            @Override
            public void set(int p) {
                sat[0] = p;
                paintSwatch.run();
            }
        }, new IntLabel() {
            @Override
            public String label(int p) {
                return "饱和  " + p + "%";
            }
        }));
        paintSwatch.run();

        // ---------------- 渐变组 ----------------
        final LinearLayout gradBox = new LinearLayout(this);
        gradBox.setOrientation(LinearLayout.VERTICAL);

        final View gsw = new View(this);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, dp(104));
        glp.topMargin = dp(10);
        gsw.setLayoutParams(glp);

        final Runnable paintGrad = new Runnable() {
            @Override
            public void run() {
                // TOP_BOTTOM：上 = 柱尖色 A，下 = 柱根色 B，跟柱子上的走向一致
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{hsvColor(gaH[0], gaS[0]), hsvColor(gbH[0], gbS[0])});
                g.setCornerRadius(dp(12));
                gsw.setBackground(g);
            }
        };
        gradBox.addView(gsw);
        gradBox.addView(slider("柱尖 · 色相", 0, 359, gaH[0], new IntSetter() {
            @Override
            public void set(int p) {
                gaH[0] = p;
                paintGrad.run();
            }
        }, new IntLabel() {
            @Override
            public String label(int p) {
                return "柱尖色相  " + p + "°";
            }
        }));
        gradBox.addView(slider("柱尖 · 饱和", 50, 160, gaS[0], new IntSetter() {
            @Override
            public void set(int p) {
                gaS[0] = p;
                paintGrad.run();
            }
        }, new IntLabel() {
            @Override
            public String label(int p) {
                return "柱尖饱和  " + p + "%";
            }
        }));
        gradBox.addView(slider("柱根 · 色相", 0, 359, gbH[0], new IntSetter() {
            @Override
            public void set(int p) {
                gbH[0] = p;
                paintGrad.run();
            }
        }, new IntLabel() {
            @Override
            public String label(int p) {
                return "柱根色相  " + p + "°";
            }
        }));
        gradBox.addView(slider("柱根 · 饱和", 50, 160, gbS[0], new IntSetter() {
            @Override
            public void set(int p) {
                gbS[0] = p;
                paintGrad.run();
            }
        }, new IntLabel() {
            @Override
            public String label(int p) {
                return "柱根饱和  " + p + "%";
            }
        }));
        paintGrad.run();

        // ---------------- 模式切换 ----------------
        final TextView tips = hint("");
        final Runnable applyVis = new Runnable() {
            @Override
            public void run() {
                singleBox.setVisibility(grad[0] ? View.GONE : View.VISIBLE);
                gradBox.setVisibility(grad[0] ? View.VISIBLE : View.GONE);
                tips.setText(grad[0]
                        ? "柱尖是第一个颜色，往下渐到第二个颜色；每根柱子都从自己的柱尖算起，\n"
                        + "所以高低不同的柱子会连成一条颜色起伏的带子。\n"
                        + "渐变模式下「单色」的色相/饱和不生效（两条路互斥）。\n"
                        + "点「确定」才会写进设置，关掉面板则保持原样。"
                        : "色相转一圈是整块变色的方向；饱和 100% 是原色，往下变灰、往上更艳。\n"
                        + "想让柱尖柱根各一个颜色，切到「双色渐变」。\n"
                        + "点「确定」才会写进设置，关掉面板则保持原样。");
            }
        };

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setPadding(0, dp(12), 0, dp(2));
        final TextView[] chips = new TextView[2];
        final String[] names = {"单色", "双色渐变"};
        for (int i = 0; i < 2; i++) {
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(12);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(11), 0, dp(11));
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) {
                lp2.leftMargin = dp(8);
            }
            t.setLayoutParams(lp2);
            final int idx = i;
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    grad[0] = idx == 1;
                    paintChips(chips, grad[0] ? 1 : 0);
                    applyVis.run();
                }
            });
            chips[i] = t;
            modeRow.addView(t);
        }
        paintChips(chips, grad[0] ? 1 : 0);
        applyVis.run();

        sh.box.addView(modeRow);
        sh.box.addView(singleBox);
        sh.box.addView(gradBox);
        sh.box.addView(tips);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(14), 0, 0);
        row.addView(normal("确定", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.get(MainActivity.this).edit()
                        .putInt(Prefs.K_HUE, hue[0])
                        .putInt(Prefs.K_SAT, sat[0])
                        .putBoolean(Prefs.K_GRAD_ON, grad[0])
                        .putInt(Prefs.K_GA_H, gaH[0]).putInt(Prefs.K_GA_S, gaS[0])
                        .putInt(Prefs.K_GB_H, gbH[0]).putInt(Prefs.K_GB_S, gbS[0])
                        .apply();
                sh.dlg.dismiss();
                Toast.makeText(MainActivity.this, grad[0] ? "双色渐变已应用" : "调色已应用",
                        Toast.LENGTH_SHORT).show();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView reset = normal("恢复原色", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.get(MainActivity.this).edit()
                        .putInt(Prefs.K_HUE, 0).putInt(Prefs.K_SAT, 100)
                        .putBoolean(Prefs.K_GRAD_ON, false).apply();
                sh.dlg.dismiss();
                Toast.makeText(MainActivity.this, "已恢复原色", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, -2, 1f);
        rlp2.leftMargin = dp(8);
        row.addView(reset, rlp2);
        sh.box.addView(row);
        sh.dlg.show();
    }

    /** 面板里用的 HSV → 颜色，映射跟 Scene.hsvToRgb 保持一致（同一个饱和曲线）。 */
    private int hsvColor(int hue, int sat) {
        float s2 = Math.min(1f, 0.25f + (sat - 50) / 160f);
        return android.graphics.Color.HSVToColor(new float[]{hue % 360f, s2, 0.95f});
    }

    /** 取色块用的深色版本，做左右渐变的中间段。 */
    private int blendToDark(int c) {
        int r = (int) (android.graphics.Color.red(c) * 0.35f);
        int g = (int) (android.graphics.Color.green(c) * 0.35f);
        int b = (int) (android.graphics.Color.blue(c) * 0.35f);
        return android.graphics.Color.rgb(r, g, b);
    }

    private void pickBackground() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_BG);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开相册：" + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private void pickMusic() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("audio/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);   // 多选
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开文件选择器：" + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private void grant(android.net.Uri u) {
        try {
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
        }
    }

    /** 再追加几首到已有列表后面（不清空原来的）。 */
    /**
     * 删除歌单里的曲目：列出来勾选，勾完点「删除所选」。
     * <p>删掉正在播的那首时会从头重新起（索引会错位，不做"接着播"的映射，免得串歌）；
     * 全删光就把音频来源切回麦克风，不然 LocalMusic 会一直报"播放列表是空的"。</p>
     */
    private void deleteMusic() {
        final java.util.List<String> list = Prefs.localList(this);
        if (list.isEmpty()) {
            Toast.makeText(this, "歌单是空的，先去选音频", Toast.LENGTH_SHORT).show();
            return;
        }
        final Sheet s = sheet("删除曲目", "勾选要删掉的，剩下的按原顺序继续循环");
        final boolean[] pick = new boolean[list.size()];
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            CheckBox cb = new CheckBox(this);
            cb.setText((i + 1) + ". " + nameOf(list.get(i)));
            cb.setTextColor(C_TEXT);
            cb.setTextSize(13);
            cb.setButtonTintList(tint(C_ACCENT, C_SUB));
            cb.setPadding(0, dp(6), 0, dp(6));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton b, boolean v) {
                    pick[idx] = v;
                }
            });
            s.box.addView(cb);
        }

        TextView all = new TextView(this);
        all.setText("全选 / 全不选");
        all.setTextColor(C_ACCENT);
        all.setTextSize(12);
        all.setPadding(0, dp(10), 0, 0);
        all.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean to = false;
                for (boolean b : pick) {
                    if (!b) {          // 只要还有没勾的就全勾上，否则全清
                        to = true;
                        break;
                    }
                }
                for (int i = 0; i < s.box.getChildCount(); i++) {
                    View c = s.box.getChildAt(i);
                    if (c instanceof CheckBox) ((CheckBox) c).setChecked(to);
                }
            }
        });
        s.box.addView(all);

        sheetButtons(s, "取消", null, "删除所选", new Runnable() {
            @Override
            public void run() {
                java.util.List<String> keep = new java.util.ArrayList<String>();
                int removed = 0;
                for (int i = 0; i < list.size(); i++) {
                    if (pick[i]) {
                        removed++;
                    } else {
                        keep.add(list.get(i));
                    }
                }
                if (removed == 0) {
                    Toast.makeText(MainActivity.this, "没有勾选任何曲目", Toast.LENGTH_SHORT).show();
                    return;
                }
                Prefs.setLocalList(MainActivity.this, keep);
                if (keep.isEmpty()) {
                    Prefs.setSrc(MainActivity.this, 1);   // 别让它去播一个空歌单
                    Toast.makeText(MainActivity.this, "歌单已清空，音频来源切回麦克风", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this,
                            "已删除 " + removed + " 首，剩 " + keep.size() + " 首", Toast.LENGTH_SHORT).show();
                }
                refreshUi();          // 来源 chips 可能要变，整页重拼一次
                updateLocalRow();
                restartCapture();
            }
        });

        s.dlg.show();    // sheet() 只搭壳不负责弹出，漏了这行就是"点删除没反应"
    }

    private void appendMusic() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("audio/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK_ADD);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开文件选择器：" + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private void updateLocalRow() {
        if (localName == null) {
            return;
        }
        java.util.List<String> list = Prefs.localList(this);
        if (list.isEmpty()) {
            localName.setText("当前文件：未选择（可一次选多首，按顺序循环）");
        } else {
            String first = nameOf(list.get(0));
            String playing = first;
            LocalMusic m = LocalEngine.get();
            if (m != null && m.size() > 0) {
                int idx = Math.min(m.index(), list.size() - 1);
                playing = nameOf(list.get(idx));
            }
            localName.setText("共 " + list.size() + " 首　正在播：" + playing
                    + (list.size() > 1 ? "　（放完自动下一首，最后回到第一首）" : ""));
        }
        if (localOutToggle != null) {
            localOutToggle.setText(Prefs.echoLocal(this) ? "外放：开" : "外放：关");
            localOutToggle.setTextColor(Prefs.echoLocal(this) ? C_OK : C_SUB);
        }
    }

    private String nameOf(String uri) {
        try {
            String last = android.net.Uri.decode(uri);
            int cut = Math.max(last.lastIndexOf('/'), last.lastIndexOf(':'));
            return cut >= 0 && cut + 1 < last.length() ? last.substring(cut + 1) : last;
        } catch (Throwable t) {
            return "音频";
        }
    }

    private void requestProjection() {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
        } catch (Throwable t) {
    /**
     * 开采集的统一入口：
     * <pre>
     *   src=3 → LocalEngine.start，顺带把歌曲列表刷出来
     *   src=2 → 先 requestProjection()，等用户点共享框拿到令牌再真起
     *   其他  → 直接 startService，服务内部再按 openChannel() 降级
     * </pre>
     * 任何一支失败都会落到 toast + 状态行，不会静默。
     */
            Toast.makeText(this, "打不开录屏授权：" + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_PERM && pendingAuto) {
            pendingAuto = false;
            askNextAfterRuntime();      // 接着弹录屏共享，再落到电池优化
            return;
        }
        if (req == REQ_PERM && Prefs.src(this) == 1) {
            boolean ok = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == 0;
            if (ok) {
                restartCapture();
            } else {
                Toast.makeText(this, "没给麦克风权限，用不了麦克风通道", Toast.LENGTH_LONG).show();
            }
            updateMode();
        }
    }

    private void startCapture() {
        if (Prefs.src(this) == 3) {              // 本地音乐不走 Service，直接本地解码
            boolean ok = LocalEngine.start(this);
            Toast.makeText(this, ok ? "本地音乐已开始（歌单循环）"
                    : "还没选音频文件", Toast.LENGTH_SHORT).show();
            updateMode();
            return;
        }
        Intent i = new Intent(this, AudioCaptureService.class);
        i.setAction(AudioCaptureService.ACTION_START);
        try {
            Prefs.setWantCapture(this, true);   // 开机广播只认这个标记
            startForegroundService(i);
            Toast.makeText(this, "已请求开始采集", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "启动采集失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private boolean isOursWallpaper() {
        try {
            WallpaperInfo info = WallpaperManager.getInstance(this).getWallpaperInfo();
            return info != null && getPackageName().equals(info.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void updateWallpaperState() {
        if (wpState == null) {
            return;
        }
        if (isOursWallpaper()) {
            wpState.setText("当前壁纸：✓ 堆顶频谱 已生效");
            wpState.setTextColor(C_OK);
        } else {
            wpState.setText("当前壁纸：✗ 还不是堆顶频谱");
            wpState.setTextColor(C_BAD);
        }
    }

    private void openWallpaperPicker() {
        pendingWp = true;
        ComponentName cn = new ComponentName(this, ReactorWallpaperService.class);
        try {
            Intent i = new Intent("android.service.wallpaper.CHANGE_LIVE_WALLPAPER");
            i.putExtra("android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT", cn);
            startActivity(i);
        } catch (Throwable t1) {
            try {
                startActivity(new Intent("android.service.wallpaper.LIVE_WALLPAPER_CHOOSER"));
            } catch (Throwable t2) {
                try {
                    startActivity(new Intent(Intent.ACTION_SET_WALLPAPER));
                } catch (Throwable t3) {
                    showGuide();
                }
            }
        }
    }

    private void openSystemWallpaperSettings() {
        String[][] targets = {
                {"com.miui.wallpaper", "com.miui.wallpaper.picker.LiveWallpaperPreviewActivity"},
                {"com.android.wallpaper", "com.android.wallpaper.picker.LiveWallpaperPreviewActivity"},
                {"com.miui.wallpaper", "com.miui.wallpaper.WallpaperSettingsActivity"}
        };
        for (String[] t : targets) {
            try {
                Intent i = new Intent();
    /**
     * 首次使用引导：讲清「通道怎么选」「为什么开机不一定自动」「模块是干什么的」三件事，
     * 用户后面反复问的问题基本都在这一页里，省得每次靠对话解释。
     */
                i.setComponent(new ComponentName(t[0], t[1]));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            startActivity(new Intent(Intent.ACTION_SET_WALLPAPER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t1) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS));
            } catch (Throwable t2) {
                showGuide();
            }
        }
    }

    private void showGuide() {
        if (isFinishing()) {
            return;
        }
        try {
            showNote("系统没接住这个请求", null,
                    "这台红米 HyperOS 拒绝了第三方直接设置动态壁纸，只能手动选一次：\n\n"
                            + "1. 打开 设置\n"
                            + "2. 进 壁纸与个性化 → 动态壁纸\n"
                            + "3. 在列表里找到「堆顶频谱」→ 应用\n\n"
                            + "设好之后回到这个 App，上面那行会变成绿色的「已生效」。",
                    "打开设置", new Runnable() {
                        @Override
                        public void run() {
                            openSystemWallpaperSettings();
                        }
                    }, "知道了", null);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        updatePermStates();
        if (req == REQ_BG) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                android.net.Uri u = data.getData();
                grant(u);           // 跨重启持续读取权限，否则下次开机背景就白了
                Prefs.get(this).edit().putString(Prefs.K_BG, u.toString()).apply();
                Toast.makeText(this, "背景已更换", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (req == REQ_PICK) {
            java.util.List<String> picked = new java.util.ArrayList<String>();
            if (res == RESULT_OK && data != null) {
                android.content.ClipData cd = data.getClipData();
                if (cd != null) {                        // 多选
                    for (int i = 0; i < cd.getItemCount(); i++) {
                        android.net.Uri u = cd.getItemAt(i).getUri();
                        if (u != null) {
                            picked.add(u.toString());
                            grant(u);
                        }
                    }
                } else if (data.getData() != null) {     // 单选
                    picked.add(data.getData().toString());
                    grant(data.getData());
                }
            }
            if (!picked.isEmpty()) {
                Prefs.setLocalList(this, picked);
                Prefs.setSrc(this, 3);
                updateLocalRow();
                Toast.makeText(this, "已加入 " + picked.size() + " 首，循环播放", Toast.LENGTH_SHORT).show();
                restartCapture();
            }
            return;
        }
        if (req == REQ_SAVE_ZIP) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                writeModuleZip(data.getData());
            }
            return;
        }
        if (req == REQ_PICK_ADD) {
            java.util.List<String> list = Prefs.localList(this);
            int added = 0;
            if (res == RESULT_OK && data != null) {
                android.content.ClipData cd = data.getClipData();
                if (cd != null) {
                    for (int i = 0; i < cd.getItemCount(); i++) {
                        android.net.Uri u = cd.getItemAt(i).getUri();
                        if (u != null && !list.contains(u.toString())) {
                            list.add(u.toString());
                            grant(u);
                            added++;
                        }
                    }
                } else if (data.getData() != null) {
                    if (!list.contains(data.getData().toString())) {
                        list.add(data.getData().toString());
                        grant(data.getData());
                        added++;
                    }
                }
            }
            if (added > 0) {
                Prefs.setLocalList(this, list);
                updateLocalRow();
                Toast.makeText(this, "又加入 " + added + " 首，现在共 " + list.size() + " 首", Toast.LENGTH_SHORT).show();
                restartCapture();
            }
            return;
        }
        if (req == REQ_PROJECTION) {
            if (res == RESULT_OK && data != null) {
                AudioCaptureService.projectionData = data;
                AudioCaptureService.projectionResult = res;
                startCapture();
            } else {
                Toast.makeText(this, "已取消授权", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        PermCenter.invalidate();   // 从手机管家/系统设置回来，权限可能变了，缓存作废
        updateMode();
        updateWallpaperState();
        if (pendingWp) {
            pendingWp = false;
            if (!isOursWallpaper()) {
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing() && !isOursWallpaper()) {
                            showGuide();
                        }
                    }
                }, 900L);
            }
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}