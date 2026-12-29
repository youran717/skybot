package com.youran.skybot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

/**
 * 开机自启动（系统设置「运行与保活」里的开关，默认关，状态持久化在
 * cfg bootStart）：开关打开时，手机重启完成（BOOT_COMPLETED）自动拉起
 * Bot 前台服务，Core.start() 恢复各机器人连接；悬浮球此前开着也一并恢复。
 * 开关关着时开机什么都不启动。
 * vivo 等厂商还要在系统里放行自启动（设置 → 应用 → Sky Bot → 自启动 /
 * 后台高耗电），没放行时广播可能根本送不到，或后台启动前台服务被拦截；
 * 失败只记日志不崩，打开 App 后手动点启动即可。
 */
public class BootReceiver extends BroadcastReceiver {
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        boolean replaced = Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                && !replaced) return;
        Core core = Core.get(context);
        if (replaced) {
            // 应用内更新装完：此前在运行就自动拉起服务恢复连接，
            // 并尝试打开 App（被系统拦就等用户点开，服务照常恢复）。
            core.log("SkyBOT 已更新安装完成");
            if (core.desiredRunning() || core.cfgB("bootStart", false)) {
                try {
                    Intent i = new Intent(context, BotService.class);
                    if (Build.VERSION.SDK_INT >= 26)
                        context.startForegroundService(i);
                    else context.startService(i);
                    core.log("更新后自动重启：已拉起 Bot 服务恢复连接");
                } catch (Exception e) {
                    core.log("更新后自动拉起被系统拦截（中文提示：打开 App "
                            + "手动点启动即可）：" + e.getMessage());
                }
            }
            try {
                Intent open = new Intent(context, MainActivity.class);
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(open);
            } catch (Exception ignored) {}
            return;
        }
        if (!core.cfgB("bootStart", false)) return;
        core.setDesiredRunning(true);
        try {
            Intent i = new Intent(context, BotService.class);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
            else context.startService(i);
            core.log("开机自启动：已拉起 Bot 服务器，正在恢复机器人连接");
        } catch (Exception e) {
            core.log("开机自启动被系统拦截（中文提示：请到设置 → 应用 → Sky Bot "
                    + "打开自启动和后台高耗电，或打开 App 后手动点启动）："
                    + e.getMessage());
            return;
        }
        // 悬浮球此前开着就一并恢复，失败不影响机器人服务
        try {
            if (core.cfgB("floatEnabled", false)
                    && Settings.canDrawOverlays(context)) {
                Intent f = new Intent(context, FloatService.class);
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(f);
                else context.startService(f);
            }
        } catch (Exception e) {
            core.log("开机自启动：悬浮球恢复失败（机器人服务不受影响）："
                    + e.getMessage());
        }
    }
}
