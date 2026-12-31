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
    // 启停串行工作线程：core.start/stop 含插件扫描、端口绑定、连接关闭，
    // 绝不在主线程同步跑（主线程卡死会被系统杀进程，START_STICKY 又拉起，
    // 表现为启动就重启、关闭还重启的循环）。
    static final java.util.concurrent.ExecutorService WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    static volatile int generation = 0;

    public IBinder onBind(Intent i) { return null; }

    public int onStartCommand(Intent intent, int flags, int startId) {
        Core core = Core.get(this);
        if (!core.desiredRunning()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, buildNotification(core));
        applyWakeLock(core);
        final int gen = ++generation;
        WORKER.execute(new Runnable() {
            public void run() {
                Core c = Core.get(BotService.this);
                if (gen != generation || !c.desiredRunning()) return;
                try {
                    c.start();
                } catch (Throwable t) {
                    // 启动失败清掉期望状态并停服务，不让粘性服务反复拉起崩溃循环
                    c.log("服务启动失败，已停止自动重启（中文提示：看日志上一行原因，"
                            + "修好后手动点启动）：" + t);
                    c.setDesiredRunning(false);
                    try { stopForeground(true); } catch (Exception ignored) {}
                    stopSelf();
                    return;
                }
                if (gen != generation) return;
                try {
                    NotificationManager nm = (NotificationManager)
                            getSystemService(NOTIFICATION_SERVICE);
                    nm.notify(1, buildNotification(c));
                } catch (Exception ignored) {}
            }
        });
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
                if (!core.desiredRunning()) { refreshing = false; return; }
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
        generation++;
        // 与启动任务同一串行队列：先启动完再停，或先停完再启动，顺序不乱；
        // 不在主线程同步停连接/插件，避免关闭时卡死被杀又被拉起。
        WORKER.execute(new Runnable() {
            public void run() {
                try { Core.get(BotService.this).stop(); }
                catch (Throwable ignored) {}
            }
        });
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
