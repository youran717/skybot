package com.youran.skybot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/**
 * 悬浮窗保活小球（独立前台服务，和机器人服务分开）：
 * - 小球用当前个性化头像（自定义图 / 默认 logo / 预置文字头像），可拖动、松手贴边，
 *   位置持久化；右下角状态点：绿=服务运行中，灰=已关闭。
 * - 点小球开菜单：显示连接状态，可启动 / 重启 / 关闭机器人、回到 App。
 *   关闭机器人服务时小球保留（灰点），点小球就能重新启动；
 *   只有在 App 里关掉「悬浮窗」开关才移除小球。
 * - 自己挂一条低打扰常驻通知保活；但厂商系统仍可能杀后台，
 *   文案不承诺绝对不被杀，需配合通知 / 电池 / 自启动权限。
 * - 菜单深浅色与 App 共用 ThemePalette，三档切换后一秒内同步重绘。
 */
public class FloatService extends Service {
    public static volatile boolean running = false;

    WindowManager wm;
    FrameLayout ball;
    ImageView ballAvatar;
    TextView ballText;
    View ballDot;
    LinearLayout menu;
    TextView menuStatus;
    Button btnStart, btnRestart, btnStop;
    WindowManager.LayoutParams ballLp, menuLp;
    Handler handler = new Handler(Looper.getMainLooper());
    boolean ticking = false;
    boolean confirmStop = false;
    String lastSignature = "";
    ThemePalette pal;

    public IBinder onBind(Intent i) { return null; }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    public int onStartCommand(Intent intent, int flags, int startId) {
        Core core = Core.get(this);
        if (!core.cfgB("floatEnabled", false) || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(2, buildNotification(core));
        if (ball == null) {
            if (!showBall(core)) { stopSelf(); return START_NOT_STICKY; }
        }
        running = true;
        refresh(core, true);
        startTick();
        return START_STICKY;
    }

    Notification buildNotification(Core core) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    "float", "悬浮窗保活", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent pi = new Intent(this, MainActivity.class);
        pi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(
                this, 2, pi, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "float") : new Notification.Builder(this);
        int icon = getResources().getIdentifier("ic_launcher", "mipmap", getPackageName());
        return b.setContentTitle(core.botName() + " 悬浮窗运行中")
                .setContentText("点小球可启动 / 关闭机器人；关闭机器人后小球保留，方便重新启动")
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.sym_def_app_icon)
                .setContentIntent(pending).setOngoing(true).build();
    }

    GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius));
        return g;
    }

    boolean showBall(Core core) {
        pal = ThemePalette.load(this, core);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ball = new FrameLayout(this);
        ball.setElevation(dp(6));
        ballAvatar = new ImageView(this);
        ballAvatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ballText = new TextView(this);
        ballText.setTextColor(0xFFFFFFFF);
        ballText.setTextSize(22);
        ballText.setTypeface(Typeface.DEFAULT_BOLD);
        ballText.setGravity(Gravity.CENTER);
        ball.addView(ballAvatar, new FrameLayout.LayoutParams(-1, -1));
        ball.addView(ballText, new FrameLayout.LayoutParams(-1, -1));
        ballDot = new View(this);
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(14), dp(14));
        dotLp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
        ball.addView(ballDot, dotLp);

        ballLp = new WindowManager.LayoutParams(dp(56), dp(56),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        ballLp.gravity = Gravity.TOP | Gravity.LEFT;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        ballLp.x = clamp(core.cfgI("floatX", sw - dp(68)), 0, Math.max(0, sw - dp(56)));
        ballLp.y = clamp(core.cfgI("floatY", dp(220)), 0, Math.max(0, sh - dp(56)));
        ball.setOnTouchListener(new BallTouch());
        try {
            wm.addView(ball, ballLp);
        } catch (Exception e) {
            core.log("悬浮窗打开失败（中文提示：悬浮窗权限可能已被收回）: " + e.getMessage());
            ball = null;
            return false;
        }
        return true;
    }

    class BallTouch implements View.OnTouchListener {
        float downX, downY;
        int startX, startY;
        long downAt;
        boolean moved;
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX(); downY = e.getRawY();
                    startX = ballLp.x; startY = ballLp.y;
                    downAt = System.currentTimeMillis();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (e.getRawX() - downX);
                    int dy = (int) (e.getRawY() - downY);
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true;
                    if (moved) {
                        int sw = getResources().getDisplayMetrics().widthPixels;
                        int sh = getResources().getDisplayMetrics().heightPixels;
                        ballLp.x = clamp(startX + dx, 0, sw - dp(56));
                        ballLp.y = clamp(startY + dy, 0, sh - dp(56));
                        try { wm.updateViewLayout(ball, ballLp); } catch (Exception ignored) {}
                        if (menu != null) positionMenu();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (!moved && System.currentTimeMillis() - downAt < 500) {
                        toggleMenu();
                    } else {
                        snapToEdge();
                    }
                    return true;
            }
            return false;
        }
    }

    int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    void snapToEdge() {
        final int sw = getResources().getDisplayMetrics().widthPixels;
        final int from = ballLp.x;
        final int to = (from + dp(28) < sw / 2) ? dp(6) : sw - dp(62);
        final long t0 = System.currentTimeMillis();
        handler.post(new Runnable() {
            public void run() {
                float f = Math.min(1f, (System.currentTimeMillis() - t0) / 220f);
                ballLp.x = from + (int) ((to - from) * (1 - (1 - f) * (1 - f)));
                try { wm.updateViewLayout(ball, ballLp); } catch (Exception ignored) {}
                if (menu != null) positionMenu();
                if (f < 1f) handler.postDelayed(this, 16);
                else savePos();
            }
        });
    }

    void savePos() {
        Core core = Core.get(this);
        core.setCfg("floatX", String.valueOf(ballLp.x));
        core.setCfg("floatY", String.valueOf(ballLp.y));
    }

    void toggleMenu() {
        if (menu != null) closeMenu();
        else openMenu();
    }

    void openMenu() {
        Core core = Core.get(this);
        pal = ThemePalette.load(this, core);
        confirmStop = false;
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = round(pal.card, 18);
        bg.setStroke(dp(1), pal.line);
        menu.setBackground(bg);
        menu.setElevation(dp(8));
        menu.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout avBox = new FrameLayout(this);
        ImageView av = new ImageView(this);
        av.setScaleType(ImageView.ScaleType.CENTER_CROP);
        TextView avText = new TextView(this);
        avText.setTextColor(0xFFFFFFFF);
        avText.setTextSize(16);
        avText.setTypeface(Typeface.DEFAULT_BOLD);
        avText.setGravity(Gravity.CENTER);
        avBox.addView(av, new FrameLayout.LayoutParams(-1, -1));
        avBox.addView(avText, new FrameLayout.LayoutParams(-1, -1));
        applyAvatar(core, av, avText, 40);
        head.addView(avBox, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(10), 0, 0, 0);
        TextView name = new TextView(this);
        name.setText(core.botName());
        name.setTextSize(16);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(pal.ink);
        titles.addView(name);
        menuStatus = new TextView(this);
        menuStatus.setTextSize(12);
        menuStatus.setTextColor(pal.muted);
        titles.addView(menuStatus);
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        Button close = menuBtn("收起", false);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeMenu(); }
        });
        head.addView(close);
        menu.addView(head);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(10), 0, 0);
        btnStart = menuBtn("启动", true);
        btnRestart = menuBtn("重启", false);
        btnStop = menuBtn("关闭", false);
        btnStart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startBot(); }
        });
        btnRestart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restartBot(); }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!confirmStop) {
                    confirmStop = true;
                    btnStop.setText("确认关闭");
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            confirmStop = false;
                            if (btnStop != null) btnStop.setText("关闭");
                        }
                    }, 3000);
                } else {
                    confirmStop = false;
                    stopBot();
                }
            }
        });
        row1.addView(btnStart, new LinearLayout.LayoutParams(0, -2, 1));
        row1.addView(spacer(8));
        row1.addView(btnRestart, new LinearLayout.LayoutParams(0, -2, 1));
        row1.addView(spacer(8));
        row1.addView(btnStop, new LinearLayout.LayoutParams(0, -2, 1));
        menu.addView(row1);

        Button back = menuBtn("回到 App", false);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeMenu();
                Intent i = new Intent(FloatService.this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                try { startActivity(i); } catch (Exception ignored) {}
            }
        });
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-1, -2);
        backLp.setMargins(0, dp(8), 0, 0);
        menu.addView(back, backLp);

        TextView note = new TextView(this);
        note.setText("关闭机器人后小球会保留，点小球可重新启动；"
                + "要移除小球，在 App 数据页关掉悬浮窗开关。");
        note.setTextSize(11);
        note.setTextColor(pal.muted);
        note.setPadding(0, dp(8), 0, 0);
        menu.addView(note);

        menuLp = new WindowManager.LayoutParams(dp(264), -2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        menuLp.gravity = Gravity.TOP | Gravity.LEFT;
        positionMenu();
        menu.setAlpha(0f);
        try {
            wm.addView(menu, menuLp);
            menu.animate().alpha(1f).setDuration(180).start();
        } catch (Exception e) {
            menu = null;
            return;
        }
        refresh(core, true);
    }

    View spacer(int w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(w), 1));
        return v;
    }

    Button menuBtn(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTextColor(primary ? 0xFFFFFFFF : pal.accentText);
        b.setBackground(round(primary ? pal.accent : pal.accentSoft, 12));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setMinHeight(dp(42));
        return b;
    }

    void positionMenu() {
        if (menu == null || menuLp == null) return;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int mw = dp(264), mh = dp(264);
        int x = ballLp.x + dp(28) < sw / 2 ? ballLp.x + dp(62) : ballLp.x - mw - dp(6);
        int y = clamp(ballLp.y - dp(40), dp(8), Math.max(dp(8), sh - mh - dp(8)));
        menuLp.x = clamp(x, dp(6), Math.max(dp(6), sw - mw - dp(6)));
        menuLp.y = y;
        try { if (menu.getParent() != null) wm.updateViewLayout(menu, menuLp); }
        catch (Exception ignored) {}
    }

    void closeMenu() {
        if (menu != null) {
            try { wm.removeView(menu); } catch (Exception ignored) {}
            menu = null;
            menuStatus = null;
            btnStart = btnRestart = btnStop = null;
            confirmStop = false;
        }
    }

    // ---------- 启停（与首页三键同一套语义） ----------
    void startBot() {
        Core core = Core.get(this);
        core.setDesiredRunning(true);
        try {
            Intent i = new Intent(this, BotService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Exception e) {
            core.log("悬浮窗启动服务失败: " + e.getMessage());
        }
        refreshLater();
    }

    void restartBot() {
        Core core = Core.get(this);
        core.setDesiredRunning(true);
        try { stopService(new Intent(this, BotService.class)); } catch (Exception ignored) {}
        handler.postDelayed(new Runnable() {
            public void run() { startBot(); }
        }, 700);
        refreshLater();
    }

    void stopBot() {
        final Core core = Core.get(this);
        core.setDesiredRunning(false);
        try { stopService(new Intent(this, BotService.class)); } catch (Exception ignored) {}
        handler.postDelayed(new Runnable() {
            public void run() {
                if (core.running) core.stop();
                refresh(core, true);
            }
        }, 400);
        refreshLater();
    }

    void refreshLater() {
        handler.postDelayed(new Runnable() {
            public void run() { refresh(Core.get(FloatService.this), true); }
        }, 900);
    }

    // ---------- 状态同步 ----------
    String signature(Core core) {
        File f = new File(getFilesDir(), "avatar.png");
        return ThemePalette.modeOf(core) + "|" + core.cfg("themeColor", "blue")
                + "|" + ThemePalette.systemDark(this)
                + "|" + core.cfg("avatarMode", "default")
                + "|" + core.cfg("avatarPreset", "0")
                + "|" + core.cfgB("avatarCircle", true)
                + "|" + (f.exists() ? f.lastModified() : 0)
                + "|" + core.botName();
    }

    void startTick() {
        if (ticking) return;
        ticking = true;
        handler.postDelayed(new Runnable() {
            public void run() {
                Core core = Core.get(FloatService.this);
                if (!core.cfgB("floatEnabled", false)) {
                    ticking = false;
                    stopSelf();
                    return;
                }
                refresh(core, false);
                handler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    void refresh(Core core, boolean force) {
        if (ball == null) return;
        String sig = signature(core);
        if (force || !sig.equals(lastSignature)) {
            lastSignature = sig;
            pal = ThemePalette.load(this, core);
            applyAvatar(core, ballAvatar, ballText, 56);
            if (menu != null) {
                // 主题 / 头像变了：菜单按新变量重开，保持打开状态
                closeMenu();
                openMenu();
                return;
            }
        }
        GradientDrawable dot = round(core.running ? pal.success : pal.muted, 999);
        dot.setStroke(dp(2), pal.card);
        ballDot.setBackground(dot);
        if (menu != null && menuStatus != null) {
            menuStatus.setText(core.running
                    ? "运行中 · " + core.connectionSummary()
                    : "已关闭 · 点启动重新连接");
            if (btnStart != null) {
                btnStart.setEnabled(!core.running);
                btnStart.setAlpha(core.running ? 0.45f : 1f);
                btnRestart.setEnabled(core.running);
                btnRestart.setAlpha(core.running ? 1f : 0.45f);
                btnStop.setEnabled(core.running);
                btnStop.setAlpha(core.running ? 1f : 0.45f);
                if (!confirmStop) btnStop.setText("关闭");
            }
        }
    }

    void applyAvatar(Core core, ImageView img, TextView text, int sizeDp) {
        if (img == null) return;
        boolean circle = core.cfgB("avatarCircle", true);
        final int radius = circle ? dp(sizeDp) / 2 : dp(14);
        img.setClipToOutline(true);
        img.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        String mode = core.cfg("avatarMode", "default");
        File f = new File(getFilesDir(), "avatar.png");
        Bitmap bmp = null;
        if ("custom".equals(mode) && f.exists()) {
            bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
        } else if ("default".equals(mode)) {
            int id = getResources().getIdentifier("logo", "drawable", getPackageName());
            if (id != 0) bmp = BitmapFactory.decodeResource(getResources(), id);
        }
        if (bmp != null) {
            img.setImageBitmap(bmp);
            img.setBackground(round(pal.accent, circle ? 999 : 14));
            if (text != null) text.setVisibility(View.GONE);
            return;
        }
        img.setImageBitmap(null);
        String[][] presets = {{"云", "blue"}, {"鲸", "purple"}, {"星", "orange"}, {"猫", "green"}};
        int idx = 0;
        try { idx = Integer.parseInt(core.cfg("avatarPreset", "0")); }
        catch (Exception ignored) {}
        if (idx < 0 || idx >= presets.length) idx = 0;
        if ("preset".equals(mode)) {
            int c = "purple".equals(presets[idx][1]) ? 0xFF7B6CF0
                    : "orange".equals(presets[idx][1]) ? 0xFFFF9F43
                    : "green".equals(presets[idx][1]) ? 0xFF2FBF9B : pal.accent;
            img.setBackground(round(c, circle ? 999 : 14));
            if (text != null) {
                text.setVisibility(View.VISIBLE);
                text.setText(presets[idx][0]);
            }
        } else {
            img.setBackground(round(pal.accent, circle ? 999 : 14));
            String name = core.botName();
            if (text != null) {
                text.setVisibility(View.VISIBLE);
                text.setText(name.length() > 0 ? name.substring(0, 1) : "S");
            }
        }
    }

    public void onDestroy() {
        running = false;
        ticking = false;
        handler.removeCallbacksAndMessages(null);
        closeMenu();
        if (ball != null) {
            try { wm.removeView(ball); } catch (Exception ignored) {}
            ball = null;
        }
        super.onDestroy();
    }
}
