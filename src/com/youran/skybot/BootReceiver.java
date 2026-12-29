package com.youran.skybot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启（可选开关，默认关）：用户在数据页保活区打开后，
 * 手机重启完成自动拉起 Bot 服务器前台服务。
 * 厂商系统可能拦截后台启动前台服务，失败不崩；打开 App 不自动启动，需手动点启动。
 */
public class BootReceiver extends BroadcastReceiver {
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) return;
        Core core = Core.get(context);
        if (!core.cfgB("bootStart", false)) return;
        core.setDesiredRunning(true);
        try {
            Intent i = new Intent(context, BotService.class);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
            else context.startService(i);
            core.log("开机自启：已拉起 Bot 服务器");
        } catch (Exception e) {
            core.log("开机自启被系统拦截（打开 App 后手动点启动）："
                    + e.getMessage());
        }
    }
}
