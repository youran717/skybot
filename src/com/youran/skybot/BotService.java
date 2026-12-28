package com.youran.skybot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * 前台保活服务。语义：
 * - 启动：MainActivity 先把 desiredRunning 置 true 再 startService，
 *   这里拉起 Core（适配器/插件/调度）并挂常驻通知。
 * - 关闭：MainActivity 置 desiredRunning=false 并 stopService，
 *   onDestroy 停 Core 全部连接（保留配置与登录态），通知消失。
 * - 系统杀进程后 START_STICKY 拉起时，若用户已关闭（desiredRunning=false）
 *   直接 stopSelf，不掩盖关闭状态。
 * 通知标题用机器人名字，正文显示三路连接状态，定期刷新。
 * WakeLock 默认开（cfg wakeLock），App 里可关；关后下一次 onStartCommand 立即释放。
 */
public class BotService extends Service {
    PowerManager.WakeLock lock;
    Handler handler = new Handler(Looper.getMainLooper());
    boolean refreshing = false;

    public IBinder onBind(Intent i) { return null; }

    public int onStartCommand(Intent intent, int flags, int startId) {
        Core core = Core.get(this);
        if (!core.desiredRunning()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, buildNotification(core));
        applyWakeLock(core);
        core.start();
        // core.start 后再刷一次通知，让状态从「启动中」变「运行中」
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(1, buildNotification(core));
        } catch (Exception ignored) {}
        startRefresh();
        return START_STICKY;
    }

    void applyWakeLock(Core core) {
        try {
            if (core.cfgB("wakeLock", true)) {
                if (lock == null) {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "skybot:lock");
                    lock.setReferenceCounted(false);
                }
                if (!lock.isHeld()) lock.acquire();
            } else if (lock != null && lock.isHeld()) {
                lock.release();
            }
        } catch (Exception ignored) {}
    }

    Notification buildNotification(Core core) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    "bot", core.botName(), NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent pi = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(
                this, 0, pi, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "bot") : new Notification.Builder(this);
        int icon = getResources().getIdentifier("ic_launcher", "mipmap", getPackageName());
        return b.setContentTitle(core.botName() + (core.running ? " 运行中" : " 启动中"))
                .setContentText(core.connectionSummary())
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.sym_def_app_icon)
                .setContentIntent(pending).setOngoing(true).build();
    }

    void startRefresh() {
        if (refreshing) return;
        refreshing = true;
        handler.postDelayed(new Runnable() {
            public void run() {
                Core core = Core.get(BotService.this);
                if (!core.desiredRunning() || !core.running) { refreshing = false; return; }
                try {
                    NotificationManager nm = (NotificationManager)
                            getSystemService(NOTIFICATION_SERVICE);
                    nm.notify(1, buildNotification(core));
                    applyWakeLock(core);
                } catch (Exception ignored) {}
                handler.postDelayed(this, 30000);
            }
        }, 30000);
    }

    public void onDestroy() {
        refreshing = false;
        handler.removeCallbacksAndMessages(null);
        Core.get(this).stop();
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
