package com.az3.reactorwall;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机广播。
 *
 * 只做一件事：如果上次是用户自己让采集开着的、而且通道是麦克风，就在开机后试着拉起一次。
 * 整机混音要 root 模块先加载、录屏要重新点授权、本地音乐不涉及采集，这三种都不在开机时碰。
 *
 * Android 12+ 从后台起麦克风前台服务本来就可能被拦，所以这里把异常全吃掉：
 * 起不来就不起，用户点开 App 时再补，绝不弹框、不崩。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent i) {
        if (c == null || i == null) return;
        String a = i.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)) {
            return;
        }
        try {
            if (!Prefs.wantCapture(c)) return;   // 用户主动停过，就别自作主张
            if (Prefs.src(c) != 1) return;       // 只有麦克风通道能在开机时无授权起
            Intent s = new Intent(c, AudioCaptureService.class);
            s.setAction(AudioCaptureService.ACTION_START);
            c.startForegroundService(s);
        } catch (Throwable ignored) {
        }
    }
}
