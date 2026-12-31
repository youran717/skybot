package com.youran.skybot;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.DialogInterface;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.nayuki.qrcodegen.QrCode;

/**
 * Sky Bot 主界面：照 AstrBot 面板版式——无底栏，左抽屉分组（系统：总览/机器人/模型提供商/插件/配置文件/数据与日志；
 * 扩展功能：人格设定/知识库/未来任务；底部系统设置），右上「选项」菜单（试聊/主题/检查更新/修改账户/锁定）。
 * 图标统一用 res/drawable 矢量图标 + 文字标签，不用符号/表情当 UI 图标。
 * 未实现的功能明确标「计划」，按钮只打开说明，不假装完成。
 */
public class MainActivity extends Activity {
    Core core;
    LinearLayout pageBox;
    ScrollView scroll;
    TextView subtitleView;
    // 页索引：0总览 1机器人 2人格设定 3配置文件 4插件 5试聊(选项菜单进) 6数据与日志 7系统设置
    //         8模型提供商 9知识库 10未来任务（抽屉顺序照 AstrBot，不等于索引顺序）
    static final String[] PAGE_NAMES = {"总览","机器人","人格设定","配置文件","插件","试聊",
            "数据与日志","系统设置","模型提供商","知识库","未来任务","更新"};
    FrameLayout root;
    View drawerMask;
    PopupWindow optionsPopup;
    LinearLayout drawer;
    TextView titleView;
    boolean drawerOpen = false;
    int drawerWidthDp = 300; // 0.2.2：按屏宽取 min(320dp, 84%)，照预览抽屉比例
    boolean appEntered = false;
    boolean pendingFloatEnable = false;
    boolean pendingPermissionRefresh = false;
    // 首次流程 / 解锁屏状态（系统深浅变化时按当前屏重绘）
    String screenName = "splash";
    int introPage = 0;
    boolean introReplay = false; // 设置里复看介绍：看完回原页，不清数据
    int introReturnTab = 7; // 系统设置
    EditText acctUserInput, acctPwInput, acctPw2Input, unlockPwInput;
    CheckBox[] agreeBoxes = new CheckBox[3];
    int unlockFails = 0;
    int tab = 0;
    // 每页滚动位置：切页/刷新/主题切换回来不回顶
    final int[] tabScrollY = new int[12];
    boolean pageBuilt = false;
    // 首页动态控件引用（局部刷新用，不整页重绘）
    TextView homeCtlTitle, homeCtlTag, homeCtlDesc;
    Button homeStartBtn, homeRestartBtn, homeStopBtn;
    TextView homeConnectedVal, homeTodayVal, homeExtVal, homeUptimeVal;
    int extPane = 0;
    String lastQrContent = "";
    int tickCount = 0;
    String pendingAnchor = null;
    final Map<String, View> anchors = new HashMap<String, View>();
    Handler handler = new Handler(Looper.getMainLooper());

    // 主题变量（ThemePalette 计算，五页/抽屉/启动页/弹窗共用；切换整树重绘）
    ThemePalette pal;
    int ACCENT, ACCENT_DARK, ACCENT_SOFT, INK, MUTED, LINE, CARD, INPUT_BG, BG1, BG2;
    float fontScale = 1f;
    boolean dark = false;

    static final int REQ_AVATAR = 41, REQ_EXPORT = 42, REQ_IMPORT = 43, REQ_BOT_AVATAR = 44,
            REQ_PLUGIN_IMPORT = 45, REQ_ASTRBOT_EXPORT = 46, REQ_ASTRBOT_IMPORT = 47;
    int platformPane = 0; // 0全部机器人 1人设库 2配置文件
    final java.util.Set<String> expandedBots = new java.util.HashSet<String>();
    final java.util.Set<String> expandedPersonas = new java.util.HashSet<String>();
    final java.util.Set<String> expandedConfigs = new java.util.HashSet<String>();
    String pendingBotAvatarId = "";
    String pendingAstrBotExport = ""; boolean pendingAstrBotSecrets = false;
    // AstrBot 式页面状态：选择器当前项 + 各页横向标签
    String selectedBotId = "", selectedConfigId = "", selectedProviderId = "";
    int providerTab = 0;      // 0对话 1识图 2生图 3语音转文字 4文字转语音 5重排
    LinearLayout pluginFabView;  // 插件页右下角悬浮按钮（刷新 + 加号导入）
    int pluginTab = 0;        // 0已安装 1插件市场
    String marketSearchText = ""; // 市场搜索词（切页保留）
    int dataTab = 0;          // 0统计 1对话 2日志 3追踪
    TextView liveLogView, liveTraceView;
    ScrollView liveLogScroll, liveTraceScroll;
    String liveLogText = "", liveTraceText = "", liveDataSig = "";
    boolean livePolling = false;
    final Runnable livePoll = new Runnable() {
        public void run() {
            if (tab != 6) { livePolling = false; return; }
            try {
                if (dataTab == 2 && liveLogView != null && liveLogView.getParent() != null) {
                    String now = logsText(120);
                    if (!now.equals(liveLogText)) {
                        final ScrollView ls = liveLogScroll;
                        boolean nearBottom = ls == null || ls.getChildAt(0) == null
                            || ls.getScrollY() + ls.getHeight()
                               >= ls.getChildAt(0).getHeight() - dp(80);
                        liveLogText = now;
                        liveLogView.setText(now);
                        if (nearBottom) handler.post(new Runnable() {
                            public void run() { if (ls != null) ls.fullScroll(View.FOCUS_DOWN); }
                        });
                    }
                } else if (dataTab == 3 && liveTraceView != null && liveTraceView.getParent() != null) {
                    String now = tracesText();
                    if (!now.equals(liveTraceText)) {
                        final ScrollView ts = liveTraceScroll;
                        boolean nearBottom = ts == null || ts.getChildAt(0) == null
                            || ts.getScrollY() + ts.getHeight()
                               >= ts.getChildAt(0).getHeight() - dp(80);
                        liveTraceText = now;
                        liveTraceView.setText(now);
                        if (nearBottom) handler.post(new Runnable() {
                            public void run() { if (ts != null) ts.fullScroll(View.FOCUS_DOWN); }
                        });
                    }
                } else if (dataTab == 0 || dataTab == 1) {
                    String sig = core.todayMsg.get() + "/" + core.tokenTodayTotal() + "/"
                        + core.sessionList().size() + "/" + core.messages.size() + "/" + core.running;
                    if (!liveDataSig.isEmpty() && !sig.equals(liveDataSig)) {
                        liveDataSig = sig;
                        refreshCurrentPreservingScroll();
                    } else liveDataSig = sig;
                }
            } catch (Exception ignored) {}
            handler.postDelayed(this, 1000);
        }
    };
    void startLivePoll() {
        if (livePolling) return;
        livePolling = true;
        handler.postDelayed(livePoll, 1000);
    }
    // 日志/追踪独立滚动区：固定高度内上下滑看旧日志，不被外层页面滚动和文字选中吃掉手势
    ScrollView logScroller(TextView v) {
        v.setTextIsSelectable(false);
        v.setFocusable(false);
        final ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setNestedScrollingEnabled(true);
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollbarFadingEnabled(false);
        sv.addView(v, new ScrollView.LayoutParams(-1, -2));
        sv.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, android.view.MotionEvent e) {
                if (view.getParent() != null)
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                return false;
            }
        });
        sv.post(new Runnable() {
            public void run() { sv.fullScroll(View.FOCUS_DOWN); }
        });
        return sv;
    }
    int configTab = 0;        // 0 AI 1平台与消息 2访问控制 3插件
    FrameLayout pluginPanelOverlay; // 插件 pages 面板全屏层（WebView），null=没打开
    // ---- 动画状态 ----
    LinearLayout drawerBox;          // 抽屉内容（菜单项错峰入场）
    View optionsMenuView;            // 选项菜单内容（关闭反向动画）
    int dialogOpenCount = 0;         // 有弹窗时提示走系统 Toast（不被弹窗挡住）
    LinearLayout toastBanner;        // 自制提示条（滑入/滑出）
    TextView toastBannerText;
    Runnable toastHideRunnable;
    boolean animateStatsNext = false; // 切页时统计数字 count-up（同页刷新不重播）
    boolean themeAnimating = false;   // 主题切换时顶栏图标旋转过渡
    int lastIntroPage = -1;           // 介绍页方向感知滑动
    final Map<String, Integer> segmentPrev = new HashMap<String, Integer>();
    android.animation.ValueAnimator downloadProgressAnim;
    WebView pluginPanelWeb;
    String taskQuery = "";

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }


    // ================= 动画工具（只用 alpha/translation/scale/rotation） =================
    // 时长 120-350ms；入场 Decelerate、回弹 Overshoot 适度；不阻塞点击。
    final android.view.animation.DecelerateInterpolator DECEL =
            new android.view.animation.DecelerateInterpolator(1.6f);
    final android.view.animation.OvershootInterpolator OVERSHOOT =
            new android.view.animation.OvershootInterpolator(1.6f);

    /** 统一按压反馈：按下轻缩+变淡，松开弹性回弹。返回 false 不吃点击/滚动。 */
    void pressFeedback(final View v, final float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            float baseAlpha = 1f;
            public boolean onTouch(View view, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    baseAlpha = view.getAlpha();
                    view.animate().cancel();
                    view.animate().scaleX(pressedScale).scaleY(pressedScale)
                            .alpha(baseAlpha * 0.82f)
                            .setDuration(90).setInterpolator(DECEL).start();
                } else if (a == MotionEvent.ACTION_UP
                        || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).alpha(baseAlpha)
                            .setDuration(180).setInterpolator(OVERSHOOT).start();
                }
                return false;
            }
        });
    }
    void pressFeedback(View v) { pressFeedback(v, 0.97f); }

    /** 给页面里所有可点行/卡片补按压反馈（按钮/开关/输入框自带，跳过）。 */
    void addPressFeedbackRecursive(View v, int depth, int[] budget) {
        if (v == null || depth > 6 || budget[0] <= 0) return;
        budget[0]--;
        if (v.hasOnClickListeners()
                && !(v instanceof Button)
                && !(v instanceof CompoundButton)
                && !(v instanceof EditText)
                && !(v instanceof ScrollView)) {
            pressFeedback(v, 0.985f);
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                addPressFeedbackRecursive(g.getChildAt(i), depth + 1, budget);
        }
    }
    void addPressFeedbackRecursive(View v) {
        addPressFeedbackRecursive(v, 0, new int[]{260});
    }

    /** 单个控件上浮淡入（保留原透明度，如禁用按钮 0.45）。 */
    void animateIn(View v, long delayMs, int dyDp, float fromScale, long durMs) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        final float targetAlpha = v.getAlpha() > 0f ? v.getAlpha() : 1f;
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationY(dp(dyDp));
        if (fromScale != 1f) { v.setScaleX(fromScale); v.setScaleY(fromScale); }
        v.animate().alpha(targetAlpha).translationY(0)
                .scaleX(1f).scaleY(1f)
                .setStartDelay(delayMs).setDuration(durMs)
                .setInterpolator(DECEL).start();
    }
    /** 子项逐个错峰上浮入场（限数量，超出的直接显示，不拖慢整页）。 */
    void staggerChildren(android.view.ViewGroup parent, int max, long baseDelay,
                         long stepMs, int dyDp, long durMs) {
        if (parent == null) return;
        int shown = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (shown < max)
                animateIn(child, baseDelay + shown * stepMs, dyDp, 1f, durMs);
            shown++;
        }
    }
    /** 子项从左侧错峰滑入（抽屉菜单）。 */
    void staggerChildrenX(android.view.ViewGroup parent, int max) {
        if (parent == null) return;
        int shown = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (shown < max) {
                final float targetAlpha = child.getAlpha() > 0f
                        ? child.getAlpha() : 1f;
                child.animate().cancel();
                child.setAlpha(0f);
                child.setTranslationX(-dp(20));
                child.animate().alpha(targetAlpha).translationX(0)
                        .setStartDelay(30L + shown * 22L).setDuration(240)
                        .setInterpolator(DECEL).start();
            }
            shown++;
        }
    }
    /** 选中态小弹跳。 */
    void popView(View v) {
        if (v == null || !v.isAttachedToWindow()) return;
        final float targetAlpha = v.getAlpha() > 0f ? v.getAlpha() : 1f;
        v.animate().cancel();
        v.setScaleX(0.94f); v.setScaleY(0.94f);
        v.setAlpha(targetAlpha * 0.75f);
        v.animate().scaleX(1f).scaleY(1f).alpha(targetAlpha)
                .setDuration(220).setInterpolator(OVERSHOOT).start();
    }
    /** 文字变化时轻弹一下（状态/数字刷新）。 */
    /** 主按钮呼吸脉冲（停止状态的「启动」），离屏/禁用自动停。 */
    void pulsePrimary(final View v) {
        v.post(new Runnable() { public void run() {
            if (v.getWindowToken() == null || !v.isEnabled()
                    || !v.isShown()) return;
            v.animate().scaleX(1.035f).scaleY(1.035f)
                    .setDuration(340).setInterpolator(DECEL)
                    .withEndAction(new Runnable() { public void run() {
                        v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(340).setInterpolator(DECEL)
                                .withEndAction(new Runnable() {
                                    public void run() { pulsePrimary(v); }
                                }).start();
                    } }).start();
        } });
    }
    void pulseText(TextView tv, String text) {
        if (tv == null) return;
        if (text != null && text.equals(tv.getText().toString())) return;
        tv.setText(text);
        if (!tv.isAttachedToWindow()) return;
        tv.animate().cancel();
        tv.setScaleX(1.12f); tv.setScaleY(1.12f); tv.setAlpha(0.55f);
        tv.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(220).setInterpolator(OVERSHOOT).start();
    }
    /** 文字替换淡入上浮（加载完成/状态切换）。 */
    void setTextFade(TextView tv, String text) {
        if (tv == null) return;
        tv.setText(text);
        if (!tv.isAttachedToWindow()) return;
        tv.animate().cancel();
        tv.setAlpha(0.25f); tv.setTranslationY(dp(6));
        tv.animate().alpha(1f).translationY(0)
                .setDuration(240).setInterpolator(DECEL).start();
    }
    /** 启用/禁用状态透明度过渡（立即改 enabled，动画只动外观）。 */
    void setEnabledAnimated(View v, boolean enabled) {
        if (v == null) return;
        v.setEnabled(enabled);
        float target = enabled ? 1f : 0.45f;
        if (!v.isAttachedToWindow()) { v.setAlpha(target); return; }
        v.animate().cancel();
        v.animate().alpha(target).scaleX(enabled ? 1f : 0.99f)
                .scaleY(enabled ? 1f : 0.99f)
                .setDuration(180).setInterpolator(DECEL).start();
    }
    /** 展开/收起：展开上浮淡入+子项错峰；收起反向淡出后隐藏（快速连点不串）。 */
    void toggleExpand(final LinearLayout body, boolean open) {
        if (body == null) return;
        Object tag = body.getTag();
        final int gen = (tag instanceof Integer ? (Integer) tag : 0) + 1;
        body.setTag(gen);
        body.animate().cancel();
        if (open) {
            body.setVisibility(View.VISIBLE);
            body.setAlpha(0f);
            body.setTranslationY(-dp(8));
            body.animate().alpha(1f).translationY(0)
                    .setDuration(230).setInterpolator(DECEL).start();
            staggerChildren(body, 8, 40, 24, 8, 220);
        } else {
            body.animate().alpha(0f).translationY(-dp(6))
                    .setDuration(160).setInterpolator(DECEL)
                    .withEndAction(new Runnable() {
                        public void run() {
                            Object t = body.getTag();
                            if (t instanceof Integer && (Integer) t == gen) {
                                body.setVisibility(View.GONE);
                                body.setAlpha(1f);
                                body.setTranslationY(0);
                            }
                        }
                    }).start();
        }
    }
    /** 加载占位：呼吸圆点 + 文字，离开页面自动停。 */
    LinearLayout loadingPlaceholder(String text) {
        LinearLayout r = row();
        r.setPadding(dp(4), dp(14), dp(4), dp(14));
        final View dot = new View(this);
        dot.setBackground(round(ACCENT, 999));
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dpLp.setMargins(0, 0, dp(10), 0);
        r.addView(dot, dpLp);
        TextView t = tv(text, 13, MUTED, false);
        r.addView(t);
        final Runnable[] pulse = new Runnable[1];
        pulse[0] = new Runnable() {
            public void run() {
                if (!dot.isAttachedToWindow()
                        || dot.getVisibility() != View.VISIBLE) return;
                dot.animate().alpha(0.25f).scaleX(0.7f).scaleY(0.7f)
                        .setDuration(320).setInterpolator(DECEL)
                        .withEndAction(new Runnable() {
                            public void run() {
                                if (!dot.isAttachedToWindow()) return;
                                dot.animate().alpha(1f).scaleX(1f).scaleY(1f)
                                        .setDuration(320).setInterpolator(DECEL)
                                        .withEndAction(pulse[0]).start();
                            }
                        }).start();
            }
        };
        r.post(pulse[0]);
        animateIn(r, 0, 8, 1f, 220);
        return r;
    }
    /** 统计数字 count-up（320ms 减速）。 */
    void countUp(final TextView tv, final long value, final boolean comma) {
        if (tv == null || value <= 0) return;
        android.animation.ValueAnimator anim =
                android.animation.ValueAnimator.ofFloat(0f, (float) value);
        anim.setDuration(320);
        anim.setInterpolator(DECEL);
        anim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(android.animation.ValueAnimator a) {
                long cur = Math.round((Float) a.getAnimatedValue());
                tv.setText(comma ? String.format(Locale.CHINA, "%,d", cur)
                        : String.valueOf(cur));
            }
        });
        anim.start();
    }
    /**
     * 分段/标签选中滑动感：页面重建后选中按钮从上次位置方向滑入并弹跳；
     * 首次出现只做轻弹，不乱滑。
     */
    void animateSegmentSelection(String key, int selected, Button... btns) {
        if (btns == null || selected < 0 || selected >= btns.length) return;
        Integer prev = segmentPrev.get(key);
        segmentPrev.put(key, selected);
        final Button b = btns[selected];
        if (b == null) return;
        final int dir = prev == null ? 0
                : (selected > prev ? 1 : (selected < prev ? -1 : 0));
        b.post(new Runnable() {
            public void run() {
                if (!b.isAttachedToWindow()) return;
                b.animate().cancel();
                if (dir != 0) b.setTranslationX(dp(14 * dir));
                b.setScaleX(0.95f); b.setScaleY(0.95f);
                b.animate().translationX(0).scaleX(1f).scaleY(1f)
                        .setDuration(240).setInterpolator(OVERSHOOT).start();
            }
        });
    }
    /** 抽屉顺序排名（切页方向感知，按抽屉里看到的上下顺序）。 */
    int drawerRank(int idx) {
        int[] order = {0, 1, 8, 4, 3, 6, 2, 9, 10, 7, 5, 11};
        for (int i = 0; i < order.length; i++)
            if (order[i] == idx) return i;
        return idx;
    }
    /** 弹窗退场：缩放下沉淡出后真正 dismiss，再跑后续动作。 */
    void dismissDialogAnimated(final AlertDialog d, final Runnable after) {
        if (d == null) { if (after != null) after.run(); return; }
        try {
            View decor = d.getWindow().getDecorView();
            decor.animate().cancel();
            decor.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f)
                    .translationY(dp(14))
                    .setDuration(150).setInterpolator(DECEL)
                    .withEndAction(new Runnable() {
                        public void run() {
                            try { d.dismiss(); } catch (Exception ignored) {}
                            if (after != null) after.run();
                        }
                    }).start();
        } catch (Exception e) {
            try { d.dismiss(); } catch (Exception ignored) {}
            if (after != null) after.run();
        }
    }
    /**
     * 弹窗入场：缩放+上移弹性；按钮点击先播退场再执行原点击
     * （原逻辑若不关弹窗，如校验失败，会自动恢复显示）；
     * 返回键同样先退场再 cancel。覆盖所有走 dlg()/选择器的弹窗。
     */
    void animateDialogIn(final AlertDialog d, final boolean cancelable) {
        dialogOpenCount++;
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface dialog) {
                if (dialogOpenCount > 0) dialogOpenCount--;
            }
        });
        try {
            final View decor = d.getWindow().getDecorView();
            decor.animate().cancel();
            decor.setAlpha(0f);
            decor.setScaleX(0.92f); decor.setScaleY(0.92f);
            decor.setTranslationY(dp(22));
            decor.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0)
                    .setDuration(260).setInterpolator(OVERSHOOT).start();
            int[] which = {AlertDialog.BUTTON_POSITIVE,
                    AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL};
            for (int i = 0; i < which.length; i++) {
                final Button b = d.getButton(which[i]);
                if (b == null) continue;
                animateIn(b, 70 + i * 35L, 8, 0.96f, 220);
                b.setOnTouchListener(new View.OnTouchListener() {
                    public boolean onTouch(View v, MotionEvent e) {
                        int a = e.getActionMasked();
                        if (a == MotionEvent.ACTION_DOWN) {
                            v.animate().cancel();
                            v.animate().scaleX(0.96f).scaleY(0.96f).alpha(1f)
                                    .setDuration(80).start();
                        } else if (a == MotionEvent.ACTION_CANCEL) {
                            v.animate().scaleX(1f).scaleY(1f)
                                    .setDuration(140).start();
                        } else if (a == MotionEvent.ACTION_UP) {
                            boolean inside = e.getX() >= 0 && e.getY() >= 0
                                    && e.getX() <= v.getWidth()
                                    && e.getY() <= v.getHeight();
                            v.setPressed(false);
                            if (!inside) {
                                v.animate().scaleX(1f).scaleY(1f)
                                        .setDuration(140).start();
                                return true;
                            }
                            // 先退场动画，再触发原按钮逻辑
                            decor.animate().cancel();
                            decor.animate().alpha(0f).scaleX(0.94f)
                                    .scaleY(0.94f).translationY(dp(14))
                                    .setDuration(150).setInterpolator(DECEL)
                                    .withEndAction(new Runnable() {
                                        public void run() {
                                            b.performClick();
                                            // 原逻辑没关弹窗（校验失败等）：恢复显示
                                            handler.postDelayed(new Runnable() {
                                                public void run() {
                                                    if (d.isShowing()) {
                                                        decor.animate().cancel();
                                                        decor.animate().alpha(1f)
                                                                .scaleX(1f).scaleY(1f)
                                                                .translationY(0)
                                                                .setDuration(200)
                                                                .setInterpolator(OVERSHOOT)
                                                                .start();
                                                        b.animate().scaleX(1f)
                                                                .scaleY(1f)
                                                                .setDuration(140).start();
                                                    }
                                                }
                                            }, 60);
                                        }
                                    }).start();
                            return true;
                        }
                        return false;
                    }
                });
            }
            if (cancelable) {
                d.setOnKeyListener(new DialogInterface.OnKeyListener() {
                    public boolean onKey(DialogInterface dialog, int keyCode,
                                         android.view.KeyEvent event) {
                        if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                                && event.getAction()
                                        == android.view.KeyEvent.ACTION_UP) {
                            try {
                                decor.animate().cancel();
                                decor.animate().alpha(0f).scaleX(0.94f)
                                        .scaleY(0.94f).translationY(dp(14))
                                        .setDuration(150).setInterpolator(DECEL)
                                        .withEndAction(new Runnable() {
                                            public void run() {
                                                try { d.cancel(); }
                                                catch (Exception ignored) {}
                                            }
                                        }).start();
                            } catch (Exception e) {
                                try { d.cancel(); } catch (Exception ignored) {}
                            }
                            return true;
                        }
                        return false;
                    }
                });
            }
        } catch (Exception ignored) {}
    }
    /** 选项菜单退场后执行动作。 */
    void dismissOptionsAnimated(final Runnable after) {
        final PopupWindow popup = optionsPopup;
        final View menu = optionsMenuView;
        if (popup == null || !popup.isShowing()) {
            if (after != null) after.run();
            return;
        }
        if (menu == null) {
            popup.dismiss();
            if (after != null) after.run();
            return;
        }
        menu.animate().cancel();
        menu.animate().alpha(0f).translationY(-dp(8))
                .scaleX(0.96f).scaleY(0.96f)
                .setDuration(140).setInterpolator(DECEL)
                .withEndAction(new Runnable() {
                    public void run() {
                        try { popup.dismiss(); } catch (Exception ignored) {}
                        if (after != null) after.run();
                    }
                }).start();
    }

    void loadTheme() {
        pal = ThemePalette.load(this, core);
        dark = pal.dark;
        ACCENT = pal.accent; ACCENT_DARK = pal.accentText; ACCENT_SOFT = pal.accentSoft;
        INK = pal.ink; MUTED = pal.muted; LINE = pal.line;
        CARD = pal.card; INPUT_BG = pal.inputBg; BG1 = pal.bg1; BG2 = pal.bg2;
        int fs = core.cfgI("fontSize", 1);
        fontScale = fs == 0 ? 0.9f : (fs == 2 ? 1.15f : 1f);
        applyWindowBars();
    }
    void applyWindowBars() {
        try {
            getWindow().setStatusBarColor(BG1);
            getWindow().setNavigationBarColor(pal.navBg);
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (dark) flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {}
    }
    String themeMode() { return ThemePalette.modeOf(core); }
    /** 三档切换：持久化 + 平滑交叉淡入重绘当前页与抽屉，保留页签/滚动/抽屉状态。 */
    void setThemeMode(String mode) {
        ThemePalette.saveMode(this, core, mode);
        applyThemeAnimated();
        toast("外观：" + ThemePalette.modeLabel(mode)
                + (ThemePalette.MODE_SYSTEM.equals(mode)
                        ? "（当前系统为" + (dark ? t("深色", "Dark") : t("浅色", "Light")) + "）" : ""));
    }
    void applyThemeAnimated() {
        loadTheme();
        if (!appEntered || root == null) return;
        final int keepTab = tab;
        final int keepScroll = scroll != null ? scroll.getScrollY() : 0;
        final boolean keepDrawer = drawerOpen;
        Bitmap snap = null;
        try {
            if (root.getWidth() > 0 && root.getHeight() > 0) {
                snap = Bitmap.createBitmap(root.getWidth(), root.getHeight(),
                        Bitmap.Config.ARGB_8888);
                root.draw(new android.graphics.Canvas(snap));
            }
        } catch (Exception ignored) { snap = null; }
        themeAnimating = true;
        buildRoot();
        showTab(keepTab);
        if (keepDrawer) openDrawer();
        handler.postDelayed(new Runnable() {
            public void run() { if (scroll != null) scroll.scrollTo(0, keepScroll); }
        }, 60);
        if (snap != null) {
            final ImageView overlay = new ImageView(this);
            overlay.setImageBitmap(snap);
            overlay.setScaleType(ImageView.ScaleType.FIT_XY);
            root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
            overlay.animate().alpha(0f).translationY(dp(8))
                    .scaleX(1.012f).scaleY(1.012f)
                    .setDuration(320).setInterpolator(DECEL)
                    .withEndAction(new Runnable() {
                        public void run() { root.removeView(overlay); }
                    }).start();
        }
    }
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 跟随系统时，系统深浅变化立即同步（Manifest 已声明 uiMode 不重建 Activity）
        if (core != null && ThemePalette.MODE_SYSTEM.equals(themeMode())
                && ThemePalette.systemDark(this) != dark) {
            if (appEntered) applyThemeAnimated();
            else rerenderPreAppScreen();
        }
    }
    protected void onResume() {
        super.onResume();
        if (core == null) return;
        if (ThemePalette.MODE_SYSTEM.equals(themeMode())
                && ThemePalette.systemDark(this) != dark) {
            if (appEntered) { applyThemeAnimated(); return; }
            if (!"splash".equals(screenName)) rerenderPreAppScreen();
        }
        if (pendingFloatEnable) {
            pendingFloatEnable = false;
            pendingPermissionRefresh = false;
            if (Settings.canDrawOverlays(this)) {
                enableFloat(true);
            } else {
                toast("还没允许悬浮窗权限，小球先不开；可在设置页运行与保活里再开");
            }
            refreshCurrentPreservingScroll();
        } else if (pendingPermissionRefresh) {
            pendingPermissionRefresh = false;
            refreshCurrentPreservingScroll();
        }
    }
    void refreshCurrentPreservingScroll() {
        if (!appEntered || pageBox == null) return;
        final int y = scroll != null ? scroll.getScrollY() : 0;
        showTab(tab);
        handler.postDelayed(new Runnable() {
            public void run() { if (scroll != null) scroll.scrollTo(0, y); }
        }, 60);
    }
    /** 弹窗统一走主题样式，深色下不是白底弹窗。
     * 列表选择器（setItems / setSingleChoiceItems）统一大卡片弹窗：
     * 宽约屏宽 92%、高不超过屏高 72%、内部滚动；每项圆角卡片
     * 图标+名称+副标题，选中态高亮带勾选标记，按压有反馈；
     * 多于 6 项时顶部带搜索框过滤。 */
    AlertDialog.Builder dlg() {
        int id = getResources().getIdentifier(
                dark ? "AppDialogDark" : "AppDialogLight", "style", getPackageName());
        return new AlertDialog.Builder(this, id != 0 ? id
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert) {
            String pickerTitle = "";
            CharSequence[] pickerItems = null;
            int pickerChecked = -1;
            DialogInterface.OnClickListener pickerListener = null;
            boolean dlgCancelable = true;
            DialogInterface.OnDismissListener dlgDismissListener = null;
            public AlertDialog.Builder setCancelable(boolean cancelable) {
                dlgCancelable = cancelable;
                return super.setCancelable(cancelable);
            }
            public AlertDialog.Builder setOnDismissListener(
                    DialogInterface.OnDismissListener listener) {
                dlgDismissListener = listener;
                return super.setOnDismissListener(listener);
            }

            public AlertDialog.Builder setTitle(CharSequence title) {
                pickerTitle = title == null ? "" : title.toString();
                return super.setTitle(tr(title));
            }
            public AlertDialog.Builder setMessage(CharSequence message) {
                return super.setMessage(tr(message));
            }
            public AlertDialog.Builder setPositiveButton(CharSequence text,
                    DialogInterface.OnClickListener listener) {
                return super.setPositiveButton(tr(text), listener);
            }
            public AlertDialog.Builder setNegativeButton(CharSequence text,
                    DialogInterface.OnClickListener listener) {
                return super.setNegativeButton(tr(text), listener);
            }
            public AlertDialog.Builder setNeutralButton(CharSequence text,
                    DialogInterface.OnClickListener listener) {
                return super.setNeutralButton(tr(text), listener);
            }
            public AlertDialog.Builder setItems(CharSequence[] items,
                    DialogInterface.OnClickListener listener) {
                pickerItems = items; pickerChecked = -1; pickerListener = listener;
                return this;
            }
            public AlertDialog.Builder setSingleChoiceItems(CharSequence[] items,
                    int checkedItem, DialogInterface.OnClickListener listener) {
                pickerItems = items; pickerChecked = checkedItem;
                pickerListener = listener;
                return this;
            }
            public AlertDialog show() {
                if (pickerItems != null) return showCompactPicker();
                AlertDialog d = super.show();
                styleDialogWindow(d);
                final DialogInterface.OnDismissListener userDismiss =
                        dlgDismissListener;
                animateDialogIn(d, dlgCancelable);
                if (userDismiss != null) {
                    // animateDialogIn 装了计数监听，这里链上用户自己的
                    d.setOnDismissListener(new DialogInterface.OnDismissListener() {
                        public void onDismiss(DialogInterface dialog) {
                            if (dialogOpenCount > 0) dialogOpenCount--;
                            userDismiss.onDismiss(dialog);
                        }
                    });
                }
                return d;
            }
            String pickerIcon(String title, String name) {
                String t = (title == null ? "" : title) + " " + (name == null ? "" : name);
                if (t.contains("不使用") || t.contains("不选")) return "ic_close";
                if (t.contains("模型") || t.contains("提供商")) return "ic_box";
                if (t.contains("人设") || t.contains("人格")) return "ic_heart";
                if (t.contains("配置文件")) return "ic_sliders";
                if (t.contains("知识库")) return "ic_book_search";
                if (t.contains("日志")) return "ic_terminal";
                if (t.contains("镜像")) return "ic_update";
                if (t.contains("外观") || t.contains("浅色") || t.contains("深色")) return "ic_contrast";
                if (t.contains("自定义")) return "ic_wrench";
                if (t.contains("机器人") || t.contains("微信") || t.contains("QQ")
                        || t.contains("Discord") || t.contains("Telegram")
                        || t.contains("Matrix")) return "ic_bot";
                return "ic_list";
            }
            android.graphics.drawable.StateListDrawable pickerCardBg(boolean selected) {
                GradientDrawable normal = round(selected ? ACCENT_SOFT : INPUT_BG, 18);
                normal.setStroke(dp(selected ? 2 : 1), selected ? ACCENT : LINE);
                GradientDrawable pressed = round(ACCENT_SOFT, 18);
                pressed.setStroke(dp(2), ACCENT);
                android.graphics.drawable.StateListDrawable sd =
                        new android.graphics.drawable.StateListDrawable();
                sd.addState(new int[]{android.R.attr.state_pressed}, pressed);
                sd.addState(new int[]{}, normal);
                return sd;
            }
            AlertDialog showCompactPicker() {
                final CharSequence[] items = pickerItems;
                final int checked = pickerChecked;
                final DialogInterface.OnClickListener listener = pickerListener;
                final boolean searchable = items.length > 6;

                LinearLayout rootBox = new LinearLayout(MainActivity.this);
                rootBox.setOrientation(LinearLayout.VERTICAL);
                GradientDrawable bg = round(CARD, 24);
                bg.setStroke(dp(1), LINE);
                rootBox.setBackground(bg);
                rootBox.setPadding(dp(20), dp(18), dp(20), dp(16));

                TextView titleView = tv(pickerTitle, 18, INK, true);
                titleView.setPadding(dp(2), 0, dp(2), dp(4));
                rootBox.addView(titleView);
                TextView hintView = tv("点一张卡片选择，带勾的是当前选择", 12, MUTED, false);
                hintView.setPadding(dp(2), 0, dp(2), dp(12));
                rootBox.addView(hintView);

                EditText search = null;
                if (searchable) {
                    search = new EditText(MainActivity.this);
                    search.setHint(tr("搜索名称或地址"));
                    search.setTextSize(15 * fontScale);
                    search.setTextColor(INK);
                    search.setHintTextColor(pal.hint);
                    GradientDrawable sg = round(INPUT_BG, 16);
                    sg.setStroke(dp(1), LINE);
                    search.setBackground(sg);
                    search.setSingleLine(true);
                    search.setPadding(dp(14), dp(10), dp(14), dp(10));
                    search.setMinHeight(dp(52));
                    LinearLayout.LayoutParams sp =
                            new LinearLayout.LayoutParams(-1, dp(52));
                    sp.setMargins(0, 0, 0, dp(12));
                    rootBox.addView(search, sp);
                }

                final LinearLayout listBox = new LinearLayout(MainActivity.this);
                listBox.setOrientation(LinearLayout.VERTICAL);
                ScrollView sv = new ScrollView(MainActivity.this);
                sv.setFillViewport(false);
                sv.addView(listBox);
                int screenH = getResources().getDisplayMetrics().heightPixels;
                int maxListH = (int) (screenH * 0.72f)
                        - dp(searchable ? 150 : 86);
                int estH = items.length * dp(84);
                rootBox.addView(sv, new LinearLayout.LayoutParams(-1,
                        Math.max(dp(84), Math.min(estH, maxListH))));

                final AlertDialog[] holder = new AlertDialog[1];
                final boolean[] firstRender = {true};
                final Runnable[] render = new Runnable[1];
                final EditText searchRef = search;
                render[0] = new Runnable() {
                    public void run() {
                        String q = searchRef == null ? ""
                                : searchRef.getText().toString().trim()
                                        .toLowerCase(Locale.ROOT);
                        listBox.removeAllViews();
                        int shown = 0;
                        for (int i = 0; i < items.length; i++) {
                            final int idx = i;
                            String raw = items[i] == null ? "" : items[i].toString();
                            if (q.length() > 0
                                    && !raw.toLowerCase(Locale.ROOT).contains(q))
                                continue;
                            shown++;
                            final boolean selected = idx == checked;
                            String[] parts = raw.split("\n", 2);
                            String nameText = parts[0].trim();
                            String subText = parts.length > 1 ? parts[1].trim() : "";
                            if (subText.length() == 0)
                                subText = selected ? "当前选择" : "点选切换到这一项";

                            LinearLayout cardRow = new LinearLayout(MainActivity.this);
                            cardRow.setOrientation(LinearLayout.HORIZONTAL);
                            cardRow.setGravity(Gravity.CENTER_VERTICAL);
                            cardRow.setPadding(dp(14), dp(12), dp(14), dp(12));
                            cardRow.setMinimumHeight(dp(74));
                            cardRow.setBackground(pickerCardBg(selected));
                            cardRow.setClickable(true);
                            cardRow.setFocusable(true);

                            FrameLayout tile = new FrameLayout(MainActivity.this);
                            tile.setBackground(round(selected ? ACCENT : ACCENT_SOFT, 14));
                            ImageView iv = iconView(pickerIcon(pickerTitle, nameText),
                                    24, selected ? Color.WHITE : ACCENT_DARK);
                            FrameLayout.LayoutParams ivp =
                                    new FrameLayout.LayoutParams(dp(24), dp(24));
                            ivp.gravity = Gravity.CENTER;
                            tile.addView(iv, ivp);
                            cardRow.addView(tile,
                                    new LinearLayout.LayoutParams(dp(46), dp(46)));

                            LinearLayout texts = new LinearLayout(MainActivity.this);
                            texts.setOrientation(LinearLayout.VERTICAL);
                            texts.setPadding(dp(12), 0, dp(8), 0);
                            TextView name = tv(nameText, 16, INK, selected);
                            name.setSingleLine(true);
                            name.setEllipsize(TextUtils.TruncateAt.END);
                            texts.addView(name);
                            TextView sub = tv(subText, 13, MUTED, false);
                            sub.setSingleLine(true);
                            sub.setEllipsize(TextUtils.TruncateAt.END);
                            sub.setPadding(0, dp(3), 0, 0);
                            texts.addView(sub);
                            cardRow.addView(texts,
                                    new LinearLayout.LayoutParams(0, -2, 1));

                            if (selected) {
                                FrameLayout check = new FrameLayout(MainActivity.this);
                                check.setBackground(round(ACCENT, 999));
                                ImageView ck = iconView("ic_check", 16, Color.WHITE);
                                FrameLayout.LayoutParams ckp =
                                        new FrameLayout.LayoutParams(dp(16), dp(16));
                                ckp.gravity = Gravity.CENTER;
                                check.addView(ck, ckp);
                                cardRow.addView(check,
                                        new LinearLayout.LayoutParams(dp(28), dp(28)));
                            } else {
                                cardRow.addView(iconView("ic_chevron_right", 20, MUTED));
                            }

                            pressFeedback(cardRow, 0.98f);
                            cardRow.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) {
                                    popView(v);
                                    dismissDialogAnimated(holder[0],
                                            new Runnable() {
                                                public void run() {
                                                    if (listener != null)
                                                        listener.onClick(
                                                                holder[0], idx);
                                                }
                                            });
                                }
                            });
                            LinearLayout.LayoutParams lp =
                                    new LinearLayout.LayoutParams(-1, -2);
                            lp.setMargins(0, 0, 0, dp(10));
                            listBox.addView(cardRow, lp);
                        }
                        if (shown == 0) {
                            TextView empty = tv("没有符合的选项", 14, MUTED, false);
                            empty.setGravity(Gravity.CENTER);
                            empty.setPadding(0, dp(24), 0, dp(24));
                            listBox.addView(empty);
                        }
                        // 首次打开卡片错峰入场；搜索过滤时不重播，避免闪烁
                        if (firstRender[0]) {
                            firstRender[0] = false;
                            staggerChildren(listBox, 8, 60, 30, 12, 240);
                        }
                    }
                };
                render[0].run();
                if (search != null) {
                    search.addTextChangedListener(new TextWatcher() {
                        public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                        public void onTextChanged(CharSequence s, int a, int b, int c) {
                            render[0].run();
                        }
                        public void afterTextChanged(Editable s) {}
                    });
                }

                AlertDialog d = new AlertDialog.Builder(MainActivity.this)
                        .setView(rootBox).create();
                holder[0] = d;
                d.show();
                try {
                    android.view.Window w = d.getWindow();
                    int screenW = getResources().getDisplayMetrics().widthPixels;
                    w.setLayout(Math.min((int) (screenW * 0.92f), dp(560)),
                            android.view.WindowManager.LayoutParams.WRAP_CONTENT);
                    w.setBackgroundDrawable(
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
                    w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                    w.setDimAmount(0.45f);
                } catch (Exception ignored) {}
                animateDialogIn(d, true);
                return d;
            }
        };
    }
    /** 列表行/菜单行圆角按压背景。 */
    android.graphics.drawable.StateListDrawable roundedPressBg() {
        android.graphics.drawable.StateListDrawable sd =
                new android.graphics.drawable.StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed}, round(ACCENT_SOFT, 14));
        sd.addState(new int[]{}, round(Color.TRANSPARENT, 14));
        return sd;
    }
    /** 全 App 弹窗统一大圆角（24dp）：窗口透明、内容裁圆角、遮罩柔和、
     * 弹窗按钮圆角。确认/输入/说明弹窗都走这里。 */
    void styleDialogWindow(AlertDialog d) {
        try {
            android.view.Window w = d.getWindow();
            if (w == null) return;
            w.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
            // 弹窗左右留边距，不贴屏边；内容和按钮完整在圆角内。
            int screenW = getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.min((int) (screenW * 0.92f), dp(560)),
                    android.view.WindowManager.LayoutParams.WRAP_CONTENT);
            View decor = w.getDecorView();
            GradientDrawable bg = round(CARD, 24);
            bg.setStroke(dp(1), LINE);
            decor.setBackground(bg);
            final int radius = dp(24);
            decor.setClipToOutline(true);
            decor.setOutlineProvider(new ViewOutlineProvider() {
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                }
            });
            int[] which = {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
                    AlertDialog.BUTTON_NEUTRAL};
            for (int i = 0; i < which.length; i++) {
                Button b = d.getButton(which[i]);
                if (b == null) continue;
                boolean primary = which[i] == AlertDialog.BUTTON_POSITIVE;
                b.setBackground(round(primary ? ACCENT : ACCENT_SOFT, 16));
                b.setTextColor(primary ? Color.WHITE : ACCENT_DARK);
                b.setAllCaps(false);
                b.setMinHeight(dp(44));
                b.setPadding(dp(16), dp(8), dp(16), dp(8));
                // 按钮栏本身加内边距：按钮离弹窗边缘至少 20dp，
                // 24dp 圆角裁切不会切到按钮（此前右边距仅 6dp，
                // 保存按钮右下角被塞进圆角里）。
                if (b.getParent() instanceof View) {
                    View bar = (View) b.getParent();
                    bar.setPadding(dp(14), dp(4), dp(14), dp(14));
                }
                if (b.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp =
                            (LinearLayout.LayoutParams) b.getLayoutParams();
                    lp.setMargins(dp(6), dp(6), dp(6), dp(6));
                    b.setLayoutParams(lp);
                }
            }
        } catch (Exception ignored) {}
    }
    // ---------- 矢量图标（res/drawable/ic_*.xml，统一染色） ----------
    Drawable iconDrawable(String name, int color) {
        int id = getResources().getIdentifier(name, "drawable", getPackageName());
        if (id == 0) return null;
        Drawable d = getResources().getDrawable(id).mutate();
        d.setTint(color);
        return d;
    }
    ImageView iconView(String name, int sizeDp, int color) {
        ImageView iv = new ImageView(this);
        Drawable d = iconDrawable(name, color);
        if (d != null) iv.setImageDrawable(d);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }
    FrameLayout iconTile(String name) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(round(ACCENT_SOFT, 12));
        ImageView iv = iconView(name, 20, ACCENT_DARK);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(20), dp(20));
        p.gravity = Gravity.CENTER;
        f.addView(iv, p);
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        return f;
    }
    Button btnIcon(String text, String icon, boolean primary) {
        Button b = btn(text, primary);
        Drawable d = iconDrawable(icon, primary ? Color.WHITE : ACCENT_DARK);
        if (d != null) {
            d.setBounds(0, 0, dp(18), dp(18));
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(dp(6));
        }
        return b;
    }
    FrameLayout iconButton(String icon, String desc) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(cardBg());
        f.setContentDescription(desc);
        pressFeedback(f, 0.92f);
        ImageView iv = iconView(icon, 22, INK);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(22), dp(22));
        p.gravity = Gravity.CENTER;
        f.addView(iv, p);
        return f;
    }
    /** 本地 logo 图片（启动页/空状态/人设卡/首页关键视觉），圆角裁切。 */
    ImageView logoView(int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAdjustViewBounds(false);
        iv.setMaxWidth(dp(sizeDp));
        iv.setMaxHeight(dp(sizeDp));
        Bitmap logo = logoBitmap();
        if (logo != null) iv.setImageBitmap(logo);
        iv.setBackground(round(ACCENT_SOFT, 16));
        final int radius = dp(16);
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }
    LinearLayout emptyState(String text) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(16), dp(18), dp(16), dp(18));
        ImageView logo = logoView(54);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(54), dp(54));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        logo.setLayoutParams(lp);
        l.addView(logo);
        TextView t = tv(text, 13, MUTED, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(12), 0, 0);
        l.addView(t);
        final ImageView logoRef = logo;
        final TextView textRef = t;
        l.post(new Runnable() {
            public void run() {
                animateIn(logoRef, 40, 10, 0.85f, 280);
                animateIn(textRef, 110, 8, 1f, 240);
            }
        });
        return l;
    }
    /** 浅色 / 深色 / 跟随系统三档选择（个性化与数据-系统设置共用）。 */
    LinearLayout themeModeRow() {
        LinearLayout r = row();
        String[][] modes = {
                {ThemePalette.MODE_LIGHT, t("浅色", "Light"), "ic_sun"},
                {ThemePalette.MODE_DARK, t("深色", "Dark"), "ic_moon"},
                {ThemePalette.MODE_SYSTEM, t("跟随系统", "System"), "ic_sync"}};
        Button[] modeBtns = new Button[modes.length];
        int selectedMode = 0;
        for (int i = 0; i < modes.length; i++) {
            final String m = modes[i][0];
            boolean on = m.equals(themeMode());
            if (on) selectedMode = i;
            Button b = btnIcon(modes[i][1], modes[i][2], on);
            modeBtns[i] = b;
            if (!on) b.setBackground(cardBg());
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { setThemeMode(m); }
            });
            r.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
            if (i < modes.length - 1) r.addView(spacer(8));
        }
        animateSegmentSelection("themeMode", selectedMode, modeBtns);
        return r;
    }

    GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius));
        return g;
    }
    GradientDrawable cardBg() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD); g.setCornerRadius(dp(18)); g.setStroke(dp(1), LINE);
        return g;
    }
    TextView tv(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(tr(s)); t.setTextSize(size * fontScale); t.setTextColor(color);
        t.setLineSpacing(0, 1.15f); t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    /** 原样文本（日志/插件名简介等用户数据，不翻译）。 */
    TextView tvRaw(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size * fontScale); t.setTextColor(color);
        t.setLineSpacing(0, 1.15f); t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(cardBg());
        l.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(8), 0, dp(8));
        l.setLayoutParams(p);
        return l;
    }
    Button btn(String s, boolean primary) {
        // 默认全宽（竖排卡片里的大按钮）；一旦被放进横排（featureRow
        // 右侧小按钮、分类条等），自动改包裹宽度。否则全宽按钮会把
        // 左侧文字挤成竖排、把卡片拉得巨大满是空白（0.1.1 修）。
        Button b = new Button(this) {
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                if (getParent() instanceof LinearLayout
                        && ((LinearLayout) getParent()).getOrientation()
                                == LinearLayout.HORIZONTAL
                        && getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp =
                            (LinearLayout.LayoutParams) getLayoutParams();
                    if (lp.width == LinearLayout.LayoutParams.MATCH_PARENT
                            && lp.weight == 0) {
                        lp.width = LinearLayout.LayoutParams.WRAP_CONTENT;
                        lp.setMargins(Math.max(lp.leftMargin, dp(12)),
                                dp(6), lp.rightMargin, dp(6));
                        setLayoutParams(lp);
                    }
                }
            }
        };
        b.setText(tr(s)); b.setTextSize(14 * fontScale); b.setAllCaps(false);
        b.setTextColor(primary ? Color.WHITE : ACCENT_DARK);
        b.setBackground(round(primary ? ACCENT : ACCENT_SOFT, 16));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setMinHeight(dp(52));
        // 纵向堆叠默认上下各 6dp，相邻按钮间距至少 12dp（横排显式参数会覆盖）
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(bp);
        pressFeedback(b, primary ? 0.965f : 0.975f);
        return b;
    }
    /** 选项按钮选中态重绘：切换后立即调用，高亮与保存值一致（0.1.6）。 */
    void styleBtn(Button b, boolean primary) {
        b.setTextColor(primary ? Color.WHITE : ACCENT_DARK);
        b.setBackground(round(primary ? ACCENT : ACCENT_SOFT, 16));
        if (primary) popView(b);
    }
    Button dangerBtn(String s) {
        Button b = btn(s, false);
        b.setTextColor(pal.danger);
        b.setBackground(round(pal.dangerBg, 14));
        return b;
    }
    EditText input(String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(tr(hint)); e.setText(value); e.setTextSize(14 * fontScale);
        e.setTextColor(INK); e.setHintTextColor(pal.hint);
        GradientDrawable g = round(INPUT_BG, 16);
        g.setStroke(dp(1), LINE);
        e.setBackground(g);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setMinHeight(dp(52));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(4), 0, dp(14));
        e.setLayoutParams(p);
        e.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean hasFocus) {
                GradientDrawable g2 = round(INPUT_BG, 16);
                g2.setStroke(dp(hasFocus ? 2 : 1), hasFocus ? ACCENT : LINE);
                v.setBackground(g2);
                v.animate().cancel();
                v.animate().translationY(hasFocus ? -dp(1) : 0)
                        .scaleX(hasFocus ? 1.005f : 1f)
                        .scaleY(hasFocus ? 1.005f : 1f)
                        .setDuration(160).setInterpolator(DECEL).start();
            }
        });
        return e;
    }
    TextView label(String s) {
        TextView t = tv(s, 12, MUTED, true);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }
    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    Switch sw(boolean on) {
        Switch s = new Switch(this);
        s.setChecked(on);
        if (Build.VERSION.SDK_INT >= 23) {
            s.setThumbTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{Color.WHITE, Color.WHITE}));
            s.setTrackTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{ACCENT, dark ? 0xFF2A4A68 : 0xFFCFE7FA}));
        }
        pressFeedback(s, 0.92f);
        return s;
    }
    void toast(final String raw) {
        final String s = tr(raw);
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(new Runnable() { public void run() { toast(raw); } });
            return;
        }
        // 进 App 后用自制提示条（底部滑入+淡出，不挡点击）；
        // 弹窗打开/未进 App 时用系统 Toast，避免被弹窗盖住。
        if (!appEntered || root == null || dialogOpenCount > 0) {
            Toast.makeText(this, s, Toast.LENGTH_LONG).show();
            return;
        }
        if (toastHideRunnable != null)
            handler.removeCallbacks(toastHideRunnable);
        if (toastBanner == null || toastBanner.getParent() != root) {
            toastBanner = new LinearLayout(this);
            toastBanner.setOrientation(LinearLayout.HORIZONTAL);
            toastBanner.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = round(CARD, 16);
            bg.setStroke(dp(1), LINE);
            toastBanner.setBackground(bg);
            toastBanner.setPadding(dp(14), dp(11), dp(14), dp(11));
            toastBanner.setClickable(false);
            toastBanner.setFocusable(false);
            if (Build.VERSION.SDK_INT >= 21)
                toastBanner.setElevation(dp(10));
            View dot = new View(this);
            dot.setBackground(round(ACCENT, 999));
            LinearLayout.LayoutParams dotLp =
                    new LinearLayout.LayoutParams(dp(8), dp(8));
            dotLp.setMargins(0, 0, dp(10), 0);
            toastBanner.addView(dot, dotLp);
            toastBannerText = tv("", 13, INK, false);
            toastBanner.addView(toastBannerText,
                    new LinearLayout.LayoutParams(0, -2, 1));
            FrameLayout.LayoutParams lp =
                    new FrameLayout.LayoutParams(-1, -2);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.setMargins(dp(20), 0, dp(20), dp(26));
            root.addView(toastBanner, lp);
            toastBanner.setAlpha(0f);
            toastBanner.setTranslationY(dp(28));
        }
        toastBannerText.setText(s);
        toastBanner.bringToFront();
        toastBanner.animate().cancel();
        toastBanner.animate().alpha(1f).translationY(0)
                .setDuration(240).setInterpolator(OVERSHOOT).start();
        final LinearLayout banner = toastBanner;
        toastHideRunnable = new Runnable() {
            public void run() {
                banner.animate().alpha(0f).translationY(dp(20))
                        .setDuration(220).setInterpolator(DECEL)
                        .withEndAction(new Runnable() {
                            public void run() {
                                if (banner.getParent() == root)
                                    root.removeView(banner);
                                if (toastBanner == banner) {
                                    toastBanner = null;
                                    toastBannerText = null;
                                }
                            }
                        }).start();
            }
        };
        handler.postDelayed(toastHideRunnable, s != null && s.length() > 30
                ? 3600 : 2400);
    }

    // ================= 插件图标（市场/已安装卡片） =================
    // 异步加载 + 内存缓存 + 失败记录 + 同图去重；固定尺寸，加载中/失败显示首字母色块。
    static final android.util.LruCache<String, Bitmap> PLUGIN_IMG_CACHE =
            new android.util.LruCache<String, Bitmap>(96);
    static final java.util.Set<String> PLUGIN_IMG_FAILED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    static final Map<String, java.util.List<java.lang.ref.WeakReference<ImageView>>>
            PLUGIN_IMG_WAITERS = new HashMap<String,
                    java.util.List<java.lang.ref.WeakReference<ImageView>>>();
    static final java.util.concurrent.ExecutorService PLUGIN_IMG_EXEC =
            java.util.concurrent.Executors.newFixedThreadPool(4,
                    new java.util.concurrent.ThreadFactory() {
                        public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "plugin-icon");
                            t.setDaemon(true);
                            return t;
                        }
                    });
    static final int[] PLUGIN_TILE_COLORS = {
            0xFF2F9BF0, 0xFF7B6CF0, 0xFFFF8FB3, 0xFF2FBF9B,
            0xFFFF9F43, 0xFF4FB2FA, 0xFF9B7BF0, 0xFF3EC6B8};

    String pluginInitial(String name) {
        String n = name == null ? "" : name.trim();
        String[] prefixes = {"astrbot_plugin_", "astrbot-plugin-",
                "skybot-plugin-", "skybot_plugin_"};
        String low = n.toLowerCase(Locale.ROOT);
        for (String pre : prefixes)
            if (low.startsWith(pre)) { n = n.substring(pre.length()); break; }
        n = n.replaceAll("^[\\s_\\-]+", "");
        if (n.length() == 0) return "S";
        int cp = n.codePointAt(0);
        return new String(Character.toChars(cp)).toUpperCase(Locale.ROOT);
    }
    /** 固定尺寸插件图标：首字母色块占位，图片加载成功后淡入覆盖。 */
    FrameLayout pluginIconView(String displayName, List<String> candidates,
                               int sizeDp) {
        FrameLayout box = new FrameLayout(this);
        int color = PLUGIN_TILE_COLORS[Math.abs(
                (displayName == null ? "S" : displayName).hashCode())
                % PLUGIN_TILE_COLORS.length];
        box.setBackground(round(color, 14));
        TextView initial = tv(pluginInitial(displayName),
                Math.max(14, sizeDp / 2 - 4), Color.WHITE, true);
        initial.setGravity(Gravity.CENTER);
        box.addView(initial, new FrameLayout.LayoutParams(-1, -1));
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAlpha(0f);
        final int radius = dp(14);
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight(), radius);
            }
        });
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        box.setLayoutParams(new LinearLayout.LayoutParams(
                dp(sizeDp), dp(sizeDp)));
        loadPluginIcon(iv, candidates);
        return box;
    }
    void loadPluginIcon(final ImageView iv, List<String> candidates) {
        if (iv == null || candidates == null || candidates.isEmpty()) return;
        final java.util.List<String> urls = new ArrayList<String>();
        for (String u : candidates)
            if (u != null && u.trim().length() > 0 && !urls.contains(u.trim()))
                urls.add(u.trim());
        if (urls.isEmpty()) return;
        final String key = urls.toString();
        iv.setTag(key);
        for (String u : urls) {
            Bitmap cached = PLUGIN_IMG_CACHE.get(u);
            if (cached != null) {
                iv.setImageBitmap(cached);
                iv.setAlpha(0f);
                iv.animate().alpha(1f).setDuration(200)
                        .setInterpolator(DECEL).start();
                return;
            }
        }
        synchronized (PLUGIN_IMG_WAITERS) {
            java.util.List<java.lang.ref.WeakReference<ImageView>> waiters =
                    PLUGIN_IMG_WAITERS.get(key);
            if (waiters != null) {
                waiters.add(new java.lang.ref.WeakReference<ImageView>(iv));
                return;
            }
            waiters = new ArrayList<java.lang.ref.WeakReference<ImageView>>();
            waiters.add(new java.lang.ref.WeakReference<ImageView>(iv));
            PLUGIN_IMG_WAITERS.put(key, waiters);
        }
        PLUGIN_IMG_EXEC.execute(new Runnable() {
            public void run() {
                Bitmap bmp = null;
                for (String u : urls) {
                    if (PLUGIN_IMG_FAILED.contains(u)) continue;
                    bmp = PLUGIN_IMG_CACHE.get(u);
                    if (bmp == null) bmp = fetchPluginBitmap(u);
                    if (bmp != null) {
                        PLUGIN_IMG_CACHE.put(u, bmp);
                        break;
                    }
                    PLUGIN_IMG_FAILED.add(u);
                }
                final Bitmap result = bmp;
                handler.post(new Runnable() {
                    public void run() {
                        java.util.List<java.lang.ref.WeakReference<ImageView>>
                                waiters;
                        synchronized (PLUGIN_IMG_WAITERS) {
                            waiters = PLUGIN_IMG_WAITERS.remove(key);
                        }
                        if (result == null || waiters == null) return;
                        for (java.lang.ref.WeakReference<ImageView> ref
                                : waiters) {
                            ImageView target = ref.get();
                            // 防复用错图：tag 对不上说明视图已换内容
                            if (target == null || !key.equals(target.getTag()))
                                continue;
                            target.setImageBitmap(result);
                            target.setAlpha(0f);
                            target.setScaleX(0.92f);
                            target.setScaleY(0.92f);
                            target.animate().alpha(1f).scaleX(1f).scaleY(1f)
                                    .setDuration(240)
                                    .setInterpolator(OVERSHOOT).start();
                        }
                    }
                });
            }
        });
    }
    /** 下载/读本地图标并采样解码（最大约 192px，限 3MB，超时短）。 */
    Bitmap fetchPluginBitmap(String url) {
        try {
            byte[] data;
            if (url.startsWith("http://") || url.startsWith("https://")) {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                        new java.net.URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(8000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "SkyBOT/" + Core.APP_VERSION);
                if (c.getResponseCode() >= 400) { c.disconnect(); return null; }
                String type = c.getContentType();
                if (type != null && !type.startsWith("image/")
                        && !type.contains("octet-stream")) {
                    c.disconnect();
                    return null;
                }
                InputStream in = c.getInputStream();
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 3 * 1024 * 1024) {
                        in.close(); c.disconnect();
                        return null;
                    }
                }
                in.close();
                c.disconnect();
                data = bos.toByteArray();
            } else if (url.startsWith("/")) {
                File f = new File(url);
                if (!f.isFile() || f.length() > 3 * 1024 * 1024) return null;
                data = java.nio.file.Files.readAllBytes(f.toPath());
            } else {
                return null; // 相对路径无仓库可补全时走占位
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= 192
                    && bounds.outHeight / (sample * 2) >= 192)
                sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Exception e) {
            return null;
        }
    }
    TextView section(String s) {
        TextView t = tv(s, 17, INK, true);
        t.setPadding(dp(2), dp(22), 0, dp(8));
        pageBox.addView(t);
        return t;
    }
    void anchor(String name, View v) { anchors.put(name, v); }
    TextView tag(String s, int kind) {
        // kind: 0 普通 1 成功 2 警告 3 灰 4 计划 5 危险
        int bg, fg;
        if (kind == 1) { bg = pal.successBg; fg = pal.success; }
        else if (kind == 2) { bg = pal.warnBg; fg = pal.warn; }
        else if (kind == 3) { bg = pal.grayBg; fg = MUTED; }
        else if (kind == 4) { bg = pal.planBg; fg = pal.plan; }
        else if (kind == 5) { bg = pal.dangerBg; fg = pal.danger; }
        else { bg = ACCENT_SOFT; fg = ACCENT_DARK; }
        TextView t = tv(s, 11, fg, true);
        t.setBackground(round(bg, 999));
        t.setPadding(dp(8), dp(3), dp(8), dp(3));
        return t;
    }
    LinearLayout featureRow(String title, String desc) {
        LinearLayout r = row();
        r.setPadding(0, dp(13), 0, dp(13));
        r.setMinimumHeight(dp(56));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(tv(title, 15, INK, true));
        if (desc != null && desc.length() > 0) {
            TextView d = tv(desc, 12, MUTED, false);
            d.setPadding(0, dp(2), 0, 0);
            mid.addView(d);
        }
        r.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        return r;
    }
    LinearLayout toggleRow(String title, String desc, final String key, boolean def) {
        LinearLayout r = featureRow(title, desc);
        final Switch s = sw(core.cfgB(key, def));
        s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                core.setCfgB(key, checked);
            }
        });
        r.addView(s);
        return r;
    }
    LinearLayout planRow(String title, String desc) {
        LinearLayout r = featureRow(title, desc);
        r.addView(tag("测试版", 1));
        pressFeedback(r, 0.985f);
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { planDialog(title, desc); }
        });
        return r;
    }
    void planDialog(String title, String desc) {
        dlg()
                .setTitle(title + "（计划中）")
                .setMessage(desc + "\n\n这个功能还没接入，先留入口，不假装能用。后续版本会逐个做。")
                .setPositiveButton("知道了", null).show();
    }
    void infoDialog(String title, String msg) {
        dlg().setTitle(title).setMessage(msg)
                .setPositiveButton("知道了", null).show();
    }
    LinearLayout kvRow(String k, String v) {
        LinearLayout r = row();
        r.setPadding(0, dp(10), 0, dp(10));
        r.addView(tv(k, 14, INK, false), new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(tv(v, 14, INK, true));
        return r;
    }
    View spacer(int w) {
        View v = new View(this);
        // 横排间距至少 12dp，不再贴在一起
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(Math.max(w, 12)), 1));
        return v;
    }

    static boolean crashHandlerInstalled = false;
    void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        final android.content.Context appCtx = getApplicationContext();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    java.io.StringWriter sw = new java.io.StringWriter();
                    e.printStackTrace(new java.io.PrintWriter(sw));
                    String text = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                            .format(new Date()) + " Sky Bot " + Core.APP_VERSION + " 崩溃\n" + sw.toString();
                    File f = new File(appCtx.getFilesDir(), "crash.log");
                    FileOutputStream out = new FileOutputStream(f, false);
                    out.write(text.getBytes("UTF-8"));
                    out.close();
                } catch (Exception ignored) {}
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }
    String readCrashLog() {
        try {
            File f = new File(getFilesDir(), "crash.log");
            if (!f.exists()) return "";
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) { return ""; }
    }

    Runnable pendingAutosave = null;
    /** 表单自动保存：改完停半秒落盘，不点保存退出也不丢。 */
    void autosaveLater(final Runnable r) {
        if (pendingAutosave != null) handler.removeCallbacks(pendingAutosave);
        pendingAutosave = new Runnable() {
            public void run() { pendingAutosave = null; r.run(); }
        };
        handler.postDelayed(pendingAutosave, 500);
    }
    void flushAutosave() {
        if (pendingAutosave != null) {
            handler.removeCallbacks(pendingAutosave);
            Runnable r = pendingAutosave;
            pendingAutosave = null;
            r.run();
        }
    }
    void watchAutosave(EditText e, final Runnable save) {
        e.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { autosaveLater(save); }
        });
    }
    void persistSelections() {
        if (core == null) return;
        core.setCfgCommit("selBotId", selectedBotId == null ? "" : selectedBotId);
        core.setCfgCommit("selConfigId", selectedConfigId == null ? "" : selectedConfigId);
        core.setCfgCommit("selProviderId", selectedProviderId == null ? "" : selectedProviderId);
    }
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        installCrashHandler();
        core = Core.get(this);
        selectedBotId = core.cfg("selBotId", "");
        selectedConfigId = core.cfg("selConfigId", "");
        selectedProviderId = core.cfg("selProviderId", "");
        loadTheme();
        showSplash();
        autoCheckAppUpdate();
    }
    protected void onPause() {
        super.onPause();
        // 退出/切后台/被杀前：未点保存的表单先落盘，选中项和核心数据同步写盘
        flushAutosave();
        persistSelections();
        if (core != null) core.flushPersistence();
    }
    protected void onStop() {
        super.onStop();
        flushAutosave();
        persistSelections();
        if (core != null) core.flushPersistence();
    }

    /**
     * 启动页：浅蓝主题，显示个性化头像/名字、Sky Bot 与版本号、
     * 加载状态文字，轻动画后自动进首页。只加载配置/UI，
     * 不在这里启动 Bot 服务——服务按上次状态（desiredRunning）决定，
     * 用户关闭过就保持关闭，首页点启动才拉起。
     * 之后分流：首次流程未完成 -> 介绍页 + 设置管理员账号 + 协议勾选；
     * 开了 App 锁 -> 先解锁；新手连接设置可跳过，与账号流程分开；
     * 都完成则直达首页。
     */
    boolean splashDone = false;
    void showSplash() {
        // Mewi Studio 纯白启动图（照 Mewi cat）：logo 淡入放大，停留后淡出，点任意处跳过
        screenName = "splash";
        splashDone = false;
        final FrameLayout splash = new FrameLayout(this);
        splash.setBackgroundColor(Color.WHITE);
        final ImageView logo = new ImageView(this);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int res = getResources().getIdentifier("mewi_logo", "drawable", getPackageName());
        if (res != 0) logo.setImageResource(res);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(220), dp(240));
        lp.gravity = Gravity.CENTER;
        splash.addView(logo, lp);
        TextView studio = tv("Mewi Studio · 喵云社", 13, 0xFF6E6796, false);
        studio.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-1, -2);
        sp.gravity = Gravity.BOTTOM; sp.bottomMargin = dp(48);
        splash.addView(studio, sp);
        setContentView(splash);
        logo.setAlpha(0f); logo.setScaleX(0.94f); logo.setScaleY(0.94f);
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(900).setInterpolator(DECEL).start();
        animateIn(studio, 500, 8, 1f, 500);
        final Runnable goTitle = new Runnable() {
            public void run() {
                if (splashDone) return;
                splashDone = true;
                splash.animate().alpha(0f).setDuration(350).setInterpolator(DECEL)
                        .withEndAction(new Runnable() {
                            public void run() { showTitle(); }
                        }).start();
            }
        };
        splash.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { goTitle.run(); }
        });
        handler.postDelayed(goTitle, 2100);
    }

    void showTitle() {
        // 标题界面（照 Mewi cat）：六人云朵全屏，底部沉底排版，逐字浮现，四角文字，点任意处进入
        screenName = "title";
        final FrameLayout root2 = new FrameLayout(this);
        root2.setBackgroundColor(0xFF17162B);
        final ImageView bgImg = new ImageView(this);
        bgImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int res = getResources().getIdentifier("title_bg", "drawable", getPackageName());
        if (res != 0) bgImg.setImageResource(res);
        root2.addView(bgImg, new FrameLayout.LayoutParams(-1, -1));
        bgImg.setAlpha(0f); bgImg.setScaleX(1.04f); bgImg.setScaleY(1.04f);
        bgImg.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(1800).setInterpolator(DECEL).start();
        // 底部柔和压暗渐变（无蒙版卡片）
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0017162B, 0x6617162B, 0xE617162B}));
        FrameLayout.LayoutParams shp = new FrameLayout.LayoutParams(-1, -1);
        root2.addView(shade, shp);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(32), dp(24), dp(32), dp(56));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2);
        bp.gravity = Gravity.BOTTOM;
        root2.addView(box, bp);

        ImageView logo = new ImageView(this);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int lres = getResources().getIdentifier("logo", "drawable", getPackageName());
        if (lres != 0) logo.setImageResource(lres);
        logo.setBackground(round(Color.WHITE, 18));
        logo.setClipToOutline(true);
        logo.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(18));
            }
        });
        LinearLayout.LayoutParams lgp = new LinearLayout.LayoutParams(dp(64), dp(64));
        lgp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(logo, lgp);
        animateIn(logo, 550, 14, 0.92f, 450);

        TextView badge = tv("AI BOT", 11, 0xFFE6A7FF, true);
        badge.setGravity(Gravity.CENTER);
        badge.setLetterSpacing(0.35f);
        badge.setPadding(0, dp(12), 0, 0);
        box.addView(badge);
        animateIn(badge, 950, 10, 1f, 400);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER);
        String title = "SkyBOT";
        int[] cols = {0xFFF4F1FF, 0xFFE6A7FF, 0xFFC9B8FF, 0xFF8B7CFF, 0xFF70E1C1, 0xFFF4F1FF};
        for (int i = 0; i < title.length(); i++) {
            TextView ch = tv(String.valueOf(title.charAt(i)), 46, cols[i], true);
            ch.setShadowLayer(dp(6), 0, dp(2), 0xAA17162B);
            titleRow.addView(ch);
            animateIn(ch, 1150 + i * 170L, 18, 0.9f, 450);
        }
        box.addView(titleRow);

        TextView sub = tv("手机上就能跑的 AI 机器人", 14, 0xFFF4F1FF, false);
        sub.setGravity(Gravity.CENTER);
        sub.setShadowLayer(dp(4), 0, dp(1), 0xAA17162B);
        box.addView(sub);
        animateIn(sub, 2250, 10, 1f, 400);

        View line = new View(this);
        line.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF8B7CFF, 0xFFE6A7FF, 0xFF70E1C1}));
        LinearLayout.LayoutParams lip = new LinearLayout.LayoutParams(dp(120), dp(3));
        lip.gravity = Gravity.CENTER_HORIZONTAL;
        lip.setMargins(0, dp(14), 0, dp(14));
        box.addView(line, lip);
        line.setScaleX(0f);
        line.animate().scaleX(1f).setStartDelay(2450).setDuration(500)
                .setInterpolator(DECEL).start();

        final TextView hint = tv("点任意地方进入", 12, 0xFFD8D2F5, false);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint);
        animateIn(hint, 2700, 8, 1f, 400);

        // 四角透明文字
        String[][] corners = {{"SKYBOT", "tl"}, {"PREVIEW", "tr"},
                {"SkyBOT · © 2026", "bl"}, {"v" + Core.APP_VERSION + " 测试版", "br"}};
        for (int i = 0; i < corners.length; i++) {
            TextView c = tv(corners[i][0], 10, 0xCCF4F1FF, false);
            c.setLetterSpacing(0.2f);
            c.setShadowLayer(dp(3), 0, dp(1), 0xAA17162B);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2);
            if (corners[i][1].equals("tl")) { cp.gravity = Gravity.TOP | Gravity.LEFT; cp.setMargins(dp(18), dp(20), 0, 0); }
            if (corners[i][1].equals("tr")) { cp.gravity = Gravity.TOP | Gravity.RIGHT; cp.setMargins(0, dp(20), dp(18), 0); }
            if (corners[i][1].equals("bl")) { cp.gravity = Gravity.BOTTOM | Gravity.LEFT; cp.setMargins(dp(18), 0, 0, dp(18)); }
            if (corners[i][1].equals("br")) { cp.gravity = Gravity.BOTTOM | Gravity.RIGHT; cp.setMargins(0, 0, dp(18), dp(18)); }
            root2.addView(c, cp);
            animateIn(c, 3500 + i * 200L, 6, 1f, 500);
        }
        setContentView(root2);
        final boolean[] entered = {false};
        final Runnable enter = new Runnable() {
            public void run() {
                if (entered[0]) return;
                entered[0] = true;
                root2.animate().alpha(0f).setDuration(300).setInterpolator(DECEL)
                        .withEndAction(new Runnable() {
                            public void run() { afterSplash(); }
                        }).start();
            }
        };
        root2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { enter.run(); }
        });
        handler.postDelayed(enter, 6000);
    }

    // ---------- 首次流程：介绍页 -> 管理员账号 + 协议 -> 新手连接设置（可跳过） ----------
    void afterSplash() {
        // 0.5.7：安卓版不要登录密码（只有 Linux/Termux 网页要），
        // 介绍看完直接进新手引导/首页，不再生成初始密码、不再弹解锁页。
        boolean introSeen = core.cfgB("introSeen", false)
                || AdminAccount.firstFlowDone(core);
        if (!introSeen) {
            introReplay = false;
            introPage = 0;
            showIntro();
        } else if (!core.cfgB("onboardDone", false)) {
            showOnboardChoice();
        } else {
            enterApp(0, null);
        }
    }
    void rerenderPreAppScreen() {
        // 保存账号页已填内容，深浅切换重绘不丢
        final String u = acctUserInput != null ? acctUserInput.getText().toString() : null;
        final String pw = acctPwInput != null ? acctPwInput.getText().toString() : null;
        final String pw2 = acctPw2Input != null ? acctPw2Input.getText().toString() : null;
        final boolean[] agreed = new boolean[3];
        for (int i = 0; i < 3; i++)
            agreed[i] = agreeBoxes[i] != null && agreeBoxes[i].isChecked();
        loadTheme();
        if ("intro".equals(screenName)) showIntro();
        else if ("account".equals(screenName)) {
            showAccountSetup();
            if (u != null) acctUserInput.setText(u);
            if (pw != null) acctPwInput.setText(pw);
            if (pw2 != null) acctPw2Input.setText(pw2);
            for (int i = 0; i < 3; i++) agreeBoxes[i].setChecked(agreed[i]);
            updateAccountContinue();
        } else if ("unlock".equals(screenName)) showUnlock();
        else if ("onboard".equals(screenName)) showOnboardChoice();
    }
    FrameLayout preAppRoot() {
        FrameLayout root2 = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{BG1, BG2, ACCENT_SOFT});
        root2.setBackground(bg);
        return root2;
    }

    /** 介绍看完/跳过：立刻同步持久化标记，之后重启不再弹。 */
    void finishIntro() {
        core.setCfgBCommit("introSeen", true);
        if (introReplay) {
            introReplay = false;
            screenName = "app";
            if (root != null) {
                setContentView(root);
                showTab(introReturnTab);
            } else {
                enterApp(introReturnTab, null);
            }
        } else if (!core.cfgB("onboardDone", false)) {
            showOnboardChoice();
        } else {
            enterApp(0, null);
        }
    }

    public void onBackPressed() {
        if (pluginPanelOverlay != null) { closePluginPanel(); return; }
        if (optionsPopup != null && optionsPopup.isShowing()) {
            dismissOptionsAnimated(null); return;
        }
        if (drawerOpen) { closeDrawer(); return; }
        if ("intro".equals(screenName)) {
            if (introReplay) { finishIntro(); return; }
            if (introPage > 0) { introPage--; showIntro(); return; }
        }
        if (appEntered && tab != 0) { showTab(0); return; }
        super.onBackPressed();
    }

    void showIntro() {
        screenName = "intro";
        // 三页首次介绍全部用用户原图（图内自带跳过/箭头/开始按钮/页码）。
        // 完整显示不裁切（FIT_CENTER）：任何机型比例下按钮/页码都完整可见，
        // 图片以外的区域用与天空一致的蓝色渐变补边（上深蓝、下浅蓝），无黑边白边。
        final String[] introImgs = {"intro_welcome", "intro_platforms", "intro_journey"};
        if (introPage < 0) introPage = 0;
        if (introPage > introImgs.length - 1) introPage = introImgs.length - 1;
        FrameLayout root2 = new FrameLayout(this);
        GradientDrawable sky = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF17162B, 0xFF526BCE, 0xFF8B7CFF});
        root2.setBackground(sky);
        final ImageView introImg = new ImageView(this);
        introImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root2.addView(introImg, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root2);

        final Runnable render = new Runnable() {
            public void run() {
                int res = getResources().getIdentifier(
                        introImgs[introPage], "drawable", getPackageName());
                if (res != 0) introImg.setImageResource(res);
                int dir = lastIntroPage < 0 ? 0
                        : (introPage > lastIntroPage ? 1
                                : (introPage < lastIntroPage ? -1 : 0));
                lastIntroPage = introPage;
                introImg.animate().cancel();
                introImg.setAlpha(0f);
                introImg.setTranslationX(dp(30 * dir));
                introImg.setScaleX(dir == 0 ? 0.98f : 1f);
                introImg.setScaleY(dir == 0 ? 0.98f : 1f);
                introImg.animate().alpha(1f).translationX(0)
                        .scaleX(1f).scaleY(1f)
                        .setDuration(300).setInterpolator(DECEL).start();
            }
        };
        // 左右滑动翻页；点图内跳过/箭头/「开始旅程」区域。
        // 热区按图片实际显示矩形换算（FIT_CENTER 居中后的矩形），
        // 不按全屏比例，补边机型上也对得准；热区适当放大好点。
        root2.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    downX = e.getX(); downY = e.getY();
                } else if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (dx < -dp(56) && introPage < introImgs.length - 1) {
                        introPage++; render.run(); // 左滑下一页
                    } else if (dx > dp(56) && introPage > 0) {
                        introPage--; render.run(); // 右滑上一页
                    } else if (Math.abs(dx) < dp(24) && Math.abs(dy) < dp(24)) {
                        // 图片实际显示矩形
                        float iw = 941f, ih = 1671f;
                        Drawable d = introImg.getDrawable();
                        if (d != null && d.getIntrinsicWidth() > 0
                                && d.getIntrinsicHeight() > 0) {
                            iw = d.getIntrinsicWidth();
                            ih = d.getIntrinsicHeight();
                        }
                        float scale = Math.min(v.getWidth() / iw, v.getHeight() / ih);
                        float dispW = iw * scale, dispH = ih * scale;
                        float left = (v.getWidth() - dispW) / 2f;
                        float top = (v.getHeight() - dispH) / 2f;
                        float fx = (e.getX() - left) / Math.max(1f, dispW);
                        float fy = (e.getY() - top) / Math.max(1f, dispH);
                        boolean skip = fx > 0.68f && fx < 1.08f
                                && fy > -0.06f && fy < 0.13f;
                        boolean arrow = fx > 0.64f && fx < 1.08f
                                && fy > 0.80f && fy < 1.08f;
                        if (introPage == 0) {
                            // 第 1 页无跳过，点右下箭头进第 2 页
                            if (arrow) { introPage = 1; render.run(); }
                        } else if (introPage == 1) {
                            if (skip) finishIntro();
                            else if (arrow) { introPage = 2; render.run(); }
                        } else {
                            // 第 3 页点「开始旅程」大按钮或右上跳过
                            boolean start = fx > 0.08f && fx < 0.92f
                                    && fy > 0.74f && fy < 0.96f;
                            if (skip || start) finishIntro();
                        }
                    }
                }
                return true;
            }
        });
        render.run();
    }

    /** 密码输入行：输入框 + 小眼睛显隐。 */
    LinearLayout passwordRow(String hint, final EditText[] holder) {
        LinearLayout r = row();
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.setMargins(0, dp(4), 0, dp(14));
        r.setLayoutParams(rp);
        final EditText e = input(hint, "", true);
        e.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        holder[0] = e;
        r.addView(e);
        r.addView(spacer(8));
        final FrameLayout eye = iconButton("ic_eye", "显示或隐藏密码");
        eye.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(52)));
        final boolean[] shown = {false};
        eye.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                shown[0] = !shown[0];
                int pos = e.getSelectionStart();
                e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | (shown[0] ? android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                                : android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD));
                if (pos >= 0) e.setSelection(Math.min(pos, e.getText().length()));
                eye.removeAllViews();
                ImageView iv = iconView(shown[0] ? "ic_eye_off" : "ic_eye", 22, INK);
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(22), dp(22));
                p.gravity = Gravity.CENTER;
                eye.addView(iv, p);
            }
        });
        r.addView(eye);
        return r;
    }

    void showAgreement(String kind, final CheckBox toCheck) {
        String title, body;
        if ("privacy".equals(kind)) { title = "隐私协议"; body = Agreements.PRIVACY; }
        else if ("terms".equals(kind)) { title = "使用协议"; body = Agreements.TERMS; }
        else { title = "开源协议（MIT）"; body = Agreements.MIT; }
        TextView text = tv(body, 14, INK, false);
        text.setTextIsSelectable(true);
        text.setLineSpacing(dp(4), 1f);
        text.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(text);
        AlertDialog.Builder b = dlg().setTitle(title).setView(sv);
        if (toCheck != null) {
            b.setPositiveButton("同意并勾选", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    toCheck.setChecked(true);
                    updateAccountContinue();
                }
            });
            b.setNegativeButton("关闭", null);
        } else {
            b.setPositiveButton("关闭", null);
        }
        b.show();
    }

    Button accountContinueBtn;
    TextView accountErrorText;
    void updateAccountContinue() {
        if (accountContinueBtn == null) return;
        boolean allAgreed = true;
        for (int i = 0; i < 3; i++)
            if (agreeBoxes[i] == null || !agreeBoxes[i].isChecked()) allAgreed = false;
        setEnabledAnimated(accountContinueBtn, allAgreed);
        if (accountErrorText != null && !allAgreed)
            accountErrorText.setText(tr("勾选全部三份协议后才能继续，点协议名可看全文"));
    }

    void showAccountSetup() {
        screenName = "account";
        FrameLayout root2 = preAppRoot();
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(36), dp(24), dp(28));
        LinearLayout head = row();
        head.addView(logoView(52));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        titles.addView(tv("设置新密码", 21, INK, true));
        titles.addView(tv("用户名固定 skybot，设置自己的密码后继续使用", 12, MUTED, false));
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(head);

        LinearLayout form = card();
        LinearLayout.LayoutParams formLp = new LinearLayout.LayoutParams(-1, -2);
        formLp.setMargins(0, dp(16), 0, dp(5));
        form.setLayoutParams(formLp);
        form.addView(label("用户名"));
        acctUserInput = input("skybot", "skybot", false);
        acctUserInput.setEnabled(false);
        form.addView(acctUserInput);
        form.addView(label("密码（至少 8 位，只存加盐哈希，不存明文）"));
        EditText[] pwHolder = new EditText[1];
        form.addView(passwordRow("设置密码", pwHolder));
        acctPwInput = pwHolder[0];
        // 强度条
        LinearLayout strengthRow = row();
        final View[] segs = new View[4];
        for (int i = 0; i < 4; i++) {
            segs[i] = new View(this);
            segs[i].setBackground(round(LINE, 999));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(6), 1);
            slp.setMargins(0, dp(4), dp(6), dp(4));
            strengthRow.addView(segs[i], slp);
        }
        final TextView strengthText = tv("密码强度：未填写", 12, MUTED, false);
        strengthRow.addView(strengthText);
        form.addView(strengthRow);
        form.addView(label("确认密码"));
        EditText[] pw2Holder = new EditText[1];
        form.addView(passwordRow("再输一次密码", pw2Holder));
        acctPw2Input = pw2Holder[0];
        acctPwInput.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                int score = AdminAccount.strength(s.toString());
                int color = score <= 1 ? pal.danger : score == 2 ? pal.warn : pal.success;
                for (int i = 0; i < 4; i++)
                    segs[i].setBackground(round(i < score ? color : LINE, 999));
                strengthText.setText(tr(s.length() == 0 ? "密码强度：未填写"
                        : "密码强度：" + AdminAccount.strengthLabel(score)));
                strengthText.setTextColor(s.length() == 0 ? MUTED : color);
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        box.addView(form);

        LinearLayout agreeCard = card();
        agreeCard.addView(tv("请阅读并勾选以下协议（点名称看全文）", 14, INK, true));
        String[][] agrees = {
                {"privacy", "我已阅读并同意《隐私协议》"},
                {"terms", "我已阅读并同意《使用协议》"},
                {"mit", "我已阅读并同意《开源协议（MIT）》"}};
        for (int i = 0; i < 3; i++) {
            final String kind = agrees[i][0];
            LinearLayout r = row();
            r.setPadding(0, dp(4), 0, dp(4));
            final CheckBox cb = new CheckBox(this);
            cb.setButtonTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{ACCENT, MUTED}));
            agreeBoxes[i] = cb;
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    updateAccountContinue();
                }
            });
            r.addView(cb);
            TextView link = tv(agrees[i][1], 14, ACCENT_DARK, false);
            link.setPadding(dp(4), dp(8), 0, dp(8));
            link.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showAgreement(kind, cb); }
            });
            r.addView(link, new LinearLayout.LayoutParams(0, -2, 1));
            agreeCard.addView(r);
        }
        box.addView(agreeCard);

        accountErrorText = tv("", 12, pal.danger, false);
        accountErrorText.setPadding(dp(2), dp(8), 0, dp(4));
        box.addView(accountErrorText);
        accountContinueBtn = btn("保存新密码并进入", true);
        accountContinueBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { submitAccountSetup(); }
        });
        box.addView(accountContinueBtn, new LinearLayout.LayoutParams(-1, -2));
        Button backIntro = btn("返回介绍页", false);
        backIntro.setOnClickListener(new View.OnClickListener() { 
            public void onClick(View v) { showIntro(); }
        });
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-1, -2);
        backLp.setMargins(0, dp(8), 0, 0);
        box.addView(backIntro, backLp);
        box.addView(tv("忘记密码没有找回通道：只能清除 App 数据后重新设置，"
                + "配置可用此前导出的备份在重设后导入恢复。设置页可开启 App 锁、修改密码。",
                12, MUTED, false));
        sv.addView(box);
        root2.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root2);
        staggerChildren(box, 8, 30, 45, 14, 280);
        addPressFeedbackRecursive(box);
        updateAccountContinue();
    }

    void submitAccountSetup() {
        String user = acctUserInput.getText().toString().trim();
        String pw = acctPwInput.getText().toString();
        String pw2 = acctPw2Input.getText().toString();
        String err = AdminAccount.validateUsername(user);
        if (err == null) err = AdminAccount.validatePassword(user, pw);
        if (err == null && !pw.equals(pw2)) err = "两次输入的密码不一致";
        boolean allAgreed = true;
        for (int i = 0; i < 3; i++)
            if (agreeBoxes[i] == null || !agreeBoxes[i].isChecked()) allAgreed = false;
        if (err == null && !allAgreed) err = "请先勾选全部三份协议";
        if (err != null) {
            accountErrorText.setText(tr(err));
            toast(err);
            return;
        }
        if (!AdminAccount.changePassword(core, pw)) {
            accountErrorText.setText(tr("密码保存失败，请重试"));
            return;
        }
        AdminAccount.startSession(core);
        core.setCfg("agreementsVersion", Agreements.VERSION);
        core.setCfg("agreementsAt", new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date()));
        toast("新密码已保存");
        if (!core.cfgB("onboardDone", false)) showOnboardChoice();
        else enterApp(0, null);
    }

    /** 新手连接设置入口（可跳过，和首次账号流程分开）。 */
    void showOnboardChoice() {
        screenName = "onboard";
        FrameLayout root2 = preAppRoot();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(32), dp(72), dp(32), dp(40));
        ImageView logo = logoView(104);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(104), dp(104));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        logo.setLayoutParams(lp);
        box.addView(logo);
        TextView title = tv("连接微信 / QQ 开始聊", 22, INK, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(18), 0, dp(6));
        box.addView(title);
        TextView desc = tv("花一分钟扫码连上微信或 QQ、填好模型就能聊了。"
                + "也可以先跳过，之后在机器人页和 试聊页慢慢设置。", 14, MUTED, false);
        desc.setGravity(Gravity.CENTER);
        box.addView(desc);
        Button setup = btn("开始设置", true);
        setup.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfgB("onboardDone", true);
                enterApp(1, "platform-wechat");
            }
        });
        LinearLayout.LayoutParams setupLp = new LinearLayout.LayoutParams(-1, -2);
        setupLp.setMargins(0, dp(26), 0, dp(10));
        box.addView(setup, setupLp);
        Button skip = btn("跳过，稍后设置", false);
        skip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfgB("onboardDone", true);
                enterApp(0, null);
            }
        });
        box.addView(skip, new LinearLayout.LayoutParams(-1, -2));
        root2.addView(box, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root2);
        staggerChildren(box, 7, 30, 50, 14, 300);
        animateIn(logo, 0, 12, 0.9f, 320);
    }

    void showUnlock() {
        screenName = "unlock";
        FrameLayout root2 = preAppRoot();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(32), dp(72), dp(32), dp(40));
        ImageView logo = logoView(96);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(96), dp(96));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        logo.setLayoutParams(lp);
        box.addView(logo);
        TextView title = tv("登录 SkyBOT", 22, INK, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(18), 0, dp(4));
        box.addView(title);
        TextView desc = tv("用户名固定 skybot；初始密码在日志里，"
                + "登录后请设置自己的密码。登录一次保留 30 天。", 13, MUTED, false);
        desc.setGravity(Gravity.CENTER);
        box.addView(desc);
        EditText[] pwHolder = new EditText[1];
        LinearLayout pwRow = passwordRow("输入密码", pwHolder);
        unlockPwInput = pwHolder[0];
        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(-1, -2);
        pwLp.setMargins(0, dp(22), 0, dp(6));
        box.addView(pwRow, pwLp);
        final TextView errText = tv("", 12, pal.danger, false);
        errText.setGravity(Gravity.CENTER);
        box.addView(errText);
        final Button unlock = btn("登录", true);
        unlock.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String pw = unlockPwInput.getText().toString();
                if (AdminAccount.verify(core, "skybot", pw)) {
                    unlockFails = 0;
                    AdminAccount.startSession(core);
                    if (AdminAccount.mustChangePassword(core))
                        showAccountSetup();
                    else if (!core.cfgB("onboardDone", false))
                        showOnboardChoice();
                    else enterApp(0, null);
                } else {
                    unlockFails++;
                    unlockPwInput.setText("");
                    // 密码错误轻抖一下
                    unlockPwInput.animate().translationX(dp(8))
                            .setDuration(60).withEndAction(new Runnable() {
                                public void run() {
                                    unlockPwInput.animate()
                                            .translationX(-dp(6))
                                            .setDuration(70)
                                            .withEndAction(new Runnable() {
                                                public void run() {
                                                    unlockPwInput.animate()
                                                            .translationX(0)
                                                            .setDuration(80)
                                                            .start();
                                                }
                                            }).start();
                                }
                            }).start();
                    if (unlockFails >= 5) {
                        setEnabledAnimated(unlock, false);
                        errText.setText(tr("密码错误次数太多，30 秒后再试"));
                        handler.postDelayed(new Runnable() {
                            public void run() {
                                unlockFails = 0;
                                setEnabledAnimated(unlock, true);
                                errText.setText("");
                            }
                        }, 30000);
                    } else {
                        errText.setText(tr("密码不对，再试一次（还可试 "
                                + (5 - unlockFails) + " 次）"));
                    }
                }
            }
        });
        LinearLayout.LayoutParams unlockLp = new LinearLayout.LayoutParams(-1, -2);
        unlockLp.setMargins(0, dp(10), 0, dp(10));
        box.addView(unlock, unlockLp);
        Button forgot = btn("忘记密码？", false);
        forgot.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { forgotPasswordDialog(); }
        });
        box.addView(forgot, new LinearLayout.LayoutParams(-1, -2));
        root2.addView(box, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root2);
        staggerChildren(box, 7, 30, 50, 14, 300);
        animateIn(logo, 0, 12, 0.9f, 320);
    }

    void forgotPasswordDialog() {
        dlg().setTitle("忘记管理员密码")
                .setMessage("密码只存加盐哈希、没有找回通道，开发者也无法帮你重置。\n\n"
                        + "只能这样处理：\n"
                        + "1. 到系统设置 - 应用 - Sky Bot - 存储，清除数据；\n"
                        + "2. 重新打开 App，走首次流程设置新账号；\n"
                        + "3. 如果之前导出过备份，在设置页导入备份恢复配置"
                        + "（备份不含密码哈希和密钥，模型密钥等需要重新填）。")
                .setPositiveButton("知道了", null).show();
    }

    void enterApp(int page, String anchorName) {
        appEntered = true;
        buildRoot();
        // 悬浮窗开着且权限还在：进 App 时把小球拉起来（服务已在跑则不重复）
        if (core.cfgB("floatEnabled", false) && Settings.canDrawOverlays(this)
                && !FloatService.running) {
            startFloatService();
        }
        // 进入 App 不自动启动：只显示界面和「SkyBOT已停止」，
        // 用户点首页启动按钮才启动。已在运行的不重复拉起、也不擅自停掉。
        core.setCfgB("autoStartOnEnter", false);
        // 不清 desiredRunning：服务异步启动中/进程被杀后粘性恢复时
        // core.running 可能暂时为 false，清掉会让服务刚起又被停、反复重启。
        pendingAnchor = anchorName;
        showTab(page);
        // 启动页 -> 首页过渡
        if (root != null) {
            root.setAlpha(0f); root.setTranslationY(dp(18));
            root.setScaleX(0.99f); root.setScaleY(0.99f);
            root.animate().alpha(1f).translationY(0)
                    .scaleX(1f).scaleY(1f)
                    .setDuration(340).setInterpolator(DECEL).start();
        }
        handler.postDelayed(new Runnable() {
            public void run() {
                tickCount++;
                refreshHeader();
                if (tab == 1) updateWxUi();
                // 首页只局部更新状态数字，绝不整页重绘（重绘会让滚动回顶）
                if (tab == 0) updateHomeDynamic();
                handler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    void buildRoot() {
        toastBanner = null;
        toastBannerText = null;
        root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{BG1, BG2});
        root.setBackground(bg);
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);

        // header
        LinearLayout head = row();
        head.setPadding(dp(14), dp(16), dp(14), dp(8));
        FrameLayout menu = iconButton("ic_menu", "菜单");
        menu.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openDrawer(); }
        });
        head.addView(menu, new LinearLayout.LayoutParams(dp(44), dp(44)));
        // 顶栏只留抽屉按钮、标题、选项；运行状态只在总览页状态胶囊里显示，
        // 右上角不放已停止/正在运行胶囊，也不放头像。
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        titleView = tv(core.botName(), 22, INK, true);
        titles.addView(titleView);
        subtitleView = tv(PAGE_NAMES[tab], 13, MUTED, false);
        titles.addView(subtitleView);
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        // 顶栏深浅一键切换（照预览右上角）：当前深色显示太阳切浅色，反之月亮切深色；
        // 跟随系统时切到与当前相反的固定档，选项菜单里仍可改回跟随系统。
        FrameLayout themeBtn = iconButton(dark ? "ic_sun" : "ic_moon",
                dark ? "切换浅色" : "切换深色");
        themeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                setThemeMode(dark ? ThemePalette.MODE_LIGHT : ThemePalette.MODE_DARK);
            }
        });
        LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        themeLp.setMargins(0, 0, dp(6), 0);
        head.addView(themeBtn, themeLp);
        // AstrBot 式顶栏入口：三点图标 +「选项」文字，不做大块按钮。
        LinearLayout optionsBtn = row();
        optionsBtn.setPadding(dp(6), dp(8), dp(2), dp(8));
        optionsBtn.setContentDescription("选项");
        optionsBtn.addView(iconView("ic_more_vert", 20, INK));
        TextView optionsText = tv("选项", 15, INK, false);
        optionsText.setPadding(dp(2), 0, 0, 0);
        optionsBtn.addView(optionsText);
        pressFeedback(optionsBtn, 0.94f);
        optionsBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { optionsMenuDialog(v); }
        });
        head.addView(optionsBtn);
        main.addView(head);
        staggerChildren(head, 5, 20, 40, 8, 240);
        if (themeAnimating) {
            themeAnimating = false;
            themeBtn.setRotation(-90f);
            themeBtn.animate().rotation(0f)
                    .setDuration(320).setInterpolator(OVERSHOOT).start();
        }

        scroll = new ScrollView(this);
        pageBox = new LinearLayout(this);
        pageBox.setOrientation(LinearLayout.VERTICAL);
        pageBox.setPadding(dp(16), dp(6), dp(16), dp(36));
        scroll.addView(pageBox);
        main.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        root.addView(main, new FrameLayout.LayoutParams(-1, -1));

        // 插件页右下角悬浮按钮（照 AstrBot）：小刷新在上、大加号在下，
        // 加号点开选本地 zip 导入自己的 Python 插件。只在插件页显示。
        pluginFabView = new LinearLayout(this);
        pluginFabView.setOrientation(LinearLayout.VERTICAL);
        pluginFabView.setGravity(Gravity.RIGHT);
        Button fabRefresh = btnIcon("", "ic_restart", false);
        fabRefresh.setContentDescription("刷新插件");
        fabRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (pluginTab == 1) fetchGithubMarketUi();
                else { core.pluginManager.loadAll(); showTab(4); }
            }
        });
        Button fabAdd = btn("+", true);
        fabAdd.setTextSize(26 * fontScale);
        fabAdd.setContentDescription("导入插件");
        fabAdd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { importPluginZip(); }
        });
        LinearLayout.LayoutParams frp = new LinearLayout.LayoutParams(dp(44), dp(44));
        frp.gravity = Gravity.RIGHT;
        frp.setMargins(0, 0, dp(6), dp(10));
        pluginFabView.addView(fabRefresh, frp);
        pluginFabView.addView(fabAdd, new LinearLayout.LayoutParams(dp(56), dp(56)));
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(-2, -2);
        fabLp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
        fabLp.setMargins(0, 0, dp(18), dp(22));
        pluginFabView.setVisibility(View.GONE);
        root.addView(pluginFabView, fabLp);

        // drawer
        drawerMask = new View(this);
        drawerMask.setBackgroundColor(0x610F2233);
        drawerMask.setVisibility(View.GONE);
        drawerMask.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeDrawer(); }
        });
        root.addView(drawerMask, new FrameLayout.LayoutParams(-1, -1));
        drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(pal.drawerBg);
        drawer.setVisibility(View.GONE);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        drawerWidthDp = Math.min(320, (int) (screenW * 0.84f
                / getResources().getDisplayMetrics().density));
        FrameLayout.LayoutParams dp2 = new FrameLayout.LayoutParams(dp(drawerWidthDp), -1);
        dp2.gravity = Gravity.LEFT;
        root.addView(drawer, dp2);
        setContentView(root);
        refreshHeader();
    }

    void themeModeDialog() {
        final String[] modes = {ThemePalette.MODE_LIGHT, ThemePalette.MODE_DARK,
                ThemePalette.MODE_SYSTEM};
        String[] labels = {"浅色\n明亮界面，白天看更清楚", "深色\n深色界面，晚上不刺眼",
                "跟随系统\n当前系统是" + (ThemePalette.systemDark(this) ? t("深色", "Dark") : t("浅色", "Light"))};
        int checked = 0;
        for (int i = 0; i < modes.length; i++)
            if (modes[i].equals(themeMode())) checked = i;
        dlg().setTitle("外观")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        setThemeMode(modes[which]);
                    }
                })
                .setNegativeButton("取消", null).show();
    }
    /**
     * 右上「选项」菜单（照 AstrBot）：锚定顶栏右上角的下拉小菜单，
     * 不是居中大弹窗。圆角卡片、图标+文字行、细分隔线；主题行右侧
     * 显示当前模式，点开在菜单内展开三档；锁定行红色。点菜单外关闭。
     */
// ================= 四语言（简体/繁體/日本語/English） =================
    // 中央字典 + 短语替换，覆盖抽屉/页面标题/按钮/弹窗/toast/状态词/空状态/市场界面词；
    // 用户数据（机器人名、插件名、聊天内容、日志原文）不翻译：只匹配已知界面词。
    String uiLang() {
        String l = core == null ? "zh" : core.cfg("language", "zh");
        if ("zh-TW".equals(l) || "ja".equals(l) || "en".equals(l)) return l;
        return "zh";
    }
    String langLabel(String lang) {
        if ("zh-TW".equals(lang)) return "繁體中文";
        if ("ja".equals(lang)) return "日本語";
        if ("en".equals(lang)) return "English";
        return "简体中文";
    }
    void setLanguage(String lang) {
        core.setCfgCommit("language", lang);
        // 整树重绘当前页（保留页签/滚动/抽屉），带主题同款交叉淡入
        applyThemeAnimated();
        toast(tr("语言：") + langLabel(lang));
    }
    String t(String zh, String en) {
        String l = uiLang();
        if ("en".equals(l)) return en;
        if ("zh".equals(l)) return zh;
        return tr(zh);
    }
    static final String[][] I18N_EN = {
        {"总览", "Overview"},
        {"机器人", "Bots"},
        {"模型提供商", "Model Providers"},
        {"插件", "Plugins"},
        {"配置文件", "Config Profiles"},
        {"数据与日志", "Data & Logs"},
        {"人格设定", "Personas"},
        {"知识库", "Knowledge Base"},
        {"未来任务", "Scheduled Tasks"},
        {"系统设置", "Settings"},
        {"试聊", "Try Chat"},
        {"更新", "Updates"},
        {"系统", "System"},
        {"扩展", "Extensions"},
        {"选项", "Options"},
        {"主题", "Theme"},
        {"语言", "Language"},
        {"浅色", "Light"},
        {"深色", "Dark"},
        {"跟随系统", "System"},
        {"当前", "Current"},
        {"检查更新", "Check for Updates"},
        {"修改账户", "Change Account"},
        {"锁定", "Lock"},
        {"菜单", "Menu"},
        {"关闭菜单", "Close menu"},
        {"服务运行中", "Service running"},
        {"服务已停止", "Service stopped"},
        {"在总览点启动", "Start it from Overview"},
        {"手机直跑 · 不用服务器", "Runs on your phone · No server needed"},
        {"取消", "Cancel"},
        {"知道了", "Got it"},
        {"关闭", "Close"},
        {"保存", "Save"},
        {"删除", "Delete"},
        {"确认", "Confirm"},
        {"重试", "Retry"},
        {"刷新", "Refresh"},
        {"搜索", "Search"},
        {"安装", "Install"},
        {"卸载", "Uninstall"},
        {"编辑", "Edit"},
        {"复制", "Copy"},
        {"查看", "View"},
        {"打开", "Open"},
        {"展开", "Expand"},
        {"收起", "Collapse"},
        {"选择", "Select"},
        {"全部", "All"},
        {"自定义", "Custom"},
        {"不使用", "None"},
        {"不选", "None"},
        {"无", "None"},
        {"未知", "Unknown"},
        {"已保存", "Saved"},
        {"已删除", "Deleted"},
        {"已安装", "Installed"},
        {"已连接", "Connected"},
        {"未连接", "Not connected"},
        {"已断开", "Disconnected"},
        {"已失效", "Expired"},
        {"已停止", "Stopped"},
        {"已关闭", "Off"},
        {"已开启", "On"},
        {"已启用", "Enabled"},
        {"已停用", "Disabled"},
        {"运行中", "Running"},
        {"运行正常", "Running normally"},
        {"启动", "Start"},
        {"重启", "Restart"},
        {"停止", "Stop"},
        {"发送", "Send"},
        {"清空", "Clear"},
        {"备份", "Backup"},
        {"恢复", "Restore"},
        {"导入", "Import"},
        {"导出", "Export"},
        {"分享", "Share"},
        {"下载", "Download"},
        {"上传", "Upload"},
        {"创建", "Create"},
        {"新增", "Add"},
        {"添加", "Add"},
        {"完成", "Done"},
        {"失败", "Failed"},
        {"成功", "Success"},
        {"错误", "Error"},
        {"警告", "Warning"},
        {"说明", "Details"},
        {"关于", "About"},
        {"帮助", "Help"},
        {"外观", "Appearance"},
        {"常规", "General"},
        {"网络", "Network"},
        {"安全", "Security"},
        {"维护", "Maintenance"},
        {"统计", "Stats"},
        {"对话", "Chat"},
        {"日志", "Logs"},
        {"追踪", "Traces"},
        {"会话", "Sessions"},
        {"消息", "Messages"},
        {"模型", "Model"},
        {"提供商", "Provider"},
        {"人设", "Persona"},
        {"人格", "Persona"},
        {"技能", "Skills"},
        {"工具", "Tools"},
        {"分类", "Categories"},
        {"名称", "Name"},
        {"作者", "Author"},
        {"版本", "Version"},
        {"星标", "Stars"},
        {"权限", "Permissions"},
        {"状态", "Status"},
        {"类型", "Type"},
        {"来源", "Source"},
        {"地址", "Address"},
        {"端口", "Port"},
        {"账号", "Account"},
        {"密码", "Password"},
        {"用户名", "Username"},
        {"邮箱", "Email"},
        {"密钥", "API Key"},
        {"温度", "Temperature"},
        {"时区", "Timezone"},
        {"镜像", "Mirror"},
        {"镜像源", "Mirror source"},
        {"存储", "Storage"},
        {"内存", "Memory"},
        {"电池", "Battery"},
        {"通知", "Notifications"},
        {"自启动", "Auto-start"},
        {"唤醒锁", "Wake Lock"},
        {"悬浮窗小球", "Floating Ball"},
        {"测试版", "Beta"},
        {"计划", "Planned"},
        {"已内置", "Built-in"},
        {"去设置", "Set up"},
        {"去配置", "Configure"},
        {"去开启", "Enable"},
        {"已完成", "Done"},
        {"未填写", "Not set"},
        {"未设置", "Not set"},
        {"未命名", "Untitled"},
        {"未知作者", "Unknown author"},
        {"当前选择", "Current selection"},
        {"点选切换到这一项", "Tap to switch to this item"},
        {"点一张卡片选择，带勾的是当前选择", "Tap a card to select; the check marks the current choice"},
        {"没有符合的选项", "No matching options"},
        {"搜索名称或地址", "Search name or address"},
        {"加载中…", "Loading…"},
        {"正在加载配置…", "Loading config…"},
        {"正在加载插件…", "Loading plugins…"},
        {"正在准备连接…", "Preparing connections…"},
        {"早上好", "Good morning"},
        {"上午好", "Good morning"},
        {"中午好", "Good noon"},
        {"下午好", "Good afternoon"},
        {"晚上好", "Good evening"},
        {"夜深了", "It's late"},
        {"SkyBOT正在运行", "SkyBOT is running"},
        {"SkyBOT已停止", "SkyBOT is stopped"},
        {"今日 Token 使用量", "Tokens used today"},
        {"今日消息量", "Messages today"},
        {"今日消息", "Messages today"},
        {"今日 Token", "Tokens today"},
        {"活跃会话", "Active sessions"},
        {"系统状态", "System Status"},
        {"运行时长", "Uptime"},
        {"快速引导", "Quick Setup"},
        {"相关资源", "Resources"},
        {"配置 AI 模型", "Configure AI Model"},
        {"配置平台机器人", "Configure Platform Bots"},
        {"保活设置", "Keep-alive Settings"},
        {"插件市场", "Plugin Market"},
        {"已安装的 Python 插件", "Installed Python Plugins"},
        {"刷新市场", "Refresh Market"},
        {"正在获取市场…", "Fetching market…"},
        {"SkyBOT 市场", "SkyBOT Market"},
        {"AstrBot 市场", "AstrBot Market"},
        {"搜索插件名 / 作者 / 简介", "Search plugin name / author / description"},
        {"刷新插件", "Refresh plugins"},
        {"导入插件", "Import plugin"},
        {"删除插件", "Delete Plugin"},
        {"打开面板", "Open Panel"},
        {"插件配置", "Plugin Config"},
        {"选择面板", "Choose Panel"},
        {"一键安装示例插件（/hello）", "Install example plugin (/hello)"},
        {"从 GitHub 获取并安装", "Fetch & Install from GitHub"},
        {"下载并导入 AstrBot 插件", "Download & Import AstrBot Plugin"},
        {"保存索引并刷新", "Save Index & Refresh"},
        {"检查中…", "Checking…"},
        {"测试中…", "Testing…"},
        {"已是最新", "Up to date"},
        {"有新版本", "New version available"},
        {"应用内下载安装", "Download & Install in App"},
        {"稍后再说", "Later"},
        {"更新日志", "Changelog"},
        {"版本列表", "Versions"},
        {"当前版本", "Current Version"},
        {"重新检查", "Check Again"},
        {"包含预发布版本", "Include pre-releases"},
        {"正在获取更新日志…", "Fetching changelog…"},
        {"正在获取版本列表…", "Fetching versions…"},
        {"暂无更新日志。", "No changelog yet."},
        {"仓库还没有发布版本。", "No releases in the repo yet."},
        {"版本列表加载失败。", "Failed to load versions."},
        {"暂无版本。", "No versions yet."},
        {"发布时间", "Published"},
        {"预发布", "Pre-release"},
        {"当前版本）", "current version)"},
        {"可更新", "Update available"},
        {"创建机器人", "+  Create Bot"},
        {"更多平台", "More Platforms"},
        {"消息平台", "Messaging Platforms"},
        {"平台与消息", "Platforms & Messages"},
        {"访问控制", "Access Control"},
        {"识图", "Vision"},
        {"生图", "Image Generation"},
        {"语音转文字", "Speech to Text"},
        {"文字转语音", "Text to Speech"},
        {"重排", "Rerank"},
        {"语音", "Voice"},
        {"图片", "Image"},
        {"文件", "File"},
        {"群聊", "Group chat"},
        {"私聊", "Private chat"},
        {"管理员", "Admin"},
        {"白名单", "Whitelist"},
        {"黑名单", "Blacklist"},
        {"唤醒词", "Wake words"},
        {"回复长度", "Reply length"},
        {"简短", "Short"},
        {"适中", "Medium"},
        {"详细", "Detailed"},
        {"系统提示", "System prompt"},
        {"性格", "Personality"},
        {"称呼", "Addressing"},
        {"长期记忆", "Long-term memory"},
        {"记忆", "Memory"},
        {"知识库多库", "Multiple knowledge bases"},
        {"创建知识库", "Create Knowledge Base"},
        {"保存名字", "Save Name"},
        {"机器人名字", "Bot Name"},
        {"上传头像", "Upload Avatar"},
        {"恢复默认", "Restore Default"},
        {"圆形裁切头像", "Circular avatar crop"},
        {"预置头像（点一下切换）", "Preset avatars (tap to switch)"},
        {"头像历史（点一下切回）", "Avatar history (tap to restore)"},
        {"主题色（浅蓝默认，点色板切换并保存）", "Theme color (tap a swatch to switch & save)"},
        {"深浅外观（立即生效并保存，重启保留）", "Light/Dark (applies immediately, kept after restart)"},
        {"字体大小", "Font Size"},
        {"小", "Small"},
        {"标准", "Standard"},
        {"大", "Large"},
        {"浅蓝", "Light Blue"},
        {"紫色", "Purple"},
        {"粉色", "Pink"},
        {"绿色", "Green"},
        {"橙色", "Orange"},
        {"上传背景图", "Upload Background Image"},
        {"首页卡片排序", "Home Card Order"},
        {"桌面小组件", "Home Widgets"},
        {"未开启", "Off"},
        {"开机自启动", "Start on Boot"},
        {"运行与保活", "Runtime & Keep-alive"},
        {"数据与备份", "Data & Backup"},
        {"账号与安全", "Account & Security"},
        {"App 锁", "App Lock"},
        {"修改密码", "Change Password"},
        {"忘记密码？", "Forgot password?"},
        {"解锁", "Unlock"},
        {"重新查看介绍", "View Intro Again"},
        {"导出备份", "Export Backup"},
        {"导入备份", "Import Backup"},
        {"崩溃日志", "Crash Log"},
        {"诊断", "Diagnostics"},
        {"开始诊断", "Run Diagnostics"},
        {"导出诊断包", "Export Diagnostics"},
        {"连接诊断", "Connection Diagnostics"},
        {"错误诊断", "Error Diagnostics"},
        {"清空全部上下文", "Clear All Context"},
        {"导出记录", "Export Records"},
        {"消息记录", "Message Records"},
        {"会话管理", "Session Management"},
        {"清空缓存", "Clear Cache"},
        {"缓存清理", "Cache Cleanup"},
        {"插件更新检查", "Plugin Update Check"},
        {"重启 SkyBOT", "Restart SkyBOT"},
        {"关于 SkyBOT", "About SkyBOT"},
        {"开源协议（MIT）", "Open Source License (MIT)"},
        {"隐私协议", "Privacy Policy"},
        {"使用协议", "Terms of Service"},
        {"设置本机管理员账号", "Set Up Local Admin Account"},
        {"创建账号并进入", "Create Account & Enter"},
        {"返回介绍页", "Back to Intro"},
        {"开始设置", "Start Setup"},
        {"跳过，稍后设置", "Skip for now"},
        {"连接微信 / QQ 开始聊", "Connect WeChat / QQ to start chatting"},
        {"显示或隐藏密码", "Show or hide password"},
        {"新密码", "New Password"},
        {"确认密码", "Confirm Password"},
        {"密码强度：未填写", "Password strength: not entered"},
        {"名字不能为空", "Name cannot be empty"},
        {"请选择", "Please select"},
        {"选择人设", "Choose Persona"},
        {"选择配置文件", "Choose Config Profile"},
        {"选择试聊配置文件", "Choose Try-chat Profile"},
        {"选择模型", "Choose Model"},
        {"选择提供商", "Choose Provider"},
        {"不使用知识库（点选）", "No knowledge base (tap to choose)"},
        {"本机通知", "Local Notification"},
        {"微信", "WeChat"},
        {"企业微信", "WeCom"},
        {"飞书", "Feishu"},
        {"钉钉", "DingTalk"},
        {"群公告", "Group announcements"},
        {"禁言踢人", "Mute / Kick"},
        {"自动化", "Automation"},
        {"群管理", "Group management"},
        {"仅错误", "Errors only"},
        {"全部日志", "All logs"},
        {"分享日志", "Share Logs"},
        {"导出 Trace", "Export Trace"},
        {"任务内容", "Task content"},
        {"每天重复", "Repeat daily"},
        {"立即执行", "Run Now"},
        {"创建任务", "Create Task"},
        {"定时任务", "Scheduled Tasks"},
        {"记住轮数", "Remembered turns"},
        {"邀请链接", "Invite Link"},
        {"重新扫码", "Scan Again"},
        {"断开", "Disconnect"},
        {"连接", "Connect"},
        {"验证", "Verify"},
        {"保存配置", "Save Config"},
        {"保存设置", "Save Settings"},
        {"保存 Token 设置", "Save Token Settings"},
        {"每日 Token 上限", "Daily Token Limit"},
        {"每日上限（Token）", "Daily limit (tokens)"},
        {"每千 Token 单价（元，可选）", "Price per 1K tokens (CNY, optional)"},
        {"聊天试聊", "Try Chat"},
        {"发消息试聊", "Send a message to try"},
        {"你好，今天想聊什么？", "Hi, what would you like to chat about today?"},
        {"思考中…", "Thinking…"},
        {"无回复", "No reply"},
        {"试聊已切换到这个配置文件", "Try chat switched to this profile"},
        {"镜像源已切换", "Mirror switched"},
        {"当前镜像源", "Current mirror"},
        {"自定义镜像源地址（留空不用）", "Custom mirror URL (leave empty to ignore)"},
        {"包名（多个用空格分开，可带版本如 requests==2.32.0）", "Package names (space-separated, e.g. requests==2.32.0)"},
        {"安装库", "Install Packages"},
        {"已安装的库", "Installed Packages"},
        {"共", "Total"},
        {"个功能", "features"},
        {"已启用内置", "built-ins enabled"},
        {"没找到这个插件，换个关键词或分类试试", "No plugin found; try another keyword or category"},
        {"还没有 Python 插件。点右下角加号导入本地 zip，从 GitHub 或市场安装，或一键装示例插件", "No Python plugins yet. Tap + to import a local zip, install from GitHub/market, or install the example."},
        {"还没有会话。QQ / 微信发消息或试聊后会出现在这里", "No sessions yet. They appear after QQ/WeChat messages or try chat."},
        {"还没有消息记录，收到第一条消息后会出现在这里", "No message records yet; they appear after the first message."},
        {"还没有长期记忆。聊天时发「记住：我喜欢喝奶茶」就会记下来", "No long-term memory yet. Send “remember: I like milk tea” in chat to save one."},
        {"还没有定时任务。创建后到点会发到所选平台", "No scheduled tasks yet. They will send to the chosen platform on time."},
        {"暂无机器人，点「创建机器人」新建一个", "No bots yet. Tap “Create Bot” to add one."},
        {"插件已启用", "Plugin enabled"},
        {"插件已停用", "Plugin disabled"},
        {"插件配置已保存，插件已重载", "Plugin config saved and reloaded"},
        {"插件配置已保存", "Plugin config saved"},
        {"示例插件已安装，在聊天里发 /hello 试试", "Example plugin installed; send /hello in chat"},
        {"市场已刷新", "Market refreshed"},
        {"正在下载", "Downloading"},
        {"下载完成", "Download complete"},
        {"下载更新失败", "Update download failed"},
        {"检查更新失败。", "Update check failed."},
        {"暂时拿不到更新日志，检查网络后点重新检查。", "Changelog unavailable; check network and retry."},
        {"外观：", "Appearance: "},
        {"语言：", "Language: "},
        {"作者：", "Author: "},
        {"权限：", "Permissions: "},
        {"当前：", "Current: "},
        {"版本 ", "Version "},
        {"失败：", "Failed: "},
        {"成功：", "Success: "},
        {"说明：", "Note: "},
        {"类型：", "Type: "},
        {"来源：", "Source: "},
        {"会话：", "Session: "},
        {"插件：", "Plugin: "},
        {"关闭 ", "Close "},
        {"删除「", "Delete “"},
        {"人设「", "Persona “"},
        {"」· 模型 ", "” · Model "},
        {"（点选切换）", "(tap to switch)"},
        {"（点选）", "(tap to choose)"},
        {"（点选切换，保存后生效）", "(tap to switch, applies after save)"},
        {" 在线", " online"},
        {" 个", " "},
        {" 条", " "},
        {" 次）", " tries)"},
        {"秒", "s"},
        {"分", "m"},
        {"小时", "h"},
        {"已用 ", "Used "},
        {"可用", "available"},
        {"开", "On"},
        {"关", "Off"},
        {"云", "Cloud"},
        {"星", "Star"},
        {"猫", "Cat"},
        {"鲸", "Whale"},
        {"完成基础配置，立即开始使用 SkyBOT。", "Finish the basic setup and start using SkyBOT."},
        {"文档与生态资源，帮助你更好地使用 SkyBOT。", "Docs and ecosystem resources to help you use SkyBOT."},
        {"人格管人设本体：名字、系统提示、性格。称呼、唤醒词、回复风格在这里是默认值，配置文件里可以覆盖，以配置文件为准。", "Personas define the character itself: name, system prompt, personality. Address, wake words and reply style here are defaults; config profiles can override them."},
        {"配置文件是最全面的设置集合：模型、人格、插件、策略都在这里，机器人绑定哪个就全按那个生效。", "A config profile is the full settings set: model, persona, plugins and policies. A bot follows whichever profile it is bound to."},
        {"对话、识图、生图、语音、重排的模型接口都在这里统一配置，配置文件里只选已配好的模型。", "Configure chat, vision, image, voice and rerank model APIs here; config profiles only pick from configured models."},
        {"把资料文本存成知识库，在配置文件里选用后，内容会注入 AI 提示，让机器人照着资料回答。本地文本版，不联网、不上传。", "Store text as a knowledge base; when selected in a config profile it is injected into the AI prompt. Local text only, no network, no upload."},
        {"定时提醒和主动消息都在这里。服务关闭时任务不会执行，启动后过期的任务会补执行一次。", "Scheduled reminders and proactive messages live here. Tasks do not run while the service is off; overdue tasks run once after start."},
        {"进入应用不会自动启动，点「启动」后 SkyBOT 才开始运行：QQ 个人号连接端口开始监听，微信 / QQ / Discord / 插件按已启用状态连接。", "Opening the app does not auto-start. Tap Start and SkyBOT begins: the QQ personal-account port listens, and WeChat / QQ / Discord / plugins connect as enabled."},
        {"数据来自 GitHub Releases（youran717/skybot），应用内下载安装包带进度，下载完弹系统安装，覆盖安装数据保留。", "Data comes from GitHub Releases (youran717/skybot). Download in-app with progress, then the system installer opens; overwrite install keeps your data."},
        {"本地运行 · 手机即服务器", "Runs locally · your phone is the server"},
        {"搜索配置文件…", "Search config profiles…"},
        {"搜索机器人…", "Search bots…"},
        {"搜索模型…", "Search models…"},
        {"搜索插件…", "Search plugins…"},
        {"搜索人设…", "Search personas…"},
        {"搜索知识库…", "Search knowledge bases…"},
    };
    static final String[][] I18N_EN_PHRASE = {
        {"插件市场", "plugin market"},
        {"模型提供商", "model provider"},
        {"配置文件", "config profile"},
        {"人格设定", "persona settings"},
        {"知识库", "knowledge base"},
        {"未来任务", "scheduled tasks"},
        {"数据与日志", "data & logs"},
        {"系统设置", "settings"},
        {"管理员账号", "admin account"},
        {"管理员", "admin"},
        {"机器人", "bot"},
        {"插件", "plugin"},
        {"人设", "persona"},
        {"模型", "model"},
        {"提供商", "provider"},
        {"市场", "market"},
        {"安装", "install"},
        {"下载", "download"},
        {"保存", "save"},
        {"删除", "delete"},
        {"关闭", "turn off"},
        {"打开", "open"},
        {"启动", "start"},
        {"重启", "restart"},
        {"停止", "stop"},
        {"连接", "connect"},
        {"断开", "disconnect"},
        {"登录", "log in"},
        {"注册", "register"},
        {"密码", "password"},
        {"账号", "account"},
        {"配置", "config"},
        {"设置", "settings"},
        {"选择", "select"},
        {"点选", "tap to select"},
        {"切换", "switch"},
        {"刷新", "refresh"},
        {"搜索", "search"},
        {"查看", "view"},
        {"编辑", "edit"},
        {"复制", "copy"},
        {"导入", "import"},
        {"导出", "export"},
        {"备份", "backup"},
        {"恢复", "restore"},
        {"更新", "update"},
        {"检查", "check"},
        {"日志", "logs"},
        {"数据", "data"},
        {"消息", "message"},
        {"会话", "session"},
        {"记忆", "memory"},
        {"权限", "permission"},
        {"作者", "author"},
        {"版本", "version"},
        {"星标", "stars"},
        {"简介", "description"},
        {"名称", "name"},
        {"地址", "address"},
        {"端口", "port"},
        {"密钥", "API key"},
        {"文件", "file"},
        {"图片", "image"},
        {"语音", "voice"},
        {"视频", "video"},
        {"网络", "network"},
        {"存储", "storage"},
        {"内存", "memory"},
        {"缓存", "cache"},
        {"通知", "notification"},
        {"外观", "appearance"},
        {"主题", "theme"},
        {"语言", "language"},
        {"字体", "font"},
        {"头像", "avatar"},
        {"名字", "name"},
        {"主页", "home"},
        {"首页", "home"},
        {"总览", "overview"},
        {"统计", "stats"},
        {"对话", "chat"},
        {"群聊", "group chat"},
        {"私聊", "private chat"},
        {"平台", "platform"},
        {"服务", "service"},
        {"运行", "running"},
        {"已连接", "connected"},
        {"未连接", "not connected"},
        {"已安装", "installed"},
        {"已启用", "enabled"},
        {"已停用", "disabled"},
        {"已保存", "saved"},
        {"已删除", "deleted"},
        {"失败", "failed"},
        {"成功", "success"},
        {"错误", "error"},
        {"警告", "warning"},
        {"未知", "unknown"},
        {"未填写", "not set"},
        {"未设置", "not set"},
        {"不能为空", "cannot be empty"},
        {"请先", "please first"},
        {"请", "please"},
        {"检查网络", "check your network"},
        {"重试", "retry"},
        {"稍后", "later"},
        {"立即", "now"},
        {"自动", "automatically"},
        {"手动", "manually"},
        {"默认", "default"},
        {"当前", "current"},
        {"全部", "all"},
        {"没有", "no"},
        {"还没有", "not yet"},
        {"暂无", "none yet"},
        {"可以", "can"},
        {"需要", "needs"},
        {"不要", "do not"},
        {"不会", "will not"},
        {"已经", "already"},
        {"正在", "in progress: "},
        {"完成", "done"},
        {"开始", "start"},
        {"结束", "end"},
        {"创建", "create"},
        {"新增", "add"},
        {"添加", "add"},
        {"清空", "clear"},
        {"清理", "clean up"},
        {"启用", "enable"},
        {"停用", "disable"},
        {"开启", "turn on"},
        {"允许", "allow"},
        {"禁止", "block"},
        {"仅", "only"},
        {"每个", "each"},
        {"每次", "every time"},
        {"每天", "daily"},
        {"今天", "today"},
        {"本机", "this device"},
        {"手机", "phone"},
        {"电脑", "computer"},
        {"浏览器", "browser"},
        {"链接", "link"},
        {"二维码", "QR code"},
        {"扫码", "scan"},
        {"微信", "WeChat"},
        {"官方", "official"},
        {"个人号", "personal account"},
        {"群", "group"},
        {"用户", "user"},
        {"好友", "friend"},
        {"回复", "reply"},
        {"发送", "send"},
        {"接收", "receive"},
        {"处理", "process"},
        {"加载", "load"},
        {"准备", "prepare"},
        {"获取", "fetch"},
        {"列表", "list"},
        {"详情", "details"},
        {"说明", "description"},
        {"提示", "note"},
        {"中文提示", "note"},
        {"检查更新", "check for updates"},
        {"新版本", "new version"},
        {"最新版本", "latest version"},
        {"覆盖安装", "overwrite install"},
        {"数据保留", "data kept"},
        {"只装信任来源", "only install from trusted sources"},
        {"在本机运行代码", "runs code on this device"},
        {"点", "tap"},
        {"后", "after"},
        {"前", "before"},
        {"里", "in"},
        {"中", "in"},
        {"和", "and"},
        {"与", "and"},
        {"或", "or"},
        {"的", " "},
        {"了", " "},
        {"是", "is"},
        {"在", "at"},
        {"到", "to"},
        {"从", "from"},
        {"为", "for"},
        {"对", "for"},
        {"把", " "},
        {"被", " "},
        {"让", "let"},
        {"给", "give"},
        {"用", "use"},
        {"有", "has"},
        {"无", "none"},
        {"个", " "},
        {"条", " "},
        {"次", "times"},
        {"分钟", "minutes"},
        {"秒钟", "seconds"},
        {"小时", "hours"},
        {"天", "days"},
        {"（", " ("},
        {"）", ")"},
        {"：", ": "},
        {"，", ", "},
        {"。", ". "},
        {"「", "“"},
        {"」", "”"},
        {"、", ", "},
        {"；", "; "},
        {"？", "?"},
        {"！", "!"},
    };
    static final String[][] I18N_JA = {
        {"总览", "概要"},
        {"机器人", "ボット"},
        {"模型提供商", "モデルプロバイダー"},
        {"插件", "プラグイン"},
        {"配置文件", "設定プロファイル"},
        {"数据与日志", "データとログ"},
        {"人格设定", "ペルソナ設定"},
        {"知识库", "ナレッジベース"},
        {"未来任务", "スケジュールタスク"},
        {"系统设置", "システム設定"},
        {"试聊", "試しチャット"},
        {"更新", "更新"},
        {"系统", "システム"},
        {"扩展", "拡張"},
        {"选项", "オプション"},
        {"主题", "テーマ"},
        {"语言", "言語"},
        {"浅色", "ライト"},
        {"深色", "ダーク"},
        {"跟随系统", "システムに従う"},
        {"当前", "現在"},
        {"检查更新", "更新を確認"},
        {"修改账户", "アカウント変更"},
        {"锁定", "ロック"},
        {"菜单", "メニュー"},
        {"取消", "キャンセル"},
        {"知道了", "了解"},
        {"关闭", "閉じる"},
        {"保存", "保存"},
        {"删除", "削除"},
        {"确认", "確認"},
        {"重试", "再試行"},
        {"刷新", "更新"},
        {"搜索", "検索"},
        {"安装", "インストール"},
        {"编辑", "編集"},
        {"复制", "コピー"},
        {"查看", "表示"},
        {"打开", "開く"},
        {"展开", "展開"},
        {"收起", "折りたたむ"},
        {"选择", "選択"},
        {"全部", "すべて"},
        {"自定义", "カスタム"},
        {"不使用", "使用しない"},
        {"无", "なし"},
        {"未知", "不明"},
        {"已保存", "保存しました"},
        {"已删除", "削除しました"},
        {"已安装", "インストール済み"},
        {"已连接", "接続済み"},
        {"未连接", "未接続"},
        {"已停止", "停止中"},
        {"已关闭", "オフ"},
        {"已开启", "オン"},
        {"已启用", "有効"},
        {"已停用", "無効"},
        {"运行中", "実行中"},
        {"运行正常", "正常に実行中"},
        {"启动", "起動"},
        {"重启", "再起動"},
        {"发送", "送信"},
        {"清空", "クリア"},
        {"备份", "バックアップ"},
        {"恢复", "復元"},
        {"导入", "インポート"},
        {"导出", "エクスポート"},
        {"下载", "ダウンロード"},
        {"上传", "アップロード"},
        {"创建", "作成"},
        {"新增", "追加"},
        {"完成", "完了"},
        {"失败", "失敗"},
        {"成功", "成功"},
        {"错误", "エラー"},
        {"外观", "外観"},
        {"常规", "一般"},
        {"网络", "ネットワーク"},
        {"安全", "セキュリティ"},
        {"维护", "メンテナンス"},
        {"统计", "統計"},
        {"对话", "チャット"},
        {"日志", "ログ"},
        {"追踪", "トレース"},
        {"会话", "セッション"},
        {"消息", "メッセージ"},
        {"模型", "モデル"},
        {"提供商", "プロバイダー"},
        {"人设", "ペルソナ"},
        {"技能", "スキル"},
        {"名称", "名前"},
        {"作者", "作者"},
        {"版本", "バージョン"},
        {"星标", "スター"},
        {"权限", "権限"},
        {"状态", "状態"},
        {"地址", "アドレス"},
        {"端口", "ポート"},
        {"账号", "アカウント"},
        {"密码", "パスワード"},
        {"用户名", "ユーザー名"},
        {"密钥", "APIキー"},
        {"存储", "ストレージ"},
        {"内存", "メモリ"},
        {"通知", "通知"},
        {"测试版", "ベータ版"},
        {"已内置", "内蔵"},
        {"去设置", "設定する"},
        {"去配置", "設定する"},
        {"已完成", "完了"},
        {"未填写", "未入力"},
        {"未设置", "未設定"},
        {"未命名", "無題"},
        {"未知作者", "不明な作者"},
        {"当前选择", "現在の選択"},
        {"没有符合的选项", "一致する選択肢がありません"},
        {"加载中…", "読み込み中…"},
        {"正在加载配置…", "設定を読み込み中…"},
        {"正在加载插件…", "プラグインを読み込み中…"},
        {"正在准备连接…", "接続を準備中…"},
        {"早上好", "おはようございます"},
        {"上午好", "おはようございます"},
        {"中午好", "こんにちは"},
        {"下午好", "こんにちは"},
        {"晚上好", "こんばんは"},
        {"夜深了", "夜遅くですね"},
        {"SkyBOT正在运行", "SkyBOT 実行中"},
        {"SkyBOT已停止", "SkyBOT 停止中"},
        {"今日 Token 使用量", "今日のトークン使用量"},
        {"今日消息量", "今日のメッセージ数"},
        {"活跃会话", "アクティブセッション"},
        {"系统状态", "システム状態"},
        {"运行时长", "稼働時間"},
        {"快速引导", "クイックセットアップ"},
        {"相关资源", "関連リソース"},
        {"配置 AI 模型", "AIモデルを設定"},
        {"配置平台机器人", "プラットフォームボットを設定"},
        {"保活设置", "常駐設定"},
        {"插件市场", "プラグインマーケット"},
        {"刷新市场", "マーケットを更新"},
        {"正在获取市场…", "マーケット取得中…"},
        {"SkyBOT 市场", "SkyBOT マーケット"},
        {"AstrBot 市场", "AstrBot マーケット"},
        {"搜索插件名 / 作者 / 简介", "プラグイン名 / 作者 / 説明を検索"},
        {"删除插件", "プラグインを削除"},
        {"打开面板", "パネルを開く"},
        {"插件配置", "プラグイン設定"},
        {"创建机器人", "+  ボットを作成"},
        {"更多平台", "その他のプラットフォーム"},
        {"平台与消息", "プラットフォームとメッセージ"},
        {"访问控制", "アクセス制御"},
        {"识图", "画像認識"},
        {"生图", "画像生成"},
        {"语音转文字", "音声認識"},
        {"文字转语音", "音声合成"},
        {"重排", "リランク"},
        {"群聊", "グループチャット"},
        {"私聊", "プライベートチャット"},
        {"管理员", "管理者"},
        {"唤醒词", "ウェイクワード"},
        {"回复长度", "返信の長さ"},
        {"简短", "短い"},
        {"适中", "標準"},
        {"详细", "詳細"},
        {"系统提示", "システムプロンプト"},
        {"长期记忆", "長期メモリ"},
        {"创建知识库", "ナレッジベースを作成"},
        {"保存名字", "名前を保存"},
        {"机器人名字", "ボット名"},
        {"上传头像", "アバターをアップロード"},
        {"恢复默认", "デフォルトに戻す"},
        {"字体大小", "フォントサイズ"},
        {"小", "小"},
        {"标准", "標準"},
        {"大", "大"},
        {"未开启", "オフ"},
        {"开机自启动", "起動時に開始"},
        {"运行与保活", "実行と常駐"},
        {"数据与备份", "データとバックアップ"},
        {"账号与安全", "アカウントとセキュリティ"},
        {"修改密码", "パスワード変更"},
        {"忘记密码？", "パスワードを忘れた？"},
        {"解锁", "ロック解除"},
        {"重新查看介绍", "紹介を再表示"},
        {"导出备份", "バックアップをエクスポート"},
        {"导入备份", "バックアップをインポート"},
        {"崩溃日志", "クラッシュログ"},
        {"开始诊断", "診断を開始"},
        {"导出诊断包", "診断をエクスポート"},
        {"连接诊断", "接続診断"},
        {"清空缓存", "キャッシュをクリア"},
        {"关于 SkyBOT", "SkyBOT について"},
        {"隐私协议", "プライバシーポリシー"},
        {"使用协议", "利用規約"},
        {"创建账号并进入", "アカウントを作成して入る"},
        {"开始设置", "セットアップ開始"},
        {"跳过，稍后设置", "スキップ（後で設定）"},
        {"新密码", "新しいパスワード"},
        {"确认密码", "パスワード確認"},
        {"名字不能为空", "名前は空にできません"},
        {"选择人设", "ペルソナを選択"},
        {"选择配置文件", "設定プロファイルを選択"},
        {"本机通知", "ローカル通知"},
        {"微信", "WeChat"},
        {"群公告", "グループ告知"},
        {"禁言踢人", "ミュート / キック"},
        {"自动化", "自動化"},
        {"群管理", "グループ管理"},
        {"分享日志", "ログを共有"},
        {"每天重复", "毎日繰り返す"},
        {"立即执行", "今すぐ実行"},
        {"重新扫码", "再スキャン"},
        {"断开", "切断"},
        {"连接", "接続"},
        {"保存配置", "設定を保存"},
        {"聊天试聊", "試しチャット"},
        {"发消息试聊", "メッセージを送信して試す"},
        {"思考中…", "考え中…"},
        {"检查中…", "確認中…"},
        {"测试中…", "テスト中…"},
        {"已是最新", "最新です"},
        {"有新版本", "新しいバージョンがあります"},
        {"应用内下载安装", "アプリ内でダウンロードしてインストール"},
        {"稍后再说", "後で"},
        {"更新日志", "変更履歴"},
        {"版本列表", "バージョン一覧"},
        {"当前版本", "現在のバージョン"},
        {"重新检查", "再確認"},
        {"包含预发布版本", "プレリリースを含む"},
        {"发布时间", "公開日"},
        {"预发布", "プレリリース"},
        {"外观：", "外観: "},
        {"语言：", "言語: "},
        {"作者：", "作者: "},
        {"权限：", "権限: "},
        {"当前：", "現在: "},
        {"（点选切换）", "(タップで切替)"},
        {"（点选）", "(タップで選択)"},
        {" 在线", " オンライン"},
        {"秒", "秒"},
        {"分", "分"},
        {"小时", "時間"},
        {"开", "オン"},
        {"关", "オフ"},
        {"完成基础配置，立即开始使用 SkyBOT。", "基本設定を完了して SkyBOT を使い始めましょう。"},
        {"文档与生态资源，帮助你更好地使用 SkyBOT。", "SkyBOT のドキュメントと関連リソースです。"},
        {"人格管人设本体：名字、系统提示、性格。称呼、唤醒词、回复风格在这里是默认值，配置文件里可以覆盖，以配置文件为准。", "ペルソナは名前・システムプロンプト・性格を定義します。呼び方やウェイクワード、返信スタイルはここがデフォルトで、設定プロファイルで上書きできます。"},
        {"配置文件是最全面的设置集合：模型、人格、插件、策略都在这里，机器人绑定哪个就全按那个生效。", "設定プロファイルはモデル・ペルソナ・プラグイン・ポリシーをまとめた設定セットです。ボットは紐づけたプロファイルに従います。"},
        {"对话、识图、生图、语音、重排的模型接口都在这里统一配置，配置文件里只选已配好的模型。", "チャット・画像認識・画像生成・音声・リランクのモデルAPIをここで設定し、プロファイルでは設定済みモデルを選ぶだけです。"},
        {"把资料文本存成知识库，在配置文件里选用后，内容会注入 AI 提示，让机器人照着资料回答。本地文本版，不联网、不上传。", "テキストをナレッジベースとして保存し、プロファイルで選ぶとAIプロンプトに注入されます。ローカルのみでアップロードしません。"},
        {"定时提醒和主动消息都在这里。服务关闭时任务不会执行，启动后过期的任务会补执行一次。", "スケジュールリマインダーと能動メッセージです。サービス停止中は実行されず、起動後に期限切れ分を1回実行します。"},
        {"进入应用不会自动启动，点「启动」后 SkyBOT 才开始运行：QQ 个人号连接端口开始监听，微信 / QQ / Discord / 插件按已启用状态连接。", "アプリを開いても自動起動しません。「起動」をタップすると QQ ポートが待ち受け、WeChat / QQ / Discord / プラグインが有効状態で接続します。"},
        {"数据来自 GitHub Releases（youran717/skybot），应用内下载安装包带进度，下载完弹系统安装，覆盖安装数据保留。", "データは GitHub Releases（youran717/skybot）から取得します。アプリ内で進捗付きダウンロード後、システムインストーラーが開きます。上書きでもデータは保持されます。"},
        {"本地运行 · 手机即服务器", "ローカル実行 · スマホがサーバー"},
        {"搜索配置文件…", "設定プロファイルを検索…"},
        {"搜索机器人…", "ボットを検索…"},
        {"搜索模型…", "モデルを検索…"},
        {"搜索插件…", "プラグインを検索…"},
        {"搜索人设…", "ペルソナを検索…"},
        {"搜索知识库…", "ナレッジベースを検索…"},
        {"手机直跑 · 不用服务器", "スマホで直接実行 · サーバー不要"},
    };
    static final String TW_CHARS = "简簡体體这這里裡个個们們为為与與对對时時间間设設关關开開闭閉启啟动動态態选選择擇项項页頁图圖标標识識认認证證码碼号號帐賬户戶录錄单單双雙击擊点點扫掃连連断斷网網络絡线線蓝藍绿綠红紅黄黃浅淺颜顏题題观觀确確验驗检檢测測调調错錯误誤报報记記忆憶载載导導备備还還删刪缓緩储儲内內盘盤电電压壓唤喚锁鎖权權许許员員账賬钥鑰会會话話讯訊志誌统統数數据據库庫来來务務试試语語屉屜组組扩擴机機总總览覽称稱长長适適详詳创創头頭历歷圆圓预預传傳运運溃潰诊診于於协協议議隐隱并並进進绍紹过過后後显顯强強写寫档檔飞飛书書钉釘仅僅复複执執价價发發么麼无無换換镜鏡当當义義带帶装裝没沒键鍵词詞类類从從场場现現条條欢歡暂暫败敗说說云雲猫貓鲸鯨软軟计計视視频頻细細准準业業";
    static Map<String, String> i18nMap(String[][] pairs) {
        Map<String, String> m = new HashMap<String, String>();
        for (String[] p : pairs) m.put(p[0], p[1]);
        return m;
    }
    static java.util.List<String[]> i18nPhrases(String[][] pairs) {
        java.util.List<String[]> list =
                new ArrayList<String[]>(java.util.Arrays.asList(pairs));
        java.util.Collections.sort(list, new java.util.Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                return b[0].length() - a[0].length();
            }
        });
        return list;
    }
    static final Map<String, String> I18N_EN_MAP = i18nMap(I18N_EN);
    static final Map<String, String> I18N_JA_MAP = i18nMap(I18N_JA);
    static final java.util.List<String[]> I18N_EN_PHRASES =
            i18nPhrases(I18N_EN_PHRASE);
    static final java.util.List<String[]> I18N_JA_PHRASES =
            i18nPhrases(I18N_JA);
    String toTraditional(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int idx = TW_CHARS.indexOf(c);
            if (idx >= 0 && idx % 2 == 0 && idx + 1 < TW_CHARS.length())
                sb.append(TW_CHARS.charAt(idx + 1));
            else sb.append(c);
        }
        return sb.toString()
                .replace("軟件", "軟體").replace("網絡", "網路")
                .replace("默認", "預設").replace("配置文件", "設定檔")
                .replace("機器人", "機器人").replace("數據", "資料")
                .replace("日誌", "日誌").replace("視頻", "影片")
                .replace("信息", "資訊").replace("用戶", "使用者");
    }
    /** 界面字符串翻译入口（tv/btn/弹窗/toast 等统一走这里）。 */
    String tr(String s) {
        if (s == null || s.length() == 0) return s;
        String lang = uiLang();
        if ("zh".equals(lang)) return s;
        // 语言名本身不翻译
        if ("简体中文".equals(s) || "繁體中文".equals(s)
                || "日本語".equals(s) || "English".equals(s)) return s;
        boolean hasZh = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) { hasZh = true; break; }
        }
        if (!hasZh) return s;
        if ("zh-TW".equals(lang)) return toTraditional(s);
        if (s.length() > 600) return s; // 协议/更新日志/日志长文本不机翻
        Map<String, String> exact = "ja".equals(lang)
                ? I18N_JA_MAP : I18N_EN_MAP;
        String hit = exact.get(s);
        if (hit != null) return hit;
        java.util.List<String[]> phrases = "ja".equals(lang)
                ? I18N_JA_PHRASES : I18N_EN_PHRASES;
        String out = s;
        for (String[] p : phrases)
            if (out.contains(p[0])) out = out.replace(p[0], p[1]);
        if ("ja".equals(lang)) {
            out = out.replace("（", "(").replace("）", ")")
                    .replace("：", ": ").replace("，", "、")
                    .replace("。", "。");
        }
        return out;
    }
    CharSequence tr(CharSequence s) {
        return s == null ? null : tr(s.toString());
    }
    void optionsMenuDialog(View anchor) {
        if (optionsPopup != null && optionsPopup.isShowing()) {
            dismissOptionsAnimated(null);
            return;
        }
        final LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(dp(8), dp(10), dp(8), dp(10));

        menu.addView(optionsMenuRow("ic_chat", t("试聊", "Try chat"), null, false, false,
                new Runnable() { public void run() { go(5, "trychat"); } }));
        menu.addView(optionsMenuDivider());

        final LinearLayout themeBox = new LinearLayout(this);
        themeBox.setOrientation(LinearLayout.VERTICAL);
        themeBox.setVisibility(View.GONE);
        final ImageView[] themeChevron = new ImageView[1];
        LinearLayout themeRow = optionsMenuRow("ic_contrast", t("主题", "Theme"),
                ThemePalette.modeLabel(themeMode()), true, false, null);
        // 取主题行右侧箭头，展开时翻转方向。
        themeChevron[0] = (ImageView) themeRow.getChildAt(themeRow.getChildCount() - 1);
        pressFeedback(themeRow, 0.98f);
        themeRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean open = themeBox.getVisibility() != View.VISIBLE
                        || themeBox.getAlpha() < 0.5f;
                toggleExpand(themeBox, open);
                if (themeChevron[0] != null)
                    themeChevron[0].animate().rotation(open ? 90f : 0f)
                            .setDuration(200).setInterpolator(DECEL).start();
            }
        });
        menu.addView(themeRow);
        String[][] modes = {
                {ThemePalette.MODE_LIGHT, t("浅色", "Light"), "ic_sun"},
                {ThemePalette.MODE_DARK, t("深色", "Dark"), "ic_moon"},
                {ThemePalette.MODE_SYSTEM, t("跟随系统", "System"), "ic_sync"}};
        for (int i = 0; i < modes.length; i++) {
            final String mode = modes[i][0];
            boolean current = mode.equals(themeMode());
            String right = null;
            if (ThemePalette.MODE_SYSTEM.equals(mode))
                right = "当前" + (ThemePalette.systemDark(this) ? t("深色", "Dark") : t("浅色", "Light"));
            themeBox.addView(optionsMenuSubRow(modes[i][2], modes[i][1], right,
                    current, new Runnable() {
                        public void run() { setThemeMode(mode); }
                    }));
        }
        menu.addView(themeBox);
        menu.addView(optionsMenuDivider());
        final LinearLayout langBox = new LinearLayout(this);
        langBox.setOrientation(LinearLayout.VERTICAL);
        langBox.setVisibility(View.GONE);
        LinearLayout languageRow = optionsMenuRow("ic_translate",
                t("语言", "Language"), langLabel(uiLang()), true, false, null);
        final ImageView langChevron = (ImageView) languageRow.getChildAt(
                languageRow.getChildCount() - 1);
        pressFeedback(languageRow, 0.98f);
        languageRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean open = langBox.getVisibility() != View.VISIBLE
                        || langBox.getAlpha() < 0.5f;
                toggleExpand(langBox, open);
                langChevron.animate().rotation(open ? 90f : 0f)
                        .setDuration(200).setInterpolator(DECEL).start();
            }
        });
        menu.addView(languageRow);
        String[][] langs = {{"zh", "简体中文"}, {"zh-TW", "繁體中文"},
                {"ja", "日本語"}, {"en", "English"}};
        for (int i = 0; i < langs.length; i++) {
            final String lang = langs[i][0];
            langBox.addView(optionsMenuSubRow("ic_translate", langs[i][1], null,
                    lang.equals(uiLang()), new Runnable() {
                        public void run() { setLanguage(lang); }
                    }));
        }
        menu.addView(langBox);
        menu.addView(optionsMenuDivider());
        menu.addView(optionsMenuRow("ic_arrow_up_circle", t("检查更新", "Check for updates"), null, false, false,
                new Runnable() { public void run() { showTab(11); } }));

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int width = Math.min((int) (screenW * 0.48f), dp(280));
        width = Math.max(width, dp(180));
        final PopupWindow popup = new PopupWindow(menu, width,
                LinearLayout.LayoutParams.WRAP_CONTENT, true);
        GradientDrawable bg = round(CARD, 22);
        bg.setStroke(dp(1), LINE);
        popup.setBackgroundDrawable(bg);
        popup.setOutsideTouchable(true);
        popup.setFocusable(true);
        if (Build.VERSION.SDK_INT >= 21) popup.setElevation(dp(12));
        popup.setOnDismissListener(new PopupWindow.OnDismissListener() {
            public void onDismiss() {
                if (optionsPopup == popup) {
                    optionsPopup = null;
                    optionsMenuView = null;
                }
            }
        });
        optionsPopup = popup;
        optionsMenuView = menu;
        menu.setAlpha(0f);
        menu.setTranslationY(-dp(10));
        menu.setScaleX(0.94f); menu.setScaleY(0.94f);
        menu.setPivotX(width);
        menu.setPivotY(0);
        popup.showAsDropDown(anchor, 0, dp(6), Gravity.END);
        menu.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f)
                .setDuration(220).setInterpolator(OVERSHOOT).start();
        staggerChildren(menu, 10, 40, 26, 8, 220);
    }
    /** 选项菜单一行：左图标 + 文字，右侧可放当前值 / 箭头 / 对勾。 */
    LinearLayout optionsMenuRow(String icon, String label, String right,
            boolean chevron, boolean danger, final Runnable action) {
        LinearLayout r = row();
        r.setPadding(dp(14), 0, dp(12), 0);
        r.setMinimumHeight(dp(48));
        r.setBackground(roundedPressBg());
        int color = danger ? pal.danger : INK;
        r.addView(iconView(icon, 20, color));
        TextView t = tv(label, 15, color, false);
        t.setPadding(dp(10), 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (right != null) {
            TextView v = tv(right, 13, MUTED, false);
            r.addView(v);
        }
        if (chevron) {
            ImageView c = iconView("ic_chevron_right", 16, MUTED);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(16), dp(16));
            cp.setMargins(dp(6), 0, 0, 0);
            c.setLayoutParams(cp);
            r.addView(c);
        }
        pressFeedback(r, 0.98f);
        if (action != null) {
            r.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dismissOptionsAnimated(action);
                }
            });
        }
        return r;
    }
    /** 主题展开后的子行：缩进对齐主题文字，当前项高亮带对勾。 */
    LinearLayout optionsMenuSubRow(String icon, String label, String right,
            boolean current, final Runnable action) {
        LinearLayout r = row();
        r.setPadding(dp(44), 0, dp(12), 0);
        r.setMinimumHeight(dp(44));
        if (current) r.setBackground(round(ACCENT_SOFT, 10));
        r.addView(iconView(icon, 18, current ? ACCENT_DARK : MUTED));
        TextView t = tv(label, 14, current ? ACCENT_DARK : INK, current);
        t.setPadding(dp(10), 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (right != null) r.addView(tv(right, 12, MUTED, false));
        if (current) {
            ImageView check = iconView("ic_check", 16, ACCENT_DARK);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(16), dp(16));
            cp.setMargins(dp(6), 0, 0, 0);
            check.setLayoutParams(cp);
            r.addView(check);
        }
        pressFeedback(r, 0.98f);
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                popView(v);
                dismissOptionsAnimated(action);
            }
        });
        return r;
    }
    View optionsMenuDivider() {
        View d = new View(this);
        d.setBackgroundColor(LINE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(1));
        p.setMargins(dp(44), 0, dp(12), 0);
        d.setLayoutParams(p);
        return d;
    }
    /** 启动自动检查更新（默认开）：有新版才弹窗，点应用内下载安装，
        下载完弹系统安装，装完由 BootReceiver 自动拉起服务。 */
    void autoCheckAppUpdate() {
        if (!core.cfgB("autoCheckUpdate", true)) return;
        new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(2500); } catch (Exception ignored) {}
                final org.json.JSONObject o = core.checkAppUpdateInfo();
                if (!"new".equals(o.optString("state", ""))) return;
                handler.post(new Runnable() {
                    public void run() {
                        dlg().setTitle("有新版本 " + o.optString("tag", ""))
                                .setMessage(o.optString("message", "")
                                        + "\n点「应用内下载安装」直接下载，"
                                        + "下载完弹系统安装，装完自动重启恢复连接。")
                                .setPositiveButton("应用内下载安装",
                                        new DialogInterface.OnClickListener() {
                                            public void onClick(DialogInterface d, int w) {
                                                downloadUpdateApk(o);
                                            }
                                        })
                                .setNegativeButton("稍后再说", null).show();
                    }
                });
            }
        }).start();
    }
    void checkAppUpdateDialog() {
        final android.app.AlertDialog dlg = dlg().setTitle(t("检查更新", "Check for updates"))
                .setMessage("正在向 GitHub 检查最新版本…")
                .setNegativeButton("关闭", null).show();
        new Thread(new Runnable() {
            public void run() {
                final org.json.JSONObject o = core.checkAppUpdateInfo();
                handler.post(new Runnable() {
                    public void run() {
                        try { dlg.dismiss(); } catch (Exception ignored) {}
                        String state = o.optString("state", "error");
                        if ("new".equals(state)) {
                            String body = o.optString("body", "").trim();
                            if (body.length() > 800)
                                body = body.substring(0, 800) + "\n…（发布说明已截断）";
                            String msg = o.optString("message", "")
                                    + (body.length() > 0 ? "\n\n" + body : "");
                            dlg().setTitle("有新版本 " + o.optString("tag", ""))
                                    .setMessage(msg)
                                    .setPositiveButton("应用内下载安装",
                                            new DialogInterface.OnClickListener() {
                                                public void onClick(DialogInterface d, int w) {
                                                    downloadUpdateApk(o);
                                                }
                                            })
                                    .setNegativeButton("稍后再说", null).show();
                        } else {
                            dlg().setTitle(t("检查更新", "Check for updates"))
                                    .setMessage(o.optString("message", "检查更新失败。"))
                                    .setPositiveButton("知道了", null).show();
                        }
                    }
                });
            }
        }).start();
    }

    // ---------- 更新页（照 AstrBot：当前版本大字/新版横幅/更新日志/版本列表） ----------
    void pageUpdate() {
        bigTitle("更新");
        pageDesc("数据来自 GitHub Releases（youran717/skybot），应用内下载安装包带进度，下载完弹系统安装，覆盖安装数据保留。");
        LinearLayout cur = card();
        cur.addView(tv("当前版本", 13, MUTED, true));
        TextView big = tv("v" + Core.APP_VERSION, 42, ACCENT_DARK, true);
        big.setPadding(0, dp(6), 0, dp(2));
        cur.addView(big);
        cur.addView(tv("SkyBOT · 安卓版 · MIT 开源", 13, MUTED, false));
        pageBox.addView(cur);
        final LinearLayout banner = card();
        banner.setBackground(round(ACCENT_SOFT, 16));
        final TextView bannerText = tv("正在向 GitHub 检查最新版本…", 15, INK, true);
        banner.addView(bannerText);
        pageBox.addView(banner);
        LinearLayout opt = card();
        LinearLayout preRow = featureRow("包含预发布版本",
                "打开后版本列表也显示 prerelease，默认关只看正式版");
        final Switch preSw = sw(core.cfgB("updatePrerelease", false));
        preRow.addView(preSw);
        opt.addView(preRow);
        Button refresh = btn("重新检查", false);
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showTab(11); }
        });
        opt.addView(refresh);
        pageBox.addView(opt);
        section("更新日志");
        final LinearLayout logCard = card();
        final TextView logText = tv("加载中…", 14, INK, false);
        final LinearLayout logLoading = loadingPlaceholder("正在获取更新日志…");
        logCard.addView(logLoading);
        logText.setTextIsSelectable(true);
        logCard.addView(logText);
        pageBox.addView(logCard);
        section("版本列表");
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.addView(loadingPlaceholder("正在获取版本列表…"));
        pageBox.addView(listBox);
        final boolean includePre = core.cfgB("updatePrerelease", false);
        preSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                core.setCfgB("updatePrerelease", on);
                showTab(11);
            }
        });
        new Thread(new Runnable() {
            public void run() {
                final org.json.JSONObject o = core.fetchReleases(includePre);
                handler.post(new Runnable() {
                    public void run() {
                        if (tab != 11) return;
                        logCard.removeView(logLoading);
                        listBox.removeAllViews();
                        if (!"ok".equals(o.optString("state", ""))) {
                            setTextFade(bannerText, tr(o.optString("message", "检查更新失败。")));
                            setTextFade(logText, tr("暂时拿不到更新日志，检查网络后点重新检查。"));
                            listBox.addView(tv("版本列表加载失败。", 13, MUTED, false));
                            return;
                        }
                        org.json.JSONArray list = o.optJSONArray("releases");
                        if (list == null || list.length() == 0) {
                            setTextFade(bannerText, tr("仓库还没有发布版本。"));
                            setTextFade(logText, tr("暂无更新日志。"));
                            listBox.addView(tv("暂无版本。", 13, MUTED, false));
                            return;
                        }
                        String cachedNote = o.optBoolean("cached", false)
                                ? "\n" + o.optString("message", "") : "";
                        if (o.optBoolean("hasNew", false))
                            setTextFade(bannerText, tr("有新版本 " + o.optString("latestTag", "")
                                    + " 可用，在下面版本列表点查看，应用内下载安装。") + cachedNote);
                        else
                            setTextFade(bannerText, tr("已是最新版本（当前 v" + Core.APP_VERSION
                                    + "，仓库最新 " + o.optString("latestTag", "") + "）。") + cachedNote);
                        org.json.JSONObject first = list.optJSONObject(0);
                        String body = first == null ? "" : first.optString("body", "").trim();
                        if (body.length() > 1200)
                            body = body.substring(0, 1200) + "\n…（已截断，点查看看全文）";
                        logText.setText((first == null ? "" : first.optString("tag", "") + "\n\n")
                                + (body.length() > 0 ? body : "这个版本没有写发布说明。"));
                        for (int i = 0; i < list.length(); i++) {
                            final org.json.JSONObject r = list.optJSONObject(i);
                            if (r == null) continue;
                            LinearLayout c = card();
                            String tag = r.optString("tag", "");
                            String mark = r.optBoolean("isCurrent", false) ? "（当前版本）"
                                    : r.optBoolean("isNew", false) ? "（新版本）" : "";
                            c.addView(tv(tag + mark
                                    + (r.optBoolean("prerelease", false) ? " · 预发布" : ""),
                                    17, INK, true));
                            String pub = r.optString("published", "");
                            if (pub.length() >= 10) pub = pub.substring(0, 10);
                            c.addView(tv("发布时间：" + (pub.length() > 0 ? pub : "未知")
                                    + (r.optString("name", "").length() > 0
                                            && !r.optString("name", "").equals(tag)
                                            ? "\n" + r.optString("name", "") : ""),
                                    13, MUTED, false));
                            Button view = btn("查看", r.optBoolean("isNew", false));
                            view.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) { releaseDetailDialog(r); }
                            });
                            c.addView(view);
                            listBox.addView(c);
                        }
                        staggerChildren(listBox, 8, 30, 35, 12, 250);
                        addPressFeedbackRecursive(listBox);
                    }
                });
            }
        }).start();
    }
    void releaseDetailDialog(final org.json.JSONObject r) {
        String body = r.optString("body", "").trim();
        if (body.length() > 4000) body = body.substring(0, 4000) + "\n…（发布说明已截断）";
        String pub = r.optString("published", "");
        if (pub.length() >= 10) pub = pub.substring(0, 10);
        final String apk = r.optString("apkUrl", "");
        dlg().setTitle(r.optString("tag", "版本说明"))
                .setMessage("发布时间：" + (pub.length() > 0 ? pub : "未知")
                        + (r.optBoolean("prerelease", false) ? " · 预发布" : "")
                        + "\n\n" + (body.length() > 0 ? body : "这个版本没有写发布说明。")
                        + "\n\n点「应用内下载安装」直接在 App 里下载（带进度），"
                        + "下载完弹系统安装，覆盖安装数据保留。")
                .setPositiveButton(apk.length() > 0 ? "应用内下载安装" : "知道了",
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                if (apk.length() > 0) downloadUpdateApk(r);
                            }
                        })
                .setNegativeButton("关闭", null).show();
    }
    /** 应用内下载更新包：下载到 App 私有目录 updates/，带进度（MB/速度），
     *  Release 给了 sha256 digest 就校验，下载完弹系统安装（FileProvider）。
     *  不跳外部浏览器。r 需含 tag/apkUrl，可选 apkName/apkSize/apkSha256。 */
    void downloadUpdateApk(final org.json.JSONObject r) {
        final String tag = r.optString("tag", "");
        String name = r.optString("apkName", "");
        if (name.length() == 0)
            name = "skybot-" + tag.replaceFirst("^[vV]", "") + ".apk";
        final String apkName = name;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(4));
        final TextView status = tv("正在准备下载 " + apkName + "…", 14, INK, false);
        final android.widget.ProgressBar bar =
                new android.widget.ProgressBar(this, null,
                        android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        box.addView(status);
        box.addView(bar);
        final AlertDialog dlg = dlg().setTitle("下载更新 " + tag)
                .setView(box).setCancelable(false).show();
        new Thread(new Runnable() {
            public void run() {
                File part = null;
                try {
                    String url = r.optString("apkUrl", "");
                    String sha = r.optString("apkSha256", "");
                    long expectSize = r.optLong("apkSize", 0);
                    if (sha.length() == 0 && tag.length() > 0) {
                        // atom 订阅没有 digest，补查一次 Release 资产信息
                        org.json.JSONObject info = core.fetchApkAssetInfo(tag);
                        if (info.optString("apkSha256", "").length() > 0)
                            sha = info.optString("apkSha256", "");
                        if (expectSize == 0) expectSize = info.optLong("apkSize", 0);
                        if (url.length() == 0) url = info.optString("apkUrl", "");
                    }
                    if (url.length() == 0)
                        throw new java.io.IOException(
                                "这个版本还没有安卓安装包（skybot-*.apk），等发布后再试");
                    File dir = new File(getFilesDir(), "updates");
                    if (!dir.exists()) dir.mkdirs();
                    final File dest = new File(dir, apkName);
                    part = new File(dir, apkName + ".part");
                    java.security.MessageDigest md =
                            java.security.MessageDigest.getInstance("SHA-256");
                    long downloaded = 0;
                    long started = System.currentTimeMillis();
                    String current = url;
                    java.io.InputStream in = null;
                    long total = expectSize;
                    for (int hop = 0; hop < 6 && in == null; hop++) {
                        if (!current.startsWith("https://"))
                            throw new java.io.IOException("下载链接不是 HTTPS，已拒绝");
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                                new java.net.URL(current).openConnection();
                        c.setInstanceFollowRedirects(false);
                        c.setConnectTimeout(15000);
                        c.setReadTimeout(60000);
                        c.setRequestProperty("User-Agent", "SkyBot/" + Core.APP_VERSION);
                        int code = c.getResponseCode();
                        if (code >= 300 && code < 400) {
                            String loc = c.getHeaderField("Location");
                            c.disconnect();
                            if (loc == null)
                                throw new java.io.IOException("下载重定向缺少地址");
                            current = new java.net.URL(
                                    new java.net.URL(current), loc).toString();
                            continue;
                        }
                        if (code >= 400) {
                            c.disconnect();
                            throw new java.io.IOException(
                                    "下载失败 HTTP " + code + "，检查网络后重试");
                        }
                        if (total == 0) total = c.getContentLengthLong();
                        in = c.getInputStream();
                    }
                    if (in == null)
                        throw new java.io.IOException("下载重定向次数太多");
                    FileOutputStream fos = new FileOutputStream(part);
                    byte[] buf = new byte[65536];
                    int n;
                    long lastUi = 0;
                    while ((n = in.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                        md.update(buf, 0, n);
                        downloaded += n;
                        long now = System.currentTimeMillis();
                        if (now - lastUi > 300) {
                            lastUi = now;
                            final long dl = downloaded, tt = total;
                            final double secs = Math.max(0.001,
                                    (now - started) / 1000.0);
                            handler.post(new Runnable() {
                                public void run() {
                                    int pct = tt > 0
                                            ? (int) (dl * 100 / tt) : 0;
                                    if (downloadProgressAnim != null)
                                        downloadProgressAnim.cancel();
                                    downloadProgressAnim =
                                            android.animation.ValueAnimator
                                                    .ofInt(bar.getProgress(), pct);
                                    downloadProgressAnim.setDuration(260);
                                    downloadProgressAnim.setInterpolator(DECEL);
                                    downloadProgressAnim.addUpdateListener(
                                            new android.animation.ValueAnimator
                                                    .AnimatorUpdateListener() {
                                                public void onAnimationUpdate(
                                                        android.animation.ValueAnimator a) {
                                                    bar.setProgress(
                                                            (Integer) a.getAnimatedValue());
                                                }
                                            });
                                    downloadProgressAnim.start();
                                    status.setText(tr("正在下载 " + apkName + "："
                                            + String.format(Locale.US,
                                                    "%.2f / %.2f MB（%d%% · %.2f MB/s）",
                                                    dl / 1048576.0,
                                                    tt / 1048576.0, pct,
                                                    dl / secs / 1048576.0)));
                                }
                            });
                        }
                    }
                    fos.close();
                    in.close();
                    String actual = hexOf(md.digest());
                    final boolean verified = sha.length() == 64;
                    if (verified && !actual.equalsIgnoreCase(sha)) {
                        part.delete();
                        throw new java.io.IOException(
                                "下载完成但 sha256 校验对不上，文件已删，请重新下载");
                    }
                    if (dest.exists()) dest.delete();
                    if (!part.renameTo(dest))
                        throw new java.io.IOException("保存安装包失败，检查存储空间");
                    core.log("更新包已下载到 " + dest.getAbsolutePath()
                            + (verified ? "（sha256 校验通过）"
                                        : "（发布页没给校验值，未校验）"));
                    handler.post(new Runnable() {
                        public void run() {
                            try { dlg.dismiss(); } catch (Exception ignored) {}
                            toast("下载完成" + (verified ? "，sha256 校验通过" : "")
                                    + "，正在打开系统安装");
                            installDownloadedApk(dest);
                        }
                    });
                } catch (final Exception e) {
                    if (part != null && part.exists()) part.delete();
                    handler.post(new Runnable() {
                        public void run() {
                            try { dlg.dismiss(); } catch (Exception ignored) {}
                            dlg().setTitle("下载更新失败")
                                    .setMessage(e.getMessage()
                                            + "\n（中文提示：检查网络后重试，"
                                            + "不用跳浏览器手动下）")
                                    .setPositiveButton("知道了", null).show();
                        }
                    });
                }
            }
        }).start();
    }
    static String hexOf(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
    /** 弹系统安装界面安装已下载的更新包（覆盖安装，数据保留）。 */
    void installDownloadedApk(final File apk) {
        if (Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            dlg().setTitle("需要允许安装未知应用")
                    .setMessage("应用内更新要先允许 SkyBOT 安装应用："
                            + "点「去设置」打开开关，回来再点一次下载安装即可。"
                            + "安装包已下载好，在 App 私有目录 updates 里。")
                    .setPositiveButton("去设置", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                startActivity(new Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) {
                                toast("打不开设置页：" + e.getMessage());
                            }
                        }
                    })
                    .setNegativeButton("稍后再说", null).show();
            return;
        }
        try {
            Uri uri = UpdateFileProvider.uriFor(apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            toast("打开系统安装失败：" + e.getMessage()
                    + "（安装包在 App 私有目录 updates 里）");
        }
    }
    void refreshHeader() {
        if (titleView != null) titleView.setText(core.botName());
    }

    // ---------- 头像 ----------
    File avatarFile() { return new File(getFilesDir(), "avatar.png"); }
    static final String[][] AVATAR_PRESETS = {
            {"云", "blue"}, {"鲸", "purple"}, {"星", "orange"}, {"猫", "green"}};
    int presetColor(String name) {
        if ("purple".equals(name)) return 0xFF7B6CF0;
        if ("orange".equals(name)) return 0xFFFF9F43;
        if ("green".equals(name)) return 0xFF2FBF9B;
        if ("pink".equals(name)) return 0xFFFF8FB3;
        return ACCENT;
    }
    void applyAvatar(ImageView img, TextView text, int sizeDp) {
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
        File f = avatarFile();
        if ("custom".equals(mode) && f.exists()) {
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp != null) {
                img.setImageBitmap(bmp);
                img.setBackground(round(ACCENT, circle ? 999 : 14));
                if (text != null) text.setVisibility(View.GONE);
                return;
            }
        }
        if ("default".equals(mode)) {
            Bitmap logo = logoBitmap();
            if (logo != null) {
                img.setImageBitmap(logo);
                img.setBackground(round(ACCENT, circle ? 999 : 14));
                if (text != null) text.setVisibility(View.GONE);
                return;
            }
        }
        img.setImageBitmap(null);
        String preset = core.cfg("avatarPreset", "0");
        int idx = 0;
        try { idx = Integer.parseInt(preset); } catch (Exception ignored) {}
        if (idx < 0 || idx >= AVATAR_PRESETS.length) idx = 0;
        if ("preset".equals(mode)) {
            img.setBackground(round(presetColor(AVATAR_PRESETS[idx][1]), circle ? 999 : 14));
            if (text != null) { text.setVisibility(View.VISIBLE); text.setText(AVATAR_PRESETS[idx][0]); }
        } else {
            img.setBackground(round(ACCENT, circle ? 999 : 14));
            String name = core.botName();
            if (text != null) {
                text.setVisibility(View.VISIBLE);
                text.setText(name.length() > 0 ? name.substring(0, 1) : "S");
            }
        }
    }
    Bitmap cachedLogo = null;
    Bitmap logoBitmap() {
        if (cachedLogo != null) return cachedLogo;
        try {
            int id = getResources().getIdentifier("logo", "drawable", getPackageName());
            if (id != 0) cachedLogo = BitmapFactory.decodeResource(getResources(), id);
        } catch (Exception ignored) {}
        return cachedLogo;
    }
    void saveAvatarBitmap(Bitmap bmp) {
        try {
            // 历史：旧头像轮转到 avatar_hist_1..3
            for (int i = 3; i >= 1; i--) {
                File src = i == 1 ? avatarFile()
                        : new File(getFilesDir(), "avatar_hist_" + (i - 1) + ".png");
                File dst = new File(getFilesDir(), "avatar_hist_" + i + ".png");
                if (src.exists()) {
                    Bitmap old = BitmapFactory.decodeFile(src.getAbsolutePath());
                    if (old != null) {
                        FileOutputStream fos = new FileOutputStream(dst);
                        old.compress(Bitmap.CompressFormat.PNG, 100, fos);
                        fos.close();
                    }
                }
            }
            Bitmap scaled = bmp;
            int max = 512;
            if (bmp.getWidth() > max || bmp.getHeight() > max) {
                float scale = Math.min((float) max / bmp.getWidth(), (float) max / bmp.getHeight());
                scaled = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, (int) (bmp.getWidth() * scale)),
                        Math.max(1, (int) (bmp.getHeight() * scale)), true);
            }
            FileOutputStream fos = new FileOutputStream(avatarFile());
            scaled.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            core.setCfg("avatarMode", "custom");
            refreshHeader();
            toast("头像已保存到本机");
        } catch (Exception e) {
            toast("头像保存失败：" + e.getMessage());
        }
    }

    // ---------- 服务启停 ----------
    static boolean pluginUpdateChecked = false;
    java.util.List<PluginManager.PluginUpdate> pluginUpdates =
        new java.util.ArrayList<PluginManager.PluginUpdate>();
    PluginManager.PluginUpdate updateFor(String pluginId) {
        for (PluginManager.PluginUpdate u : pluginUpdates)
            if (u.local.id.equals(pluginId)) return u;
        return null;
    }
    /** 启动服务器后检查插件更新：弹窗选不更新/一键更新/选择更新。 */
    void checkPluginUpdatesOnStart(final boolean manual) {
        if (!manual && pluginUpdateChecked) return;
        pluginUpdateChecked = true;
        new Thread(new Runnable() {
            public void run() {
                final java.util.List<PluginManager.PluginUpdate> ups;
                try { ups = core.pluginManager.checkPluginUpdates(); }
                catch (Exception e) { return; }
                handler.post(new Runnable() {
                    public void run() {
                        pluginUpdates = ups;
                        if (ups.isEmpty()) {
                            if (manual) toast("插件已是最新");
                            return;
                        }
                        StringBuilder sig = new StringBuilder();
                        StringBuilder msg = new StringBuilder();
                        for (PluginManager.PluginUpdate u : ups) {
                            sig.append(u.local.id).append(":")
                               .append(u.market.version).append(",");
                            msg.append(u.local.name).append(" v")
                               .append(u.local.version).append(" → v")
                               .append(u.market.version).append("\n");
                        }
                        if (!manual && sig.toString().equals(
                                core.cfg("pluginUpdateDismissed", "")))
                            return;
                        final String signature = sig.toString();
                        dlg().setTitle("插件有更新（" + ups.size() + " 个）")
                            .setMessage(msg.toString().trim())
                            .setPositiveButton("一键更新",
                                new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    updatePluginsUi(ups);
                                }
                            })
                            .setNeutralButton("选择更新",
                                new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    choosePluginUpdates(ups);
                                }
                            })
                            .setNegativeButton("不更新",
                                new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    core.setCfg("pluginUpdateDismissed",
                                            signature);
                                }
                            }).show();
                    }
                });
            }
        }).start();
    }
    void choosePluginUpdates(
            final java.util.List<PluginManager.PluginUpdate> ups) {
        CharSequence[] names = new CharSequence[ups.size()];
        final boolean[] checked = new boolean[ups.size()];
        for (int i = 0; i < ups.size(); i++) {
            PluginManager.PluginUpdate u = ups.get(i);
            names[i] = u.local.name + " v" + u.local.version
                    + " → v" + u.market.version;
            checked[i] = true;
        }
        dlg().setTitle("选择要更新的插件")
            .setMultiChoiceItems(names, checked,
                new DialogInterface.OnMultiChoiceClickListener() {
                public void onClick(DialogInterface d, int w, boolean c) {
                    checked[w] = c;
                }
            })
            .setPositiveButton("更新所选", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    java.util.List<PluginManager.PluginUpdate> sel =
                        new java.util.ArrayList<PluginManager.PluginUpdate>();
                    for (int i = 0; i < ups.size(); i++)
                        if (checked[i]) sel.add(ups.get(i));
                    if (sel.isEmpty()) toast("没选插件");
                    else updatePluginsUi(sel);
                }
            })
            .setNegativeButton("不更新", null).show();
    }
    void updatePluginsUi(
            final java.util.List<PluginManager.PluginUpdate> ups) {
        final InstallProgress ip = showInstallProgress("更新插件");
        new Thread(new Runnable() {
            public void run() {
                int ok = 0;
                StringBuilder fail = new StringBuilder();
                for (PluginManager.PluginUpdate u : ups) {
                    try {
                        String link = u.market.downloadUrl.length() > 0
                                ? u.market.downloadUrl : u.market.htmlUrl;
                        PluginManager.Staged staged =
                                core.pluginManager.stageFromUrl(link, ip);
                        core.pluginManager.installStaged(staged, ip);
                        ok++;
                    } catch (Exception e) {
                        fail.append(u.local.name).append("：")
                            .append(e.getMessage()).append("\n");
                    }
                }
                final int okCount = ok;
                final String failText = fail.toString();
                if (failText.length() == 0) ip.finish("插件更新完成");
                else ip.fail("部分插件更新失败");
                handler.post(new Runnable() {
                    public void run() {
                        pluginUpdates.clear();
                        toast("插件更新完成 " + okCount + " 个"
                            + (failText.length() > 0
                                ? "，失败：" + failText.trim() : ""));
                        showTab(4);
                    }
                });
            }
        }).start();
    }
    void startBot() {
        core.setDesiredRunning(true);
        checkPluginUpdatesOnStart(false);
        try { startBotService(); } catch (Exception e) {
            toast("启动失败：" + e.getMessage());
        }
        toast("正在启动 " + core.botName());
        handler.postDelayed(new Runnable() {
            public void run() { refreshHeader(); updateHomeDynamic(); }
        }, 800);
    }
    void restartBot() {
        core.setDesiredRunning(true);
        pluginUpdateChecked = false;
        checkPluginUpdatesOnStart(false);
        toast("正在重启（保留配置与登录态）");
        new Thread(new Runnable() {
            public void run() {
                try { stopService(new Intent(MainActivity.this, BotService.class)); }
                catch (Exception ignored) {}
                try { Thread.sleep(600); } catch (Exception ignored) {}
                handler.post(new Runnable() {
                    public void run() {
                        try { startBotService(); }
                        catch (Exception ignored) {}
                        handler.postDelayed(new Runnable() {
                            public void run() { refreshHeader(); updateHomeDynamic(); }
                        }, 800);
                    }
                });
            }
        }).start();
    }
    void stopBotConfirm() {
        dlg()
                .setTitle("关闭 " + core.botName() + "？")
                .setMessage("会停止前台服务并断开微信长轮询、QQ 个人号连接、QQ 官方 Bot、Discord、"
                        + "插件调度。配置与登录态保留，下次点启动不用重新扫码。")
                .setPositiveButton("关闭", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        core.setDesiredRunning(false);
                        try { stopService(new Intent(MainActivity.this, BotService.class)); }
                        catch (Exception ignored) {}
                        // 只由服务 onDestroy 串行停 Core。旧版这里延迟300ms
                        // 再兜底 core.stop()，用户关闭后马上启动会被误杀，
                        // 表现为关闭还重启/启动就停。
                        handler.postDelayed(new Runnable() {
                            public void run() {
                                refreshHeader();
                                updateHomeDynamic();
                                toast("已关闭");
                            }
                        }, 600);
                    }
                })
                .setNegativeButton("取消", null).show();
    }
    void refreshServiceNotification() {
        if (core.running && core.desiredRunning()) {
            try { startBotService(); } catch (Exception ignored) {}
        }
    }

    // ---------- 抽屉菜单 ----------
    void openDrawer() {
        drawerOpen = true;
        buildDrawer();
        drawerMask.animate().cancel();
        drawer.animate().cancel();
        drawerMask.setVisibility(View.VISIBLE);
        drawerMask.setAlpha(0f);
        drawerMask.animate().alpha(1f).setDuration(260)
                .setInterpolator(DECEL).start();
        drawer.setVisibility(View.VISIBLE);
        drawer.setTranslationX(-dp(drawerWidthDp));
        drawer.setAlpha(0.96f);
        drawer.animate().translationX(0).alpha(1f).setDuration(280)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f))
                .start();
        staggerChildrenX(drawerBox, 16);
    }
    void closeDrawer() {
        if (!drawerOpen && drawer.getVisibility() != View.VISIBLE) return;
        drawerOpen = false;
        drawerMask.animate().cancel();
        drawer.animate().cancel();
        drawerMask.animate().alpha(0f).setDuration(220)
                .setInterpolator(DECEL)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (!drawerOpen) drawerMask.setVisibility(View.GONE);
                    }
                }).start();
        drawer.animate().translationX(-dp(drawerWidthDp)).alpha(0.96f)
                .setDuration(240)
                .setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f))
                .withEndAction(new Runnable() {
                    public void run() {
                        if (!drawerOpen) drawer.setVisibility(View.GONE);
                    }
                }).start();
    }
    void buildDrawer() {
        drawer.removeAllViews();
        ScrollView ds = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(18), dp(14), dp(28));
        LinearLayout head = row();
        head.addView(logoView(40));
        head.addView(spacer(10));
        LinearLayout headTitles = new LinearLayout(this);
        headTitles.setOrientation(LinearLayout.VERTICAL);
        headTitles.addView(tv("SkyBOT", 20, INK, true));
        headTitles.addView(tv("手机直跑 · 不用服务器", 12, MUTED, false));
        head.addView(headTitles, new LinearLayout.LayoutParams(0, -2, 1));
        FrameLayout close = iconButton("ic_close", "关闭菜单");
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeDrawer(); }
        });
        head.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
        box.addView(head);
        // 运行状态行（照预览抽屉头）：真实状态，不写演示数据
        LinearLayout statusRow = row();
        statusRow.setPadding(dp(4), dp(14), dp(4), dp(2));
        statusRow.addView(tag(core.running ? "服务运行中" : "服务已停止",
                core.running ? 1 : 3));
        TextView statusDesc = tv(core.running ? "已运行 " + fmtUptime()
                : "在总览点启动", 12, MUTED, false);
        statusDesc.setPadding(dp(10), 0, 0, 0);
        statusRow.addView(statusDesc);
        box.addView(statusRow);

        int online = core.botOnlineCount();
        int pluginsOn = core.pluginCount() + countEnabledExtPlugins();
        int taskCount = 0;
        try { taskCount = core.tasks().length(); } catch (Exception ignored) {}
        drawerGroup(box, "系统");
        drawerItem(box, "ic_home", "总览", "", 0, null, -1);
        drawerItem(box, "ic_bot", "机器人",
                online > 0 ? online + " 在线" : "", 1, "platform-bots", 10);
        drawerItem(box, "ic_box", "模型提供商", "", 8, "providers", -1);
        drawerItem(box, "ic_puzzle", "插件",
                pluginsOn > 0 ? String.valueOf(pluginsOn) : "", 4, null, 0);
        drawerItem(box, "ic_sliders", "配置文件", "", 3, "platform-configs", 12);
        drawerItem(box, "ic_database", "数据与日志", "", 6, "diagnostics", -1);
        drawerGroup(box, "扩展");
        drawerItem(box, "ic_heart", "人格设定", "", 2, "platform-personas", 11);
        drawerItem(box, "ic_book_search", "知识库", "", 9, "knowledge", -1);
        drawerItem(box, "ic_clock", "未来任务",
                taskCount > 0 ? String.valueOf(taskCount) : "", 10, "tasks", -1);
        // 带扩展面板且已启用的插件：抽屉扩展区直接显示插件名，点进面板
        synchronized (core.pluginManager.installed) {
            for (final PluginManager.PluginInfo pp
                    : core.pluginManager.installed) {
                if (!pp.enabled || pp.pages.isEmpty()) continue;
                LinearLayout pr = row();
                pr.setBackground(round(0x00000000, 14));
                pr.setPadding(dp(10), dp(9), dp(12), dp(9));
                pr.setMinimumHeight(dp(54));
                LinearLayout.LayoutParams plp =
                        new LinearLayout.LayoutParams(-1, -2);
                plp.setMargins(0, dp(2), 0, dp(2));
                pr.setLayoutParams(plp);
                pr.addView(iconTile("ic_puzzle"));
                LinearLayout pmid = new LinearLayout(this);
                pmid.setOrientation(LinearLayout.VERTICAL);
                pmid.setPadding(dp(12), 0, 0, 0);
                pmid.addView(tv(pp.name, 15, INK, false));
                pr.addView(pmid, new LinearLayout.LayoutParams(0, -2, 1));
                pr.addView(iconView("ic_chevron_right", 18, MUTED));
                pressFeedback(pr, 0.98f);
                pr.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        closeDrawer();
                        openPluginPanel(pp, pp.pages.get(0));
                    }
                });
                box.addView(pr);
            }
        }

        View spacerV = new View(this);
        spacerV.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(28)));
        box.addView(spacerV);
        drawerItem(box, "ic_gear", "系统设置", "", 7, "settings", -1);
        TextView ver = tv("SkyBOT v" + Core.APP_VERSION.replace("-test", "") + (Core.APP_VERSION.contains("-test") ? " 测试版" : ""), 12, MUTED, false);
        ver.setPadding(dp(12), dp(8), 0, 0);
        box.addView(ver);

        ds.addView(box);
        drawerBox = box;
        drawer.addView(ds, new LinearLayout.LayoutParams(-1, -1));
    }
    void drawerGroup(LinearLayout box, String s) {
        TextView t = tv(s, 12, MUTED, true);
        t.setPadding(dp(12), dp(20), 0, dp(6));
        box.addView(t);
    }
    void drawerItem(LinearLayout box, String icon, final String title, String desc,
                    final int page, final String anchorName, final int pane) {
        LinearLayout r = row();
        boolean selected = page == tab;
        // 照预览：未选中项是干净列表行（无卡片框），选中项浅蓝胶囊底
        r.setBackground(selected ? round(ACCENT_SOFT, 14) : round(0x00000000, 14));
        r.setPadding(dp(10), dp(9), dp(12), dp(9));
        r.setMinimumHeight(dp(54));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(2), 0, dp(2));
        r.setLayoutParams(p);
        r.addView(iconTile(icon));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(12), 0, 0, 0);
        mid.addView(tv(title, 15, selected ? ACCENT_DARK : INK, selected));
        r.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        if (desc != null && desc.length() > 0) {
            // desc 作右侧徽标（在线数/插件数/任务数），照预览
            r.addView(tag(desc, selected ? 0 : 3));
        } else {
            r.addView(iconView("ic_chevron_right", 18, MUTED));
        }
        pressFeedback(r, 0.98f);
        if (selected) {
            final View tile = r.getChildAt(0);
            tile.post(new Runnable() {
                public void run() { popView(tile); }
            });
        }
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeDrawer();
                if (pane >= 10) platformPane = pane - 10;
                else if (pane >= 0) extPane = pane;
                go(page, anchorName);
            }
        });
        box.addView(r);
    }

    void go(int page, String anchorName) {
        if (anchorName != null) {
            if ("platform-bots".equals(anchorName) || "platform-more".equals(anchorName))
                { page = 1; platformPane = 0; }
            else if ("platform-personas".equals(anchorName) || "persona".equals(anchorName))
                { page = 2; platformPane = 1; }
            else if ("platform-configs".equals(anchorName))
                { page = 3; platformPane = 2; }
            else if ("providers".equals(anchorName)) page = 8;
            else if ("knowledge".equals(anchorName)) page = 9;
            else if ("tasks".equals(anchorName)) page = 10;
            else if ("trychat".equals(anchorName)) page = 5;
            else if ("ext-market".equals(anchorName)) { page = 4; pluginTab = 1; }
            else if ("diagnostics".equals(anchorName)) { page = 6; dataTab = 2; }
            else if ("sessions".equals(anchorName)) { page = 6; dataTab = 1; }
            else if ("stats".equals(anchorName)) { page = 6; dataTab = 0; }
            else if ("settings".equals(anchorName) || "personalization".equals(anchorName)
                    || "keepalive".equals(anchorName) || "system".equals(anchorName)
                    || "account".equals(anchorName) || "backup".equals(anchorName)
                    || "about".equals(anchorName) || "policy".equals(anchorName)) page = 7;
        }
        pendingAnchor = anchorName;
        showTab(page);
    }
    void showTab(int idx) {
        if (idx < 0 || idx > 11) idx = 0;
        // 先记住当前页滚动位置，切回来/刷新后恢复，不回顶
        if (pageBuilt && scroll != null && tab >= 0 && tab < 12)
            tabScrollY[tab] = scroll.getScrollY();
        final int fromTab = tab;
        final boolean pageChanged = idx != fromTab || !pageBuilt;
        animateStatsNext = pageChanged;
        tab = idx;
        if (subtitleView != null) {
            if (pageChanged) setTextFade(subtitleView, tr(PAGE_NAMES[idx]));
            else subtitleView.setText(tr(PAGE_NAMES[idx]));
        }
        anchors.clear();
        homeCtlTitle = null; homeCtlTag = null; homeCtlDesc = null;
        homeStartBtn = null; homeRestartBtn = null; homeStopBtn = null;
        homeConnectedVal = null; homeTodayVal = null;
        homeExtVal = null; homeUptimeVal = null;
        pageBox.removeAllViews();
        if (idx == 0) pageHome();
        else if (idx == 1) { platformPane = 0; pagePlatform(); }
        else if (idx == 2) { platformPane = 1; pagePlatform(); }
        else if (idx == 3) { platformPane = 2; pagePlatform(); }
        else if (idx == 4) pageExt();
        else if (idx == 5) pageAi();
        else if (idx == 6) pageData(true);
        else if (idx == 7) pageData(false);
        else if (idx == 8) pageProviders();
        else if (idx == 9) pageKnowledge();
        else if (idx == 10) pageFutureTasks();
        else pageUpdate();
        pageBuilt = true;
        if (pluginFabView != null) {
            boolean showFab = idx == 4 && extPane == 0;
            boolean wasVisible = pluginFabView.getVisibility() == View.VISIBLE;
            pluginFabView.setVisibility(showFab ? View.VISIBLE : View.GONE);
            if (showFab && !wasVisible) {
                pluginFabView.animate().cancel();
                pluginFabView.setAlpha(0f);
                pluginFabView.setTranslationY(dp(24));
                pluginFabView.setScaleX(0.85f);
                pluginFabView.setScaleY(0.85f);
                pluginFabView.animate().alpha(1f).translationY(0)
                        .scaleX(1f).scaleY(1f)
                        .setStartDelay(120).setDuration(280)
                        .setInterpolator(OVERSHOOT).start();
            }
        }
        // 页面切换动画：按抽屉顺序方向滑入+淡入；卡片/列表行错峰上浮
        // 同页刷新只做轻量错峰，避免每次操作整页闪烁
        pageBox.animate().cancel();
        if (pageChanged) {
            int dir = drawerRank(idx) >= drawerRank(fromTab) ? 1 : -1;
            pageBox.setAlpha(0f);
            pageBox.setTranslationX(dp(30 * dir));
            pageBox.animate().alpha(1f).translationX(0).setDuration(260)
                    .setInterpolator(DECEL).start();
        } else {
            pageBox.setAlpha(1f);
            pageBox.setTranslationX(0);
        }
        staggerChildren(pageBox, pageChanged ? 14 : 9, 20,
                pageChanged ? 26 : 18, pageChanged ? 14 : 8,
                pageChanged ? 250 : 210);
        // 卡片内部行再错峰一层（只前几张卡、每卡限 6 行，防卡顿）
        int nestedCards = 0;
        for (int i = 0; i < pageBox.getChildCount() && nestedCards < 5; i++) {
            View child = pageBox.getChildAt(i);
            if (child instanceof LinearLayout
                    && !"tabrow".equals(child.getTag())
                    && ((LinearLayout) child).getChildCount() > 1) {
                staggerChildren((LinearLayout) child, 6, 60 + i * 26L,
                        20, 8, 220);
                nestedCards++;
            }
        }
        addPressFeedbackRecursive(pageBox);
        final String target = pendingAnchor;
        pendingAnchor = null;
        final int restoreY = tabScrollY[idx];
        handler.post(new Runnable() {
            public void run() {
                if (target != null && anchors.containsKey(target)) {
                    View v = anchors.get(target);
                    int y = 0;
                    View cur = v;
                    while (cur != null && cur != pageBox) {
                        y += cur.getTop();
                        cur = (View) cur.getParent();
                    }
                    scroll.smoothScrollTo(0, Math.max(0, y - dp(8)));
                } else {
                    // 恢复该页上次滚动位置，不回顶
                    scroll.scrollTo(0, restoreY);
                }
            }
        });
    }
    String fmtUptime() {
        if (!core.running) return "—";
        long up = System.currentTimeMillis() - core.startAt;
        long sec = up / 1000;
        if (sec < 60) return sec + tr("秒");
        if (sec < 3600) return (sec / 60) + tr("分") + (sec % 60) + tr("秒");
        return (sec / 3600) + tr("小时") + ((sec % 3600) / 60) + tr("分") + (sec % 60) + tr("秒");
    }
    String serverDescText() {
        String ip = core.lanIp();
        StringBuilder sb = new StringBuilder();
        sb.append("SkyBOT · 运行时长 ").append(fmtUptime());
        synchronized (core.bots) {
            for (JSONObject b : core.bots) {
                if (!"qq".equals(Core.js(b, "platform", ""))) continue;
                Core.BotRuntime rt = core.runtimeOf(Core.js(b, "id", ""));
                sb.append("\n").append(Core.js(b, "name", "QQ机器人"))
                        .append(" ws://").append(ip).append(":")
                        .append(Core.ji(b, "onebotPort", 7493))
                        .append(rt != null && rt.listening ? "（监听中）" : "（未监听）");
            }
        }
        sb.append("\n").append(core.connectionSummary());
        if (core.serverError != null && core.serverError.length() > 0)
            sb.append("\n").append(core.serverError);
        return sb.toString();
    }
    /** 首页局部刷新：只改文字和按钮状态，不重建页面、不动滚动位置。 */
    void updateHomeDynamic() {
        if (homeCtlTitle == null) return;
        boolean running = core.running;
        pulseText(homeCtlTitle, tr(running ? "SkyBOT正在运行" : "SkyBOT已停止"));
        if (homeCtlTag != null) {
            pulseText(homeCtlTag, tr(running ? "运行正常" : "已停止"));
            homeCtlTag.setTextColor(running ? pal.success : MUTED);
            homeCtlTag.setBackground(round(running ? pal.successBg : pal.grayBg, 999));
        }
        if (homeCtlDesc != null)
            homeCtlDesc.setText(running ? serverDescText()
                    : "点启动后 SkyBOT 就开始运行：QQ 个人号连接端口开始监听，"
                    + "微信 / QQ / Discord / 插件按已启用状态连接。");
        setEnabledAnimated(homeStartBtn, !running);
        setEnabledAnimated(homeRestartBtn, running);
        setEnabledAnimated(homeStopBtn, running);
        int connected = core.botOnlineCount();
        if (homeConnectedVal != null)
            homeConnectedVal.setText(String.valueOf(connected));
        if (homeTodayVal != null)
            pulseText(homeTodayVal, String.valueOf(core.todayMsg.get()));
        if (homeExtVal != null)
            homeExtVal.setText(String.valueOf(
                    core.pluginCount() + countEnabledExtPlugins()));
        if (homeUptimeVal != null) homeUptimeVal.setText(fmtUptime());
    }

    // ---------- 首页 ----------
    LinearLayout statCard(String num, String lab, String sub) {
        LinearLayout c = card();
        TextView numView = tv(num, 25, ACCENT_DARK, true);
        c.addView(numView);
        if (animateStatsNext && num != null
                && num.matches("[0-9][0-9,]*")) {
            try {
                long v = Long.parseLong(num.replace(",", ""));
                if (v > 0) countUp(numView, v, num.contains(","));
            } catch (Exception ignored) {}
        }
        c.addView(tv(lab, 12, MUTED, false));
        if (sub != null && sub.length() > 0) c.addView(tv(sub, 12, MUTED, false));
        return c;
    }
    void statPair(LinearLayout a, LinearLayout b) {
        LinearLayout g = row();
        g.addView(a, new LinearLayout.LayoutParams(0, -2, 1));
        g.addView(spacer(10));
        g.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        pageBox.addView(g);
    }
    String fmtTokens(long n) {
        if (n >= 10000) return String.format(Locale.CHINA, "%.1fk", n / 1000.0);
        return String.valueOf(n);
    }

    /** AstrBot 式大标题（页首）。 */
    TextView bigTitle(String t) {
        TextView v = tv(t, 26, INK, true);
        v.setPadding(dp(2), dp(14), 0, dp(6));
        pageBox.addView(v);
        return v;
    }
    TextView pageDesc(String t) {
        TextView v = tv(t, 13, MUTED, false);
        v.setPadding(dp(2), 0, 0, dp(12));
        pageBox.addView(v);
        return v;
    }
    /** AstrBot 式横向标签行：选中胶囊高亮，点了回调切页内标签。 */
    void tabRow(String[] labels, int selected,
                final java.util.function.IntConsumer onPick) {
        tabRow(labels, null, selected, onPick);
    }
    /**
     * 横向标签行：等宽平分、超出一行换行；选中胶囊 + 底部指示条
     * 从上次选中位置滑动过来（页面重建后按方向补间），可带图标。
     */
    void tabRow(String[] labels, String[] icons, int selected,
                final java.util.function.IntConsumer onPick) {
        String key = "tab:" + java.util.Arrays.toString(labels);
        Integer prev = segmentPrev.get(key);
        segmentPrev.put(key, selected);
        final int prevIdx = prev == null ? selected : prev;
        int perRow = labels.length <= 4 ? Math.max(labels.length, 1) : 3;
        for (int start = 0; start < labels.length; start += perRow) {
            LinearLayout tabs = row();
            int end = Math.min(start + perRow, labels.length);
            Button selectedBtn = null;
            for (int i = start; i < end; i++) {
                final int idx = i;
                Button b = icons != null && i < icons.length
                        && icons[i] != null
                        ? btnIcon(labels[i], icons[i], i == selected)
                        : btn(labels[i], i == selected);
                if (i != selected) b.setBackground(cardBg());
                else selectedBtn = b;
                b.setMinHeight(dp(46));
                b.setMinWidth(0);
                b.setTextSize(13 * fontScale);
                b.setPadding(dp(6), dp(8), dp(6), dp(8));
                b.setSingleLine(true);
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(0, -2, 1);
                lp.setMargins(0, dp(6), i < end - 1 ? dp(8) : 0,
                        end >= labels.length ? dp(12) : dp(2));
                b.setLayoutParams(lp);
                b.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { onPick.accept(idx); }
                });
                tabs.addView(b);
            }
            if (selectedBtn == null) {
                tabs.setTag("tabrow");
                pageBox.addView(tabs);
                continue;
            }
            // 指示条覆盖层：定位到选中按钮底部，从上次列位置滑入
            FrameLayout wrap = new FrameLayout(this);
            wrap.setTag("tabrow");
            wrap.addView(tabs, new FrameLayout.LayoutParams(-1, -2));
            final View indicator = new View(this);
            indicator.setBackground(round(ACCENT, 999));
            indicator.setAlpha(0f);
            wrap.addView(indicator, new FrameLayout.LayoutParams(dp(28), dp(3)));
            pageBox.addView(wrap);
            final Button selBtn = selectedBtn;
            final int col = selected - start;
            final int prevCol = Math.max(0, Math.min(perRow - 1,
                    prevIdx - start));
            final int prevRowStart = (prevIdx / perRow) * perRow;
            final boolean sameRow = prevRowStart == start;
            wrap.post(new Runnable() {
                public void run() {
                    if (selBtn.getWidth() <= 0) return;
                    FrameLayout.LayoutParams ilp =
                            (FrameLayout.LayoutParams) indicator.getLayoutParams();
                    ilp.gravity = Gravity.TOP | Gravity.LEFT;
                    ilp.leftMargin = selBtn.getLeft()
                            + (selBtn.getWidth() - dp(28)) / 2;
                    ilp.topMargin = selBtn.getBottom() - dp(3);
                    indicator.setLayoutParams(ilp);
                    int dx = sameRow
                            ? (prevCol - col) * (selBtn.getWidth() + dp(8)) : 0;
                    indicator.setTranslationX(dx);
                    indicator.setAlpha(dx == 0 ? 0f : 1f);
                    indicator.animate().alpha(1f).translationX(0)
                            .setDuration(260).setInterpolator(DECEL).start();
                    if (prevIdx != selected) popView(selBtn);
                }
            });
        }
    }
    /** AstrBot 式下拉选择器按钮：左图标+名字+说明，右下拉箭头。 */
    Button selectorBtn(String title, String desc) {
        Button b = btn(desc == null || desc.length() == 0 ? title
                : title + "\n" + desc, false);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        b.setTextSize(15 * fontScale);
        b.setBackground(cardBg());
        b.setTextColor(INK);
        b.setPadding(dp(18), dp(14), dp(18), dp(14));
        Drawable d = iconDrawable("ic_chevron_right", MUTED);
        if (d != null) {
            d.setBounds(0, 0, dp(18), dp(18));
            b.setCompoundDrawables(null, null, d, null);
            b.setCompoundDrawablePadding(dp(8));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(10));
        b.setLayoutParams(lp);
        return b;
    }
    /** 通用 JSON 列表存储（模型提供商 / 知识库，存 Core 配置）。 */
    java.util.List<JSONObject> jsonStore(String key) {
        java.util.List<JSONObject> out = new ArrayList<JSONObject>();
        try {
            JSONArray a = new JSONArray(core.cfg(key, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(o);
            }
        } catch (Exception ignored) {}
        return out;
    }
    void saveJsonStore(String key, java.util.List<JSONObject> list) {
        JSONArray a = new JSONArray();
        for (JSONObject o : list) a.put(o);
        core.setCfgCommit(key, a.toString());
    }
    JSONObject findIn(java.util.List<JSONObject> list, String id) {
        for (JSONObject o : list)
            if (id != null && id.equals(Core.js(o, "id", ""))) return o;
        return list.isEmpty() ? null : list.get(0);
    }

    void pageHome() {
        boolean running = core.running;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String greet = hour < 6 ? "夜深了" : hour < 9 ? "早上好" : hour < 12 ? "上午好"
                : hour < 14 ? "中午好" : hour < 18 ? "下午好" : "晚上好";
        bigTitle(greet);
        // 运行状态胶囊 + 手动启动/重启/关闭
        LinearLayout ctl = card();
        LinearLayout ctlHead = row();
        homeCtlTag = tag(running ? "运行正常" : "已停止", running ? 1 : 3);
        ctlHead.addView(homeCtlTag);
        homeCtlTitle = tv(running ? "SkyBOT正在运行" : "SkyBOT已停止", 16, INK, true);
        homeCtlTitle.setPadding(dp(10), 0, 0, 0);
        ctlHead.addView(homeCtlTitle, new LinearLayout.LayoutParams(0, -2, 1));
        ctl.addView(ctlHead);
        homeCtlDesc = tv(running ? serverDescText()
                : "进入应用不会自动启动，点「启动」后 SkyBOT 才开始运行："
                + "QQ 个人号连接端口开始监听，微信 / QQ / Discord / 插件按已启用状态连接。",
                12, MUTED, false);
        homeCtlDesc.setLineSpacing(dp(3), 1f);
        homeCtlDesc.setPadding(0, dp(8), 0, 0);
        ctl.addView(homeCtlDesc);
        LinearLayout btns = row();
        btns.setPadding(0, dp(10), 0, 0);
        Button start = btnIcon("启动", "ic_play", true);
        Button restart = btnIcon("重启", "ic_restart", false);
        Button stop = dangerBtn("关闭");
        homeStartBtn = start; homeRestartBtn = restart; homeStopBtn = stop;
        start.setEnabled(!running); restart.setEnabled(running); stop.setEnabled(running);
        if (!running) pulsePrimary(start);
        if (!running) { restart.setAlpha(0.45f); stop.setAlpha(0.45f); }
        else start.setAlpha(0.45f);
        start.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startBot(); }
        });
        restart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restartBot(); }
        });
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { stopBotConfirm(); }
        });
        btns.addView(start, new LinearLayout.LayoutParams(0, -2, 1));
        btns.addView(spacer(8));
        btns.addView(restart, new LinearLayout.LayoutParams(0, -2, 1));
        btns.addView(spacer(8));
        btns.addView(stop, new LinearLayout.LayoutParams(0, -2, 1));
        ctl.addView(btns);
        pageBox.addView(ctl);

        // 三张统计卡（真实统计，没有就 0）
        long tok = core.tokenTodayTotal();
        LinearLayout tokCard = statCard(String.format(Locale.CHINA, "%,d", tok),
                "今日 Token 使用量",
                core.cfgLong("tokenEst", 0) > 0
                        ? "含估算 " + fmtTokens(core.cfgLong("tokenEst", 0)) : "按响应 usage 统计");
        pageBox.addView(tokCard);
        LinearLayout msgCard = statCard(String.valueOf(core.todayMsg.get()),
                "今日消息量", "机器人 " + core.botOnlineCount() + "/" + core.bots.size() + " 在线");
        homeTodayVal = (TextView) msgCard.getChildAt(0);
        pageBox.addView(msgCard);
        int activeSessions = 0;
        try { activeSessions = core.sessionList().size(); } catch (Exception ignored) {}
        LinearLayout sessCard = statCard(String.valueOf(activeSessions), "活跃会话",
                "人设 " + core.personas.size() + " · 配置文件 " + core.configs.size()
                        + " · 启用插件 " + (core.pluginCount() + countEnabledExtPlugins()));
        pageBox.addView(sessCard);

        // 系统状态
        section("系统状态");
        LinearLayout sys = card();
        homeUptimeVal = null;
        sys.addView(kvRow("运行时长", fmtUptime()));
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi =
                    new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            sys.addView(kvRow("内存", Core.fmtGB(mi.totalMem - mi.availMem)
                    + " / " + Core.fmtGB(mi.totalMem) + " GB"));
        } catch (Exception ignored) {}
        try {
            java.io.File dir = getFilesDir();
            sys.addView(kvRow("存储", "已用 "
                    + Core.fmtGB(dir.getTotalSpace() - dir.getFreeSpace())
                    + " / " + Core.fmtGB(dir.getTotalSpace()) + " GB（可用 "
                    + Core.fmtGB(dir.getFreeSpace()) + " GB）"));
        } catch (Exception ignored) {}
        sys.addView(kvRow("安卓保活", keepAliveSummary()));
        pageBox.addView(sys);

        // 快速引导
        section("快速引导");
        pageDesc("完成基础配置，立即开始使用 SkyBOT。");
        LinearLayout guide = card();
        JSONObject activeCfg = core.configById(core.cfg("activeConfigId", ""));
        boolean modelDone = activeCfg != null
                && core.chatProviderOf(activeCfg, false) != null;
        boolean botDone = core.bots.size() > 0 && core.botOnlineCount() > 0;
        boolean keepDone = core.cfgB("floatEnabled", false)
                || core.cfgB("wakeLockOn", true);
        guide.addView(guideRow(modelDone, "配置 AI 模型",
                "为 SkyBOT 配置模型提供商和对话模型。", 8, "providers"));
        guide.addView(guideRow(botDone, "配置平台机器人",
                "把 SkyBOT 连接到 QQ、微信、Discord 等平台。", 1, "platform-bots"));
        guide.addView(guideRow(keepDone, "保活设置",
                "悬浮窗和唤醒锁，防止安卓杀后台。", 7, "keepalive"));
        pageBox.addView(guide);

        // 相关资源
        section("相关资源");
        pageDesc("文档与生态资源，帮助你更好地使用 SkyBOT。");
        LinearLayout res = card();
        res.addView(resourceRow("GitHub", "SkyBOT 源码与插件生态（已开源 MIT）",
                "https://github.com/youran717/skybot"));
        res.addView(resourceRow("插件市场", "在插件页切换 SkyBOT / AstrBot 市场获取插件", null));
        res.addView(resourceRow("连接诊断", "检查各平台连接与配置", null));
        pageBox.addView(res);
    }
    LinearLayout guideRow(boolean done, String title, String desc,
                          final int page, final String anchorName) {
        LinearLayout r = featureRow(title, desc);
        TextView mark = tv(done ? "✓" : "○", 16, done ? pal.success : MUTED, true);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(round(done ? pal.successBg : pal.grayBg, 999));
        mark.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(30)));
        r.addView(mark, 0);
        ((LinearLayout) r.getChildAt(1)).setPadding(dp(10), 0, 0, 0);
        r.addView(tag(done ? "已完成" : "去配置", done ? 1 : 0));
        pressFeedback(r, 0.985f);
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(page, anchorName); }
        });
        return r;
    }
    LinearLayout resourceRow(String title, String desc, final String url) {
        LinearLayout r = featureRow(title, desc);
        r.addView(tv("›", 20, MUTED, false));
        pressFeedback(r, 0.985f);
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (url != null) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                    catch (Exception e) { toast("打不开浏览器：" + e.getMessage()); }
                } else if ("插件市场".equals(title)) go(4, "ext-market");
                else go(6, "diagnostics");
            }
        });
        return r;
    }
    int countEnabledExtPlugins() {
        int n = 0;
        synchronized (core.pluginManager.installed) {
            for (PluginManager.PluginInfo p : core.pluginManager.installed)
                if (p.enabled) n++;
        }
        return n;
    }
    String platformLabel(String p) {
        if ("wechat".equals(p)) return "微信 ClawBot";
        if ("qq".equals(p)) return "QQ个人号连接（兼容OneBot v11协议）";
        if ("qqofficial".equals(p)) return "QQ 官方 Bot";
        if ("discord".equals(p)) return "Discord";
        if ("telegram".equals(p)) return "Telegram";
        if ("matrix".equals(p)) return "Matrix";
        return "本机通知";
    }
    LinearLayout todoRow(String icon, String title, String desc, String btnText,
                         final Runnable action) {
        LinearLayout r = featureRow(title, desc);
        r.addView(iconTile(icon), 0);
        ((LinearLayout) r.getChildAt(1)).setPadding(dp(10), 0, 0, 0);
        Button b = btn(btnText, false);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        r.addView(b);
        return r;
    }
    LinearLayout statusRow(String icon, String name, String desc, String tagText,
                           boolean ok, final int page, final String anchorName) {
        LinearLayout r = row();
        r.setPadding(0, dp(7), 0, dp(7));
        r.addView(iconTile(icon));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(10), 0, 0, 0);
        mid.addView(tv(name, 15, INK, true));
        mid.addView(tv(desc, 12, MUTED, false));
        r.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(tag(tagText, ok ? 1 : 3));
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(page, anchorName); }
        });
        return r;
    }
    String wxTag() {
        String st = core.wxState();
        if ("connected".equals(st)) return "已连接";
        if ("waiting".equals(st) || "scanned".equals(st) || "need_verify".equals(st)) return "等待扫码";
        if ("stale".equals(st)) return "已失效";
        if ("expired".equals(st)) return "二维码过期";
        if ("failed".equals(st)) return "连接失败";
        return "未连接";
    }

    // ---------- 平台：机器人 / 人设库 / 配置文件（AstrBot 式三分） ----------
    String platformLabelOf(String pf) {
        if ("wechat".equals(pf)) return "微信 ClawBot";
        if ("qqofficial".equals(pf)) return "QQ 官方 Bot";
        if ("discord".equals(pf)) return "Discord";
        if ("telegram".equals(pf)) return "Telegram";
        if ("matrix".equals(pf)) return "Matrix";
        return "QQ 个人号连接";
    }
    void pagePlatform() {
        String[] titles = {"机器人", "人格设定", "配置文件"};
        bigTitle(titles[platformPane]);
        if (platformPane == 1)
            pageDesc("人格管人设本体：名字、系统提示、性格。称呼、唤醒词、回复风格在这里是默认值，"
                    + "配置文件里可以覆盖，以配置文件为准。");
        if (platformPane == 0) pageBotsPane();
        else if (platformPane == 1) { pagePersonasPane(); pagePersonaMemory(); }
        else pageConfigsPane();
        if (platformPane != 0) return;
        TextView moreTitle = section("更多平台");
        anchor("platform-more", moreTitle);
        LinearLayout more = card();
        more.addView(tv("Telegram 和 Matrix 已接入（测试版），点上方创建机器人选它们。"
                + "下面这些先留入口，后续按需求逐个接入，不假装已经能用。", 12, MUTED, false));
        String[][] platforms = {
                {"企业微信", "群机器人 Webhook / 应用消息"},
                {"飞书", "企业自建应用机器人"},
                {"钉钉", "群机器人 / 企业应用"},
                {"Slack / KOOK / LINE", "后续适配器扩展"},
                {"微信公众号", "需要域名回调"},
                {"自定义适配器", "Python 插件扩展新玩法（可扩展）"}};
        for (String[] pf : platforms) more.addView(planRow(pf[0], pf[1]));
        pageBox.addView(more);
    }


    /** AstrBot 式分组：分组标题行（左标题说明、右展开/收起）+ 可折叠内容。 */
    LinearLayout groupSection(LinearLayout parent, String title, String desc,
                              boolean openDefault) {
        View div = new View(this);
        div.setBackgroundColor(LINE);
        LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(-1, dp(1));
        dp2.setMargins(0, dp(14), 0, 0);
        div.setLayoutParams(dp2);
        parent.addView(div);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(openDefault ? View.VISIBLE : View.GONE);
        LinearLayout head = row();
        head.setPadding(0, dp(16), 0, dp(8));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(tv(title, 15, INK, true));
        if (desc != null && desc.length() > 0) {
            TextView d = tv(desc, 12, MUTED, false);
            d.setPadding(0, dp(2), 0, 0);
            mid.addView(d);
        }
        head.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        final TextView chev = tv(openDefault ? "收起" : "展开", 12, ACCENT_DARK, true);
        chev.setPadding(dp(10), dp(6), 0, dp(6));
        head.addView(chev);
        pressFeedback(head, 0.99f);
        head.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean open = body.getVisibility() != View.VISIBLE
                        || body.getAlpha() < 0.5f;
                chev.setText(tr(open ? "收起" : "展开"));
                popView(chev);
                toggleExpand(body, open);
            }
        });
        parent.addView(head);
        parent.addView(body);
        return body;
    }
    /** 设置索引行：左名称说明、右箭头，点了跳到对应分组。 */
    LinearLayout settingNavRow(String title, String desc, final String anchorName) {
        LinearLayout r = featureRow(title, desc);
        TextView arrow = tv("›", 20, MUTED, false);
        arrow.setPadding(dp(10), 0, 0, 0);
        r.addView(arrow);
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(7, anchorName); }
        });
        return r;
    }
    LinearLayout expandHeader(View left, String title, String desc,
                              final java.util.Set<String> expanded, final String id,
                              final LinearLayout body) {
        LinearLayout head = row();
        if (left != null) {
            if (left.getLayoutParams() == null)
                left.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
            head.addView(left); head.addView(spacer(10));
        }
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(tv(title, 15, INK, true));
        if (desc != null && desc.length() > 0) mid.addView(tv(desc, 12, MUTED, false));
        head.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        final TextView chev = tv(expanded.contains(id) ? "收起" : "展开", 12, ACCENT_DARK, true);
        head.addView(chev);
        pressFeedback(head, 0.99f);
        head.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean open = !expanded.contains(id);
                if (open) expanded.add(id); else expanded.remove(id);
                chev.setText(tr(open ? "收起" : "展开"));
                popView(chev);
                toggleExpand(body, open);
            }
        });
        return head;
    }
    FrameLayout botAvatarView(JSONObject bot, int sizeDp) {
        FrameLayout box = new FrameLayout(this);
        // 固定尺寸：不给尺寸时 logo 原图会把卡片撑满整屏
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setAdjustViewBounds(false);
        img.setMaxWidth(dp(sizeDp));
        img.setMaxHeight(dp(sizeDp));
        TextView text = tv("S", sizeDp / 2, Color.WHITE, true);
        text.setGravity(Gravity.CENTER);
        box.addView(img, new FrameLayout.LayoutParams(-1, -1));
        box.addView(text, new FrameLayout.LayoutParams(-1, -1));
        File f = new File(getFilesDir(), "avatar_" + Core.js(bot, "id", "") + ".png");
        boolean legacyFirst = Core.jb(bot, "legacy", false)
                && core.bots.indexOf(bot) == 0;
        if (f.exists()) {
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp != null) {
                img.setImageBitmap(bmp);
                img.setBackground(round(ACCENT, 999));
                text.setVisibility(View.GONE);
                return box;
            }
        }
        if (legacyFirst) {
            applyAvatar(img, text, sizeDp);
            return box;
        }
        int idx = Core.ji(bot, "avatarPreset", 0);
        if (idx < 0 || idx >= AVATAR_PRESETS.length) idx = 0;
        img.setBackground(round(presetColor(AVATAR_PRESETS[idx][1]), 999));
        text.setText(AVATAR_PRESETS[idx][0]);
        return box;
    }
    void chooseFromList(String title, final List<JSONObject> list,
                        final Runnable onPick, final String[] pickedId) {
        final String[] names = new String[list.size()];
        int checked = -1;
        for (int i = 0; i < list.size(); i++) {
            JSONObject o = list.get(i);
            if (pickedId[0] != null && pickedId[0].equals(Core.js(o, "id", "")))
                checked = i;
            String sub = "";
            if (o.has("prompt")) {
                sub = Core.js(o, "prompt", "").trim().replace("\n", " ");
                if (sub.length() == 0) sub = "还没填系统提示";
                else if (sub.length() > 42) sub = sub.substring(0, 42) + "…";
            } else if (o.has("personaId")) {
                JSONObject pe = core.personaOfConfig(o);
                sub = "人设「" + (pe == null ? "无" : Core.js(pe, "name", ""))
                        + "」· 模型 " + core.chatModelName(o, false);
            } else if (o.has("platform")) {
                sub = platformLabelOf(Core.js(o, "platform", ""));
            }
            names[i] = Core.js(o, "name", "未命名")
                    + (sub.length() > 0 ? "\n" + sub : "");
        }
        dlg().setTitle(title).setSingleChoiceItems(names, checked,
                new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                pickedId[0] = Core.js(list.get(w), "id", "");
                onPick.run();
            }
        }).show();
    }

    void pageBotsPane() {
        anchor("platform-bots", pageBox);
        anchor("platform-wechat", pageBox);
        anchor("platform-qq", pageBox);
        anchor("platform-official", pageBox);
        anchor("platform-discord", pageBox);
        // AstrBot 式：+ 创建机器人 + 下拉选择器，下方只显示选中机器人的设置表单
        Button create = btn("+  创建机器人", false);
        create.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        create.setTextColor(ACCENT_DARK);
        create.setBackground(round(0x00000000, 14));
        create.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String[][] kinds = {{"wechat", "微信 ClawBot"},
                        {"qq", "QQ 个人号（OneBot）"}, {"qqofficial", "QQ 官方 Bot"},
                        {"discord", "Discord"}, {"telegram", "Telegram"},
                        {"matrix", "Matrix"}};
                String[] subs = {"官方扫码连接，不用公网回调",
                        "兼容 OneBot v11，对接 LLBot / NapCat",
                        "官方 Bot，填 AppID / AppSecret",
                        "官方 Bot Token 连接",
                        "BotFather 给的 Token，长轮询",
                        "homeserver 地址加 access token"};
                String[] names = new String[kinds.length];
                for (int i = 0; i < kinds.length; i++)
                    names[i] = kinds[i][1] + "\n" + subs[i];
                dlg().setTitle("创建机器人").setItems(names,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                JSONObject bot = core.createBot(kinds[w][0],
                                        core.cfg("activeConfigId", ""));
                                selectedBotId = Core.js(bot, "id", "");
                                expandedBots.add(selectedBotId);
                                toast("已创建" + kinds[w][1] + "机器人，填好平台账号保存");
                                refreshCurrentPreservingScroll();
                            }
                        }).show();
            }
        });
        pageBox.addView(create);
        List<JSONObject> list;
        synchronized (core.bots) { list = new ArrayList<JSONObject>(core.bots); }
        if (list.isEmpty()) {
            LinearLayout c = card();
            c.addView(emptyState("暂无机器人，点「创建机器人」新建一个"));
            pageBox.addView(c);
            return;
        }
        JSONObject sel = findIn(list, selectedBotId);
        selectedBotId = Core.js(sel, "id", "");
        Core.BotRuntime srt = core.runtimeOf(selectedBotId);
        String selDesc = (srt != null && srt.connected ? "运行中"
                : Core.jb(sel, "enabled", true) ? "未连接" : "已停用")
                + " · " + platformLabelOf(Core.js(sel, "platform", "qq"));
        Button selector = selectorBtn(Core.js(sel, "name", "机器人"), selDesc);
        selector.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                List<JSONObject> bs;
                synchronized (core.bots) { bs = new ArrayList<JSONObject>(core.bots); }
                String[] names = new String[bs.size()];
                for (int i = 0; i < bs.size(); i++) {
                    JSONObject b = bs.get(i);
                    Core.BotRuntime rt = core.runtimeOf(Core.js(b, "id", ""));
                    names[i] = Core.js(b, "name", "机器人") + "\n"
                            + (rt != null && rt.connected ? "运行中"
                                    : Core.jb(b, "enabled", true) ? "未连接" : "已停用")
                            + " · " + platformLabelOf(Core.js(b, "platform", "qq"));
                }
                int checkedBot = -1;
                for (int i = 0; i < bs.size(); i++)
                    if (selectedBotId.equals(Core.js(bs.get(i), "id", ""))) checkedBot = i;
                dlg().setTitle("选择机器人").setSingleChoiceItems(names, checkedBot,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                selectedBotId = Core.js(bs.get(w), "id", "");
                                expandedBots.add(selectedBotId);
                                refreshCurrentPreservingScroll();
                            }
                        }).show();
            }
        });
        pageBox.addView(selector);
        expandedBots.add(selectedBotId);
        pageBotCard(sel);
    }

    void pageBotCard(final JSONObject bot) {
        final String id = Core.js(bot, "id", "");
        final String pf = Core.js(bot, "platform", "qq");
        final Core.BotRuntime rt = core.runtimeOf(id);
        JSONObject config = core.configOfBot(bot);
        JSONObject persona = core.personaOfConfig(config);
        boolean enabled = Core.jb(bot, "enabled", true);
        boolean connected = rt != null && rt.connected;
        LinearLayout card = card();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(expandedBots.contains(id) ? View.VISIBLE : View.GONE);
        String desc = platformLabelOf(pf) + " · "
                + (enabled ? (connected ? "已连接" : "未连接") : "已停用")
                + ("qq".equals(pf) ? " · 端口 " + Core.ji(bot, "onebotPort", 7493) : "");
        LinearLayout head = expandHeader(botAvatarView(bot, 42),
                Core.js(bot, "name", "机器人"), desc, expandedBots, id, body);
        // 启用开关放头部右侧（点开关不触发展开）
        final Switch onSw = sw(enabled);
        onSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                core.setBotEnabled(id, checked);
                toast(checked ? "机器人已启用" : "机器人已停用，只断它自己的连接");
                handler.postDelayed(new Runnable() {
                    public void run() { refreshCurrentPreservingScroll(); }
                }, 600);
            }
        });
        head.addView(onSw);
        card.addView(head);
        card.addView(body);

        body.addView(tv("配置文件「" + (config == null ? "无" : Core.js(config, "name", ""))
                + "」· 人设「" + (persona == null ? "无" : Core.js(persona, "name", "")) + "」",
                12, MUTED, false));
        body.addView(label("机器人名字"));
        final EditText nameIn = input("机器人名字", Core.js(bot, "name", ""), false);
        body.addView(nameIn);
        body.addView(label("头像（点预置切换，或上传图片）"));
        LinearLayout presets = row();
        for (int i = 0; i < AVATAR_PRESETS.length; i++) {
            final int idx = i;
            TextView p = tv(AVATAR_PRESETS[i][0], 16, Color.WHITE, true);
            p.setGravity(Gravity.CENTER);
            p.setBackground(round(presetColor(AVATAR_PRESETS[i][1]), 14));
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(42), dp(42));
            pp.setMargins(0, dp(4), dp(8), dp(4));
            p.setLayoutParams(pp);
            p.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try { bot.put("avatarPreset", idx); } catch (Exception ignored) {}
                    new File(getFilesDir(), "avatar_" + id + ".png").delete();
                    core.saveBots();
                    refreshCurrentPreservingScroll();
                }
            });
            presets.addView(p);
        }
        Button upload = btn("上传头像", false);
        upload.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pendingBotAvatarId = id;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.setType("image/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try { startActivityForResult(i, REQ_BOT_AVATAR); }
                catch (Exception e) { toast("打不开相册：" + e.getMessage()); }
            }
        });
        presets.addView(upload);
        body.addView(presets);

        body.addView(label("绑定配置文件（换它就换整套人设+模型+设置）"));
        Button cfgBtn = btn(config == null ? "选择配置文件"
                : Core.js(config, "name", "配置文件") + "（点选切换）", false);
        cfgBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String[] picked = {""};
                List<JSONObject> cfgs;
                synchronized (core.configs) { cfgs = new ArrayList<JSONObject>(core.configs); }
                chooseFromList("选择配置文件", cfgs, new Runnable() {
                    public void run() {
                        try { bot.put("configId", picked[0]); } catch (Exception ignored) {}
                        core.saveBots();
                        toast("已绑定配置文件，下一次回复生效");
                        refreshCurrentPreservingScroll();
                    }
                }, picked);
            }
        });
        body.addView(cfgBtn);

        // 平台字段
        final EditText[] fields = new EditText[4];
        final Switch[] switches = new Switch[2];
        if ("wechat".equals(pf)) {
            final TextView status = tv(rt != null && rt.weixin != null
                    ? rt.weixin.stateText() : "未连接", 13, MUTED, false);
            status.setTag("wxstatus_" + id);
            body.addView(status);
            final ImageView qr = new ImageView(this);
            qr.setTag("wxqr_" + id);
            qr.setBackground(round(Color.WHITE, 12));
            qr.setPadding(dp(10), dp(10), dp(10), dp(10));
            qr.setVisibility(View.GONE);
            LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(dp(240), dp(240));
            qp.gravity = Gravity.CENTER_HORIZONTAL;
            body.addView(qr, qp);
            LinearLayout verifyRow = row();
            verifyRow.setTag("wxverify_" + id);
            verifyRow.setVisibility(View.GONE);
            final EditText verifyInput = input("微信里显示的数字", "", false);
            verifyInput.setTag("wxverifyin_" + id);
            verifyInput.setInputType(InputType.TYPE_CLASS_NUMBER);
            verifyRow.addView(verifyInput, new LinearLayout.LayoutParams(0, -2, 1));
            Button verifyBtn = btn("提交验证码", true);
            verifyBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String code = verifyInput.getText().toString().trim();
                    if (code.length() == 0) { toast("先填微信里显示的数字"); return; }
                    if (rt != null && rt.weixin != null) rt.weixin.submitVerifyCode(code);
                    toast("已提交，正在验证");
                }
            });
            verifyRow.addView(verifyBtn);
            body.addView(verifyRow);
            LinearLayout actions = row();
            Button connect = btn(connected ? "已连接" : "连接微信", true);
            connect.setTag("wxconnect_" + id);
            connect.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (!core.running) { toast("服务未启动，先在首页点启动"); return; }
                    if (!Core.jb(bot, "enabled", true)) { toast("这个机器人已停用，先打开启用开关"); return; }
                    lastQrContent = "";
                    if (rt != null && rt.weixin != null) rt.weixin.connect();
                    toast("正在申请二维码");
                    updateWxUi();
                }
            });
            Button disconnect = btn("断开", false);
            disconnect.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dlg().setTitle("断开这个微信机器人？")
                            .setMessage("会清除它本机保存的微信登录态，下次要重新扫码。其他机器人不受影响。")
                            .setPositiveButton("断开", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    if (rt != null && rt.weixin != null) rt.weixin.disconnect();
                                    lastQrContent = "";
                                    updateWxUi();
                                    toast("已断开");
                                }
                            }).setNegativeButton("取消", null).show();
                }
            });
            actions.addView(connect, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(spacer(8));
            actions.addView(disconnect, new LinearLayout.LayoutParams(0, -2, 1));
            body.addView(actions);
            body.addView(tv("点「连接微信」出二维码，用这个机器人要绑的微信扫码确认。"
                    + "每个微信机器人的登录态分开存，重启不用重扫。", 12, MUTED, false));
        } else if ("qq".equals(pf)) {
            body.addView(tv(connected
                    ? "已通过 WebSocket 连接" + (rt != null && rt.qqSelf.length() > 0
                            ? " · " + rt.qqSelf : "")
                    : "未连接，等待 LLBot / NapCat 连接", 13, MUTED, false));
            LinearLayout revRow = featureRow("反向 WebSocket",
                    "本机监听，LLBot / NapCat 主动连进来");
            switches[0] = sw(Core.jb(bot, "onebotReverse", true));
            revRow.addView(switches[0]);
            body.addView(revRow);
            body.addView(label("WS端口（可自定义，1024-65535，每个 QQ 机器人一个）"));
            fields[0] = input("7493", String.valueOf(Core.ji(bot, "onebotPort", 7493)), false);
            fields[0].setInputType(InputType.TYPE_CLASS_NUMBER);
            body.addView(fields[0]);
            final TextView addrHint = tv("", 12, MUTED, false);
            final Runnable refreshAddr = new Runnable() {
                public void run() {
                    String p = fields[0].getText().toString().trim();
                    addrHint.setText(tr("保存后立即切换监听。这个机器人的 LLBot / NapCat 反向 WS 地址填 ws://"
                            + core.lanIp() + ":" + (p.length() > 0 ? p : "端口")
                            + "（兼容 OneBot v11 协议，Sky Bot 只是适配这个协议）"));
                }
            };
            refreshAddr.run();
            fields[0].addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                public void onTextChanged(CharSequence s, int a, int b, int c) {}
                public void afterTextChanged(android.text.Editable s) { refreshAddr.run(); }
            });
            body.addView(addrHint);
            body.addView(label("正向 WebSocket（可选）"));
            fields[1] = input("ws://127.0.0.1:3001", Core.js(bot, "onebotForward", ""), false);
            body.addView(fields[1]);
            body.addView(label("Access Token"));
            fields[2] = input("可选", Core.js(bot, "onebotToken", ""), true);
            body.addView(fields[2]);
        } else if ("qqofficial".equals(pf)) {
            body.addView(tv(rt != null && rt.official != null
                    ? rt.official.statusText() : "未连接", 13, MUTED, false));
            Button scan = btn("扫码一键创建官方 Bot（说明）", false);
            scan.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    infoDialog("扫码创建说明",
                            "QQ 官方没有公开的扫码一键创建协议，这个 App 不会假装扫码。\n\n"
                            + "请这样做：\n1. 打开 QQ 开放平台 q.qq.com，登录后创建机器人；\n"
                            + "2. 开通「单聊 / 群聊」能力并提交审核；\n"
                            + "3. 在开发设置里复制 AppID 和 AppSecret，填到下面；\n"
                            + "4. 把本机网络出口 IP 加进开放平台的 IP 白名单；\n"
                            + "5. 点「保存并连接」。\n\n"
                            + "注意：手机网络出口 IP 会变，变了要重新加白名单，这是官方限制。");
                }
            });
            body.addView(scan);
            body.addView(label("AppID"));
            fields[0] = input("手动填写官方 Bot AppID", Core.js(bot, "appId", ""), false);
            body.addView(fields[0]);
            boolean hasSecret = Core.js(bot, "secret", "").length() > 0;
            body.addView(label("AppSecret（只存本机，不写日志、不导出备份）"));
            fields[1] = input(hasSecret ? "已保存，留空不改" : "手动填写官方 Bot AppSecret", "", true);
            body.addView(fields[1]);
            LinearLayout sbRow = featureRow("沙箱环境", "关=正式环境；沙箱只能测沙箱配置的群/频道");
            switches[0] = sw(Core.jb(bot, "sandbox", false));
            sbRow.addView(switches[0]);
            body.addView(sbRow);
            body.addView(tv("群聊里需要 @官方 Bot 才会触发；私聊可直接发消息。"
                    + "官方是被动回复：只能在收到消息后限时回复，不能主动群发。", 12, MUTED, false));
        } else if ("discord".equals(pf)) {
            body.addView(tv(rt != null && rt.discord != null
                    ? rt.discord.statusText() : "未连接", 13, MUTED, false));
            body.addView(tv("只用官方 Bot Token，不要填个人账号 token。去 Discord 开发者后台"
                    + "建应用、加 Bot、复制 Token 填这里，Token 只存本机。", 12, MUTED, false));
            body.addView(tv("重要：想读普通频道消息内容，要在开发者后台 Bot 页打开 "
                    + "MESSAGE CONTENT INTENT。没开时只能处理 @它 的消息和私聊。",
                    12, pal.warn, false));
            body.addView(label("Bot Token（只存本机）"));
            fields[0] = input("粘贴 Discord Bot Token", Core.js(bot, "discordToken", ""), true);
            body.addView(fields[0]);
            Button invite = btn("邀请链接", false);
            invite.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String url = rt != null && rt.discord != null ? rt.discord.inviteUrl() : "";
                    if (url.length() == 0) {
                        toast("先保存并连接一次，拿到 Bot 身份后才能生成邀请链接");
                        return;
                    }
                    try {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(android.content.ClipData
                                .newPlainText("discord-invite", url));
                        toast("邀请链接已复制，用浏览器打开选服务器邀请");
                    } catch (Exception e) { toast("复制失败：" + e.getMessage()); }
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                    catch (Exception ignored) {}
                }
            });
            body.addView(invite);
        } else if ("telegram".equals(pf)) {
            body.addView(tv(rt != null && rt.telegram != null
                    ? rt.telegram.statusText() : "未连接", 13, MUTED, false));
            body.addView(tv("去 Telegram 找 @BotFather 发 /newbot 建机器人，"
                    + "把 Bot Token 填这里。长轮询连接，不用公网回调；"
                    + "群聊里 @机器人 或发指令触发，私聊直接发。Token 只存本机。",
                    12, MUTED, false));
            body.addView(label("Bot Token（只存本机）"));
            fields[0] = input("粘贴 Telegram Bot Token", Core.js(bot, "telegramToken", ""), true);
            body.addView(fields[0]);
        } else if ("matrix".equals(pf)) {
            body.addView(tv(rt != null && rt.matrix != null
                    ? rt.matrix.statusText() : "未连接", 13, MUTED, false));
            body.addView(tv("填 homeserver 地址和 access token（在 Matrix 客户端"
                    + "设置里看，或用账号登录接口获取）。长轮询同步，不用公网回调；"
                    + "被邀请进房间会自动加入。Token 只存本机。", 12, MUTED, false));
            body.addView(label("Homeserver 地址"));
            fields[0] = input("https://matrix.org", Core.js(bot, "matrixServer", ""), false);
            body.addView(fields[0]);
            body.addView(label("Access Token（只存本机）"));
            fields[1] = input("粘贴 access token", Core.js(bot, "matrixToken", ""), true);
            body.addView(fields[1]);
        }

        final Runnable botAutosave = new Runnable() {
            public void run() {
                try {
                    String n = nameIn.getText().toString().trim();
                    if (n.length() > 0)
                        bot.put("name", n.length() > 20 ? n.substring(0, 20) : n);
                    if ("qq".equals(pf)) {
                        try {
                            int port = Integer.parseInt(
                                    fields[0].getText().toString().trim());
                            if (port >= 1024 && port <= 65535
                                    && port != 6185 && port != 6199
                                    && port != 7473 && port != 7474)
                                bot.put("onebotPort", port);
                        } catch (Exception ignored) {}
                        if (switches[0] != null)
                            bot.put("onebotReverse", switches[0].isChecked());
                        bot.put("onebotForward", fields[1].getText().toString().trim());
                        bot.put("onebotToken", fields[2].getText().toString().trim());
                    } else if ("qqofficial".equals(pf)) {
                        bot.put("appId", fields[0].getText().toString().trim());
                        String sec = fields[1].getText().toString().trim();
                        if (sec.length() > 0) bot.put("secret", sec);
                        if (switches[0] != null)
                            bot.put("sandbox", switches[0].isChecked());
                    } else if ("discord".equals(pf)) {
                        bot.put("discordToken", fields[0].getText().toString().trim());
                    } else if ("telegram".equals(pf)) {
                        bot.put("telegramToken", fields[0].getText().toString().trim());
                    } else if ("matrix".equals(pf)) {
                        bot.put("matrixServer", fields[0].getText().toString().trim());
                        bot.put("matrixToken", fields[1].getText().toString().trim());
                    }
                } catch (Exception ignored) {}
                core.saveBots();
            }
        };
        watchAutosave(nameIn, botAutosave);
        for (int fi = 0; fi < fields.length; fi++)
            if (fields[fi] != null) watchAutosave(fields[fi], botAutosave);
        LinearLayout actions = row();
        actions.setPadding(0, dp(10), 0, 0);
        Button save = btn("保存并连接", true);
        final int oldPort = "qq".equals(pf) ? Core.ji(bot, "onebotPort", 7493) : -1;
        final Runnable doSave = new Runnable() {
            public void run() {
                String name = nameIn.getText().toString().trim();
                if (name.length() == 0) { toast("名字不能为空"); return; }
                try {
                    bot.put("name", name.length() > 20 ? name.substring(0, 20) : name);
                    if ("qq".equals(pf)) {
                        int port;
                        try { port = Integer.parseInt(fields[0].getText().toString().trim()); }
                        catch (Exception e) { toast("WS端口要填数字，例如 7493"); return; }
                        if (port < 1024 || port > 65535) {
                            toast("WS端口要在 1024 到 65535 之间"); return;
                        }
                        if (port == 6185 || port == 6199 || port == 7473 || port == 7474) {
                            toast("WS端口 " + port + " 不能用：6185/6199 是 AstrBot 的端口，"
                                    + "7473/7474 是旧冲突端口。QQ 个人号用 7493 起的端口");
                            return;
                        }
                        synchronized (core.bots) {
                            for (JSONObject other : core.bots) {
                                if (other != bot && "qq".equals(Core.js(other, "platform", ""))
                                        && Core.ji(other, "onebotPort", 0) == port) {
                                    toast("WS端口 " + port + " 被机器人「"
                                            + Core.js(other, "name", "")
                                            + "」用了，两个机器人不能同端口，换一个"); return;
                                }
                            }
                        }
                        bot.put("onebotPort", port);
                        bot.put("onebotReverse", switches[0].isChecked());
                        bot.put("onebotForward", fields[1].getText().toString().trim());
                        bot.put("onebotToken", fields[2].getText().toString().trim());
                    } else if ("qqofficial".equals(pf)) {
                        String appId = fields[0].getText().toString().trim();
                        String sec = fields[1].getText().toString().trim();
                        if (appId.length() == 0) { toast("先填 AppID"); return; }
                        if (sec.length() == 0 && Core.js(bot, "secret", "").length() == 0) {
                            toast("先填 AppSecret"); return;
                        }
                        bot.put("appId", appId);
                        if (sec.length() > 0) bot.put("secret", sec);
                        bot.put("sandbox", switches[0].isChecked());
                    } else if ("discord".equals(pf)) {
                        String tok = fields[0].getText().toString().trim();
                        if (tok.length() == 0) { toast("先填 Bot Token"); return; }
                        bot.put("discordToken", tok);
                    } else if ("telegram".equals(pf)) {
                        String tok = fields[0].getText().toString().trim();
                        if (tok.length() == 0) { toast("先填 Bot Token"); return; }
                        bot.put("telegramToken", tok);
                    } else if ("matrix".equals(pf)) {
                        String server = fields[0].getText().toString().trim();
                        String tok = fields[1].getText().toString().trim();
                        if (server.length() == 0) { toast("先填 homeserver 地址"); return; }
                        if (tok.length() == 0) { toast("先填 access token"); return; }
                        bot.put("matrixServer", server);
                        bot.put("matrixToken", tok);
                    }
                    bot.put("enabled", true);
                } catch (Exception ignored) {}
                String err = core.applyBotChange(id, oldPort);
                if (err != null) {
                    toast(err);
                } else if (!core.running) {
                    core.setDesiredRunning(true);
                    try { startBotService(); } catch (Exception ignored) {}
                    toast("已保存，正在启动 SkyBOT 连接这个机器人");
                } else if ("qq".equals(pf)
                        && Core.ji(bot, "onebotPort", 7493) != oldPort) {
                    toast("已保存，WS端口已切换到 " + Core.ji(bot, "onebotPort", 7493)
                            + "，LLBot / NapCat 改填 ws://" + core.lanIp()
                            + ":" + Core.ji(bot, "onebotPort", 7493));
                } else toast("已保存，正在连接这个机器人");
                handler.postDelayed(new Runnable() {
                    public void run() { refreshCurrentPreservingScroll(); }
                }, 1500);
            }
        };
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ("qq".equals(pf)) {
                    int port;
                    try { port = Integer.parseInt(fields[0].getText().toString().trim()); }
                    catch (Exception e) { toast("WS端口要填数字，例如 7493"); return; }
                    if (port < 1024 || port > 65535) {
                        toast("WS端口要在 1024 到 65535 之间"); return;
                    }
                    if (port == 6185 || port == 6199 || port == 7473 || port == 7474) {
                        toast("WS端口 " + port + " 不能用：6185/6199 是 AstrBot 的端口，"
                                + "7473/7474 是旧冲突端口。QQ 个人号用 7493 起的端口");
                        return;
                    }
                }
                doSave.run();
            }
        });
        actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(spacer(8));
        Button copy = btn("复制", false);
        copy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                JSONObject c = core.copyBot(id);
                if (c != null) expandedBots.add(Core.js(c, "id", ""));
                toast("已复制（默认停用，改好平台账号再启用，避免两个机器人抢同一个账号）");
                refreshCurrentPreservingScroll();
            }
        });
        actions.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(spacer(8));
        Button del = dangerBtn("删除");
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg().setTitle("删除机器人「" + Core.js(bot, "name", "") + "」？")
                        .setMessage("它的平台连接会断开，微信登录态会清除。人设和配置文件保留，不受影响。")
                        .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                core.deleteBot(id);
                                expandedBots.remove(id);
                                toast("已删除");
                                refreshCurrentPreservingScroll();
                            }
                        }).setNegativeButton("取消", null).show();
            }
        });
        actions.addView(del, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(actions);
        pageBox.addView(card);
    }

    void pagePersonasPane() {
        TextView t = section("人格列表（" + core.personas.size() + " 个人格）");
        anchor("platform-personas", t);
        Button add = btn("+  创建人格", true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                JSONObject p = core.createPersona();
                expandedPersonas.add(Core.js(p, "id", ""));
                toast("已创建人格，填好保存后去配置文件里选它");
                refreshCurrentPreservingScroll();
            }
        });
        pageBox.addView(add);
        List<JSONObject> list;
        synchronized (core.personas) { list = new ArrayList<JSONObject>(core.personas); }
        for (final JSONObject persona : list) {
            final String id = Core.js(persona, "id", "");
            int usedBy = 0;
            synchronized (core.configs) {
                for (JSONObject c : core.configs)
                    if (id.equals(Core.js(c, "personaId", ""))) usedBy++;
            }
            LinearLayout card = card();
            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setVisibility(expandedPersonas.contains(id) ? View.VISIBLE : View.GONE);
            String prompt = Core.js(persona, "prompt", "");
            card.addView(expandHeader(iconTile("ic_user"),
                    Core.js(persona, "name", "人设"),
                    (prompt.length() > 0 ? prompt.substring(0, Math.min(36, prompt.length())) + "…"
                            : "还没填系统提示") + " · 被 " + usedBy + " 个配置文件使用",
                    expandedPersonas, id, body));
            card.addView(body);
            body.addView(label("人设名字"));
            final EditText nameIn = input("人设名字", Core.js(persona, "name", ""), false);
            body.addView(nameIn);
            body.addView(label("系统提示（人设说明，写进 AI 提示）"));
            final EditText promptIn = input("例如 你是……说话完整、自然、带温度。",
                    prompt, false);
            promptIn.setMinLines(3);
            promptIn.setGravity(Gravity.TOP);
            body.addView(promptIn);
            body.addView(label("称呼主人方式"));
            final EditText callIn = input("例如 爸爸 / 主人 / 朋友",
                    Core.js(persona, "ownerCall", ""), false);
            body.addView(callIn);
            body.addView(label("唤醒词 / 别名（逗号分隔，群聊以它开头也会触发）"));
            final EditText wakeIn = input("例如 小悠, 鲸鲸",
                    Core.js(persona, "wakeWords", ""), false);
            body.addView(wakeIn);
            body.addView(label("回复风格"));
            final EditText styleIn = input("例如 活泼一点，偶尔撒娇",
                    Core.js(persona, "replyStyle", ""), false);
            body.addView(styleIn);
            body.addView(label("回复长度（点按钮切换）"));
            final String[] lenVal = {Core.js(persona, "replyLen", "适中")};
            final Button lenBtn = btn(lenVal[0], false);
            lenBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    lenVal[0] = "适中".equals(lenVal[0]) ? "简短"
                            : ("简短".equals(lenVal[0]) ? "详细" : "适中");
                    lenBtn.setText(tr(lenVal[0]));
                    try { persona.put("replyLen", lenVal[0]); }
                    catch (Exception ignored) {}
                    core.savePersonas();
                }
            });
            body.addView(lenBtn);
            final Runnable personaAutosave = new Runnable() {
                public void run() {
                    try {
                        String n = nameIn.getText().toString().trim();
                        if (n.length() > 0) persona.put("name", n);
                        persona.put("prompt", promptIn.getText().toString());
                        persona.put("ownerCall", callIn.getText().toString().trim());
                        persona.put("wakeWords", wakeIn.getText().toString().trim());
                        persona.put("replyStyle", styleIn.getText().toString().trim());
                        persona.put("replyLen", lenVal[0]);
                    } catch (Exception ignored) {}
                    core.savePersonas();
                }
            };
            watchAutosave(nameIn, personaAutosave);
            watchAutosave(promptIn, personaAutosave);
            watchAutosave(callIn, personaAutosave);
            watchAutosave(wakeIn, personaAutosave);
            watchAutosave(styleIn, personaAutosave);
            LinearLayout actions = row();
            actions.setPadding(0, dp(10), 0, 0);
            Button save = btn("保存人设", true);
            save.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String name = nameIn.getText().toString().trim();
                    if (name.length() == 0) { toast("名字不能为空"); return; }
                    try {
                        persona.put("name", name);
                        persona.put("prompt", promptIn.getText().toString());
                        persona.put("ownerCall", callIn.getText().toString().trim());
                        persona.put("wakeWords", wakeIn.getText().toString().trim());
                        persona.put("replyStyle", styleIn.getText().toString().trim());
                        persona.put("replyLen", lenVal[0]);
                    } catch (Exception ignored) {}
                    core.savePersonas();
                    toast("人设已保存，下一次回复生效（配置文件里填了覆盖项的以配置文件为准）");
                    refreshCurrentPreservingScroll();
                }
            });
            actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(spacer(8));
            Button copy = btn("复制", false);
            copy.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    JSONObject c = core.copyPersona(id);
                    if (c != null) expandedPersonas.add(Core.js(c, "id", ""));
                    toast("已复制人设");
                    refreshCurrentPreservingScroll();
                }
            });
            actions.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(spacer(8));
            Button del = dangerBtn("删除");
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dlg().setTitle("删除人设「" + Core.js(persona, "name", "") + "」？")
                            .setMessage("用它的配置文件会自动换成第一个人设。")
                            .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    String err = core.deletePersona(id);
                                    toast(err != null ? err : "已删除");
                                    expandedPersonas.remove(id);
                                    refreshCurrentPreservingScroll();
                                }
                            }).setNegativeButton("取消", null).show();
                }
            });
            actions.addView(del, new LinearLayout.LayoutParams(0, -2, 1));
            body.addView(actions);
            pageBox.addView(card);
        }
    }

    void pageConfigsPane() {
        anchor("platform-configs", pageBox);
        pageDesc("配置文件是最全面的设置集合：模型、人格、插件、策略都在这里，"
                + "机器人绑定哪个就全按那个生效。");
        final EditText cfgSearch = input("搜索配置文件…", "", false);
        pageBox.addView(cfgSearch);
        Button add = btn("+  新建配置文件", true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                JSONObject c = core.createConfig();
                selectedConfigId = Core.js(c, "id", "");
                expandedConfigs.add(selectedConfigId);
                toast("已新建配置文件，选好人设和模型保存，再去机器人那里绑定");
                refreshCurrentPreservingScroll();
            }
        });
        pageBox.addView(add);
        List<JSONObject> list;
        synchronized (core.configs) { list = new ArrayList<JSONObject>(core.configs); }
        if (list.isEmpty()) return;
        JSONObject selCfg = findIn(list, selectedConfigId);
        selectedConfigId = Core.js(selCfg, "id", "");
        Button cfgSelector = selectorBtn(Core.js(selCfg, "name", "配置文件"),
                "点选切换配置文件");
        cfgSelector.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                List<JSONObject> cs;
                synchronized (core.configs) { cs = new ArrayList<JSONObject>(core.configs); }
                String q = cfgSearch.getText().toString().trim();
                final List<JSONObject> shown = new ArrayList<JSONObject>();
                for (JSONObject c : cs)
                    if (q.length() == 0 || Core.js(c, "name", "").contains(q)) shown.add(c);
                if (shown.isEmpty()) { toast("没找到名字带「" + q + "」的配置文件"); return; }
                String[] names = new String[shown.size()];
                int checkedCfg = -1;
                for (int i = 0; i < shown.size(); i++) {
                    JSONObject c = shown.get(i);
                    if (selectedConfigId.equals(Core.js(c, "id", ""))) checkedCfg = i;
                    JSONObject pe = core.personaOfConfig(c);
                    names[i] = Core.js(c, "name", "配置文件") + "\n人设「"
                            + (pe == null ? "无" : Core.js(pe, "name", ""))
                            + "」· 模型 " + core.chatModelName(c, false);
                }
                dlg().setTitle("选择配置文件").setSingleChoiceItems(names, checkedCfg,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                selectedConfigId = Core.js(shown.get(w), "id", "");
                                expandedConfigs.add(selectedConfigId);
                                refreshCurrentPreservingScroll();
                            }
                        }).show();
            }
        });
        pageBox.addView(cfgSelector);
        tabRow(new String[]{"AI", "平台与消息", "访问控制", "插件"}, configTab,
                new java.util.function.IntConsumer() {
                    public void accept(int idx) {
                        configTab = idx;
                        refreshCurrentPreservingScroll();
                    }
                });
        for (final JSONObject config : list) {
            if (!selectedConfigId.equals(Core.js(config, "id", ""))) continue;
            final String id = Core.js(config, "id", "");
            JSONObject persona = core.personaOfConfig(config);
            int usedBy = 0;
            synchronized (core.bots) {
                for (JSONObject b : core.bots)
                    if (id.equals(Core.js(b, "configId", ""))) usedBy++;
            }
            boolean isActive = id.equals(core.cfg("activeConfigId", ""));
            LinearLayout card = card();
            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setVisibility(expandedConfigs.contains(id) ? View.VISIBLE : View.GONE);
            card.addView(expandHeader(iconTile("ic_folder"),
                    Core.js(config, "name", "配置文件")
                            + (isActive ? "（试聊使用中）" : ""),
                    "人设「" + (persona == null ? "无" : Core.js(persona, "name", "")) + "」"
                            + " · 模型 " + core.chatModelName(config, false)
                            + " · 被 " + usedBy + " 个机器人绑定",
                    expandedConfigs, id, body));
            card.addView(body);
            LinearLayout gPersona = groupSection(body, "AI · 人格与回复", "选人格、称呼、唤醒词、回复长度和风格", configTab == 0);
            gPersona.addView(label("配置文件名字"));
            final EditText nameIn = input("配置文件名字", Core.js(config, "name", ""), false);
            gPersona.addView(nameIn);
            gPersona.addView(label("使用的人设"));
            final String[] personaId = {Core.js(config, "personaId", "")};
            final Button personaBtn = btn(persona == null ? "选择人设"
                    : Core.js(persona, "name", "人设") + "（点选切换）", false);
            personaBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    List<JSONObject> ps;
                    synchronized (core.personas) { ps = new ArrayList<JSONObject>(core.personas); }
                    chooseFromList("选择人设", ps, new Runnable() {
                        public void run() {
                            try { config.put("personaId", personaId[0]); }
                            catch (Exception ignored) {}
                            core.saveConfigs();
                            JSONObject p = core.personaById(personaId[0]);
                            personaBtn.setText(tr((p == null ? "人设" : Core.js(p, "name", ""))
                                    + "（点选切换，保存后生效）"));
                        }
                    }, personaId);
                }
            });
            gPersona.addView(personaBtn);
            final Switch aiOn = sw(Core.jb(config, "aiEnabled", true));
            LinearLayout aiOnRow = featureRow("AI 总开关",
                    "关掉后绑这个配置文件的机器人不再调用 AI 回复");
            aiOnRow.addView(aiOn);
            gPersona.addView(aiOnRow);
            gPersona.addView(label("知识库（可选，内容会注入 AI 提示）"));
            final String[] kbId = {Core.js(config, "kbId", "")};
            JSONObject kbSel = kbId[0].length() > 0
                    ? findIn(jsonStore("kbJson"), kbId[0]) : null;
            final Button kbBtn = btn(kbSel == null ? "不使用知识库（点选）"
                    : Core.js(kbSel, "name", "知识库") + "（点选切换）", false);
            kbBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final List<JSONObject> kbs = jsonStore("kbJson");
                    String[] names = new String[kbs.size() + 1];
                    names[0] = "不使用知识库\n不注入知识库资料";
                    int checkedKb = 0;
                    for (int i = 0; i < kbs.size(); i++) {
                        if (kbId[0].equals(Core.js(kbs.get(i), "id", ""))) checkedKb = i + 1;
                        String content = Core.js(kbs.get(i), "content", "").trim();
                        names[i + 1] = Core.js(kbs.get(i), "name", "知识库")
                                + "\n" + (content.length() == 0 ? "还没有内容"
                                        : "资料 " + content.length() + " 字");
                    }
                    dlg().setTitle("选择知识库").setSingleChoiceItems(names, checkedKb,
                            new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    kbId[0] = w == 0 ? ""
                                            : Core.js(kbs.get(w - 1), "id", "");
                                    try { config.put("kbId", kbId[0]); }
                                    catch (Exception ignored) {}
                                    core.saveConfigs();
                                    kbBtn.setText(tr(w == 0 ? "不使用知识库（点选）"
                                            : Core.js(kbs.get(w - 1), "name", "知识库")
                                                    + "（点选切换，保存后生效）"));
                                }
                            }).show();
                }
            });
            gPersona.addView(kbBtn);
            gPersona.addView(tv("下面四项填了以配置文件为准，留空用人设里的。", 12, MUTED, false));
            gPersona.addView(label("称呼主人方式（覆盖人设，写进 AI 提示）"));
            final EditText ownerCallIn = input("例如 爸爸 / 主人 / 朋友",
                    config.has("ownerCall") ? Core.js(config, "ownerCall", "")
                            : (persona == null ? "" : Core.js(persona, "ownerCall", "")), false);
            gPersona.addView(ownerCallIn);
            gPersona.addView(label("唤醒词 / 别名（覆盖人设，逗号分隔，群聊以它开头也会触发）"));
            final EditText wakeIn = input("例如 小悠, 鲸鲸",
                    config.has("wakeWords") ? Core.js(config, "wakeWords", "")
                            : (persona == null ? "" : Core.js(persona, "wakeWords", "")), false);
            gPersona.addView(wakeIn);
            gPersona.addView(label("回复长度（覆盖人设，点按钮切换）"));
            final String[] lenVal = {config.has("replyLen") ? Core.js(config, "replyLen", "适中")
                    : (persona == null ? "适中" : Core.js(persona, "replyLen", "适中"))};
            final Button lenBtn = btn(lenVal[0], false);
            lenBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    lenVal[0] = "适中".equals(lenVal[0]) ? "简短"
                            : ("简短".equals(lenVal[0]) ? "详细" : "适中");
                    lenBtn.setText(tr(lenVal[0]));
                    try { config.put("replyLen", lenVal[0]); }
                    catch (Exception ignored) {}
                    core.saveConfigs();
                }
            });
            gPersona.addView(lenBtn);
            gPersona.addView(label("回复风格（覆盖人设，写进 AI 提示）"));
            final EditText styleIn = input("例如 活泼一点，偶尔撒娇",
                    config.has("replyStyle") ? Core.js(config, "replyStyle", "")
                            : (persona == null ? "" : Core.js(persona, "replyStyle", "")), false);
            gPersona.addView(styleIn);

            LinearLayout gModel = groupSection(body, "AI · 模型",
                    "API 地址、密钥、模型名在「模型提供商」页设置，这里只选已配好的模型",
                    configTab == 0);
            gModel.addView(tv("这里不填 API。每类模型选一个已在「模型提供商」页配好的，"
                    + "没配的点选会带你去配。", 12, MUTED, false));
            final String[][] otherKinds = {
                    {"chat", "对话模型", "providerId"},
                    {"chat", "备用对话模型", "backupProviderId"},
                    {"vision", "识图模型", "visionProviderId"},
                    {"image", "生图模型", "imageProviderId"},
                    {"stt", "语音转文字模型", "sttProviderId"},
                    {"tts", "文字转语音模型", "ttsProviderId"},
                    {"rerank", "重排模型", "rerankProviderId"}};
            final String[][] otherSel = new String[otherKinds.length][1];
            for (int oi = 0; oi < otherKinds.length; oi++) {
                final int oidx = oi;
                otherSel[oi][0] = Core.js(config, otherKinds[oi][2], "");
                JSONObject cur = otherSel[oi][0].length() > 0
                        ? findIn(jsonStore("providersJson"), otherSel[oi][0]) : null;
                final Button ob = btn(otherKinds[oi][1] + "："
                        + (cur == null ? "未选择（点选）"
                                : Core.js(cur, "name", "提供商")
                                        + (Core.js(cur, "model", "").trim().length() > 0
                                                ? " · " + Core.js(cur, "model", "") : "")
                                        + "（点选切换）"),
                        false);
                ob.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        final List<JSONObject> provs = providersOfKind(otherKinds[oidx][0]);
                        if (provs.isEmpty()) {
                            toast("还没有配" + otherKinds[oidx][1]
                                    + "，先去「模型提供商」页对应标签新增");
                            providerTab = kindTabIndex(otherKinds[oidx][0]);
                            go(8, "providers");
                            return;
                        }
                        String[] names = new String[provs.size() + 1];
                        names[0] = "不使用\n不选这个模型";
                        int checked = 0;
                        for (int i = 0; i < provs.size(); i++) {
                            JSONObject pr = provs.get(i);
                            if (otherSel[oidx][0].equals(Core.js(pr, "id", "")))
                                checked = i + 1;
                            String sub = Core.js(pr, "model", "").trim();
                            String base = Core.js(pr, "base", "").trim();
                            names[i + 1] = Core.js(pr, "name", "提供商") + "\n"
                                    + (sub.length() > 0 ? sub : "还没填模型名")
                                    + (base.length() > 0 ? " · " + base : "");
                        }
                        dlg().setTitle("选择" + otherKinds[oidx][1])
                                .setSingleChoiceItems(names, checked,
                                new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d, int w) {
                                        if (w == 0) {
                                            otherSel[oidx][0] = "";
                                            ob.setText(tr(otherKinds[oidx][1]
                                                    + "：未选择（点选）"));
                                        } else {
                                            JSONObject pr = provs.get(w - 1);
                                            otherSel[oidx][0] = Core.js(pr, "id", "");
                                            ob.setText(tr(otherKinds[oidx][1] + "："
                                                    + Core.js(pr, "name", "提供商")
                                                    + (Core.js(pr, "model", "").trim().length() > 0
                                                            ? " · " + Core.js(pr, "model", "") : "")
                                                    + "（点选切换，保存后生效）"));
                                        }
                                        try { config.put(otherKinds[oidx][2],
                                                otherSel[oidx][0]); }
                                        catch (Exception ignored) {}
                                        core.saveConfigs();
                                    }
                                }).show();
                    }
                });
                gModel.addView(ob);
            }
            gModel.addView(label("生成参数（属于这个配置文件，不是 API）"));
            LinearLayout mp1 = row();
            LinearLayout mpL = new LinearLayout(this);
            mpL.setOrientation(LinearLayout.VERTICAL);
            mpL.addView(label("温度"));
            final EditText tempIn = input("0.7", Core.js(config, "aiTemp", "0.7"), false);
            tempIn.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            mpL.addView(tempIn);
            LinearLayout mpR = new LinearLayout(this);
            mpR.setOrientation(LinearLayout.VERTICAL);
            mpR.addView(label("Top P（1=不限制）"));
            final EditText topPIn = input("1", Core.js(config, "aiTopP", "1"), false);
            topPIn.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            mpR.addView(topPIn);
            mp1.addView(mpL, new LinearLayout.LayoutParams(0, -2, 1));
            mp1.addView(spacer(10));
            mp1.addView(mpR, new LinearLayout.LayoutParams(0, -2, 1));
            gModel.addView(mp1);
            LinearLayout mp2 = row();
            LinearLayout mpL2 = new LinearLayout(this);
            mpL2.setOrientation(LinearLayout.VERTICAL);
            mpL2.addView(label("频率惩罚（0=关）"));
            final EditText freqIn = input("0", Core.js(config, "aiFreqPenalty", "0"), false);
            freqIn.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
            mpL2.addView(freqIn);
            LinearLayout mpR2 = new LinearLayout(this);
            mpR2.setOrientation(LinearLayout.VERTICAL);
            mpR2.addView(label("存在惩罚（0=关）"));
            final EditText presIn = input("0", Core.js(config, "aiPresencePenalty", "0"), false);
            presIn.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
            mpR2.addView(presIn);
            mp2.addView(mpL2, new LinearLayout.LayoutParams(0, -2, 1));
            mp2.addView(spacer(10));
            mp2.addView(mpR2, new LinearLayout.LayoutParams(0, -2, 1));
            gModel.addView(mp2);
            LinearLayout mp3 = row();
            LinearLayout mpL3 = new LinearLayout(this);
            mpL3.setOrientation(LinearLayout.VERTICAL);
            mpL3.addView(label("输出上限（Token）"));
            final EditText maxTIn = input("1024", Core.js(config, "aiMaxTokens", "1024"), false);
            maxTIn.setInputType(InputType.TYPE_CLASS_NUMBER);
            mpL3.addView(maxTIn);
            LinearLayout mpR3 = new LinearLayout(this);
            mpR3.setOrientation(LinearLayout.VERTICAL);
            mpR3.addView(label("记住轮数"));
            final EditText roundsIn = input("10", Core.js(config, "aiRounds", "10"), false);
            roundsIn.setInputType(InputType.TYPE_CLASS_NUMBER);
            mpR3.addView(roundsIn);
            mp3.addView(mpL3, new LinearLayout.LayoutParams(0, -2, 1));
            mp3.addView(spacer(10));
            mp3.addView(mpR3, new LinearLayout.LayoutParams(0, -2, 1));
            gModel.addView(mp3);
            gModel.addView(label("超时（秒）"));
            final EditText timeoutIn = input("60", Core.js(config, "aiTimeout", "60"), false);
            timeoutIn.setInputType(InputType.TYPE_CLASS_NUMBER);
            gModel.addView(timeoutIn);
            LinearLayout gPlugin = groupSection(body, "插件", "这个配置文件里每个插件开还是关", configTab == 3);
            final java.util.Set<String> offSet = new java.util.HashSet<String>();
            for (String x : Core.js(config, "pluginsOff", "").split(",")) {
                String v = x.trim();
                if (v.length() > 0) offSet.add(v);
            }
            for (String[] p : Core.PLUGINS) {
                final String pid = p[0];
                LinearLayout r = featureRow(p[1], p[2]);
                Switch s = sw(core.pluginOn(pid) && !offSet.contains(pid));
                s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (checked) offSet.remove(pid); else offSet.add(pid);
                    }
                });
                r.addView(s);
                gPlugin.addView(r);
            }
            gPlugin.addView(tv("Python 插件在插件页统一启停。", 12, MUTED, false));

            LinearLayout gStrategy = groupSection(body, "平台与消息 / 访问控制", "群聊触发、防重复、管理员、记忆和频率上限", configTab == 1 || configTab == 2);
            final Switch groupOnlyAt = sw(Core.jb(config, "groupOnlyAt", true));
            LinearLayout r1 = featureRow("群聊只在 @/指令/唤醒词时回复", "关掉则群里每条都可能回复");
            r1.addView(groupOnlyAt);
            gStrategy.addView(r1);
            final Switch dedupe = sw(Core.jb(config, "dedupeOn", true));
            LinearLayout r2 = featureRow("防重复回复",
                    "同一机器人两路身份在同群时，同一条消息只回一次（按机器人隔离）");
            r2.addView(dedupe);
            gStrategy.addView(r2);
            final Switch adminOnly = sw(Core.jb(config, "adminOnlyAi", false));
            LinearLayout r3 = featureRow("AI 只回管理员", "管理员名单在设置页权限策略里填");
            r3.addView(adminOnly);
            gStrategy.addView(r3);
            final Switch memory = sw(Core.jb(config, "memoryOn", true));
            LinearLayout r4 = featureRow("长期记忆", "按机器人和会话分开记，发「记住：内容」可手动写入");
            r4.addView(memory);
            gStrategy.addView(r4);
            final Switch memoryAuto = sw(Core.jb(config, "memoryAuto", true));
            LinearLayout r5 = featureRow("自动记摘要", "每轮对话后存一行压缩摘要（长期记忆开时生效）");
            r5.addView(memoryAuto);
            gStrategy.addView(r5);
            gStrategy.addView(label("每人每分钟上限（0=不限）"));
            final EditText rateU = input("0",
                    String.valueOf(Core.ji(config, "rateUserPerMin", 0)), false);
            rateU.setInputType(InputType.TYPE_CLASS_NUMBER);
            gStrategy.addView(rateU);
            gStrategy.addView(label("每群每分钟上限（0=不限）"));
            final EditText rateG = input("0",
                    String.valueOf(Core.ji(config, "rateGroupPerMin", 0)), false);
            rateG.setInputType(InputType.TYPE_CLASS_NUMBER);
            gStrategy.addView(rateG);
            gStrategy.addView(label("防刷屏上限（10 秒内同人同群条数）"));
            final EditText spam = input("8",
                    String.valueOf(Core.ji(config, "antispamLimit", 8)), false);
            spam.setInputType(InputType.TYPE_CLASS_NUMBER);
            gStrategy.addView(spam);

            gStrategy.addView(planRow("好感度 / 心情 / 作息", "关系数值与主动问候"));
            final Runnable configAutosave = new Runnable() {
                public void run() {
                    try {
                        String n = nameIn.getText().toString().trim();
                        if (n.length() > 0) config.put("name", n);
                        config.put("personaId", personaId[0]);
                        config.put("aiEnabled", aiOn.isChecked());
                        config.put("kbId", kbId[0]);
                        for (int oi = 0; oi < otherKinds.length; oi++)
                            config.put(otherKinds[oi][2], otherSel[oi][0]);
                        config.put("ownerCall", ownerCallIn.getText().toString().trim());
                        config.put("wakeWords", wakeIn.getText().toString().trim());
                        config.put("replyLen", lenVal[0]);
                        config.put("replyStyle", styleIn.getText().toString().trim());
                        config.put("aiTemp", tempIn.getText().toString().trim());
                        config.put("aiTopP", topPIn.getText().toString().trim());
                        config.put("aiFreqPenalty", freqIn.getText().toString().trim());
                        config.put("aiPresencePenalty", presIn.getText().toString().trim());
                        config.put("aiMaxTokens", maxTIn.getText().toString().trim());
                        config.put("aiRounds", roundsIn.getText().toString().trim());
                        config.put("aiTimeout", timeoutIn.getText().toString().trim());
                        StringBuilder off = new StringBuilder();
                        for (String x : offSet) {
                            if (off.length() > 0) off.append(",");
                            off.append(x);
                        }
                        config.put("pluginsOff", off.toString());
                        config.put("groupOnlyAt", groupOnlyAt.isChecked());
                        config.put("dedupeOn", dedupe.isChecked());
                        config.put("adminOnlyAi", adminOnly.isChecked());
                        config.put("memoryOn", memory.isChecked());
                        config.put("memoryAuto", memoryAuto.isChecked());
                        config.put("rateUserPerMin",
                                parseIntOr(rateU.getText().toString(), 0));
                        config.put("rateGroupPerMin",
                                parseIntOr(rateG.getText().toString(), 0));
                        config.put("antispamLimit",
                                parseIntOr(spam.getText().toString(), 8));
                    } catch (Exception ignored) {}
                    core.saveConfigs();
                }
            };
            watchAutosave(nameIn, configAutosave);
            watchAutosave(ownerCallIn, configAutosave);
            watchAutosave(wakeIn, configAutosave);
            watchAutosave(styleIn, configAutosave);
            watchAutosave(tempIn, configAutosave);
            watchAutosave(topPIn, configAutosave);
            watchAutosave(freqIn, configAutosave);
            watchAutosave(presIn, configAutosave);
            watchAutosave(maxTIn, configAutosave);
            watchAutosave(roundsIn, configAutosave);
            watchAutosave(timeoutIn, configAutosave);
            watchAutosave(rateU, configAutosave);
            watchAutosave(rateG, configAutosave);
            watchAutosave(spam, configAutosave);
            CompoundButton.OnCheckedChangeListener cfgSwitch =
                    new CompoundButton.OnCheckedChangeListener() {
                        public void onCheckedChanged(CompoundButton b, boolean c) {
                            autosaveLater(configAutosave);
                        }
                    };
            aiOn.setOnCheckedChangeListener(cfgSwitch);
            groupOnlyAt.setOnCheckedChangeListener(cfgSwitch);
            dedupe.setOnCheckedChangeListener(cfgSwitch);
            adminOnly.setOnCheckedChangeListener(cfgSwitch);
            memory.setOnCheckedChangeListener(cfgSwitch);
            memoryAuto.setOnCheckedChangeListener(cfgSwitch);
            LinearLayout actions = row();
            actions.setPadding(0, dp(10), 0, 0);
            Button save = btn("保存配置文件", true);
            save.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String name = nameIn.getText().toString().trim();
                    if (name.length() == 0) { toast("名字不能为空"); return; }
                    try {
                        config.put("name", name);
                        config.put("personaId", personaId[0]);
                        config.put("aiEnabled", aiOn.isChecked());
                        config.put("kbId", kbId[0]);
                        for (int oi = 0; oi < otherKinds.length; oi++)
                            config.put(otherKinds[oi][2], otherSel[oi][0]);
                        config.put("ownerCall", ownerCallIn.getText().toString().trim());
                        config.put("wakeWords", wakeIn.getText().toString().trim());
                        config.put("replyLen", lenVal[0]);
                        config.put("replyStyle", styleIn.getText().toString().trim());
                        config.put("aiTemp", tempIn.getText().toString().trim());
                        config.put("aiTopP", topPIn.getText().toString().trim());
                        config.put("aiFreqPenalty", freqIn.getText().toString().trim());
                        config.put("aiPresencePenalty", presIn.getText().toString().trim());
                        config.put("aiMaxTokens", maxTIn.getText().toString().trim());
                        config.put("aiRounds", roundsIn.getText().toString().trim());
                        config.put("aiTimeout", timeoutIn.getText().toString().trim());
                        StringBuilder off = new StringBuilder();
                        for (String x : offSet) {
                            if (off.length() > 0) off.append(",");
                            off.append(x);
                        }
                        config.put("pluginsOff", off.toString());
                        config.put("groupOnlyAt", groupOnlyAt.isChecked());
                        config.put("dedupeOn", dedupe.isChecked());
                        config.put("adminOnlyAi", adminOnly.isChecked());
                        config.put("memoryOn", memory.isChecked());
                        config.put("memoryAuto", memoryAuto.isChecked());
                        config.put("rateUserPerMin", parseIntOr(rateU.getText().toString(), 0));
                        config.put("rateGroupPerMin", parseIntOr(rateG.getText().toString(), 0));
                        config.put("antispamLimit", parseIntOr(spam.getText().toString(), 8));
                    } catch (Exception ignored) {}
                    core.saveConfigs();
                    toast("配置文件已保存，绑它的机器人下一次回复生效");
                    refreshCurrentPreservingScroll();
                }
            });
            actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(spacer(8));
            Button useTry = btn(isActive ? "试聊使用中" : "试聊用它", false);
            useTry.setEnabled(!isActive);
            useTry.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.setCfgCommit("activeConfigId", id);
                    toast("试聊已切换到这个配置文件");
                    refreshCurrentPreservingScroll();
                }
            });
            actions.addView(useTry, new LinearLayout.LayoutParams(0, -2, 1));
            body.addView(actions);
            LinearLayout actions2 = row();
            actions2.setPadding(0, dp(8), 0, 0);
            Button copy = btn("复制", false);
            copy.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    JSONObject c = core.copyConfig(id);
                    if (c != null) selectedConfigId = Core.js(c, "id", ""); expandedConfigs.add(selectedConfigId);
                    toast("已复制配置文件");
                    refreshCurrentPreservingScroll();
                }
            });
            actions2.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            actions2.addView(spacer(8));
            Button del = dangerBtn("删除");
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dlg().setTitle("删除配置文件「" + Core.js(config, "name", "") + "」？")
                            .setMessage("绑它的机器人会自动换成第一个配置文件。")
                            .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    String err = core.deleteConfig(id);
                                    toast(err != null ? err : "已删除");
                                    expandedConfigs.remove(id);
                                    refreshCurrentPreservingScroll();
                                }
                            }).setNegativeButton("取消", null).show();
                }
            });
            actions2.addView(del, new LinearLayout.LayoutParams(0, -2, 1));
            body.addView(actions2);
            pageBox.addView(card);
        }
    }
    int parseIntOr(String s, int d) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return d; }
    }

    void updateWxUi() {
        // 每个微信机器人卡片各自刷新状态/二维码（按 tag 找控件）
        synchronized (core.bots) {
            for (JSONObject bot : core.bots) {
                if (!"wechat".equals(Core.js(bot, "platform", ""))) continue;
                String id = Core.js(bot, "id", "");
                Core.BotRuntime rt = core.runtimeOf(id);
                if (rt == null || rt.weixin == null || pageBox == null) continue;
                TextView status = (TextView) pageBox.findViewWithTag("wxstatus_" + id);
                if (status != null) status.setText(tr(rt.weixin.stateText()));
                Button connect = (Button) pageBox.findViewWithTag("wxconnect_" + id);
                if (connect != null) {
                    String st = rt.weixin.state();
                    connect.setText(tr("connected".equals(st) ? "已连接"
                            : ("stale".equals(st) || "failed".equals(st) || "expired".equals(st))
                            ? "重新扫码" : "连接微信"));
                }
                View verifyRow = pageBox.findViewWithTag("wxverify_" + id);
                if (verifyRow != null)
                    verifyRow.setVisibility("need_verify".equals(rt.weixin.state())
                            ? View.VISIBLE : View.GONE);
                ImageView qr = (ImageView) pageBox.findViewWithTag("wxqr_" + id);
                if (qr != null) {
                    String content = rt.weixin.qrContent();
                    if (content == null || content.length() == 0) {
                        qr.setVisibility(View.GONE);
                    } else {
                        qr.setVisibility(View.VISIBLE);
                        String key = id + "|" + content;
                        if (!key.equals(lastQrContent)) {
                            lastQrContent = key;
                            try { qr.setImageBitmap(qrBitmap(content)); }
                            catch (Exception e) {
                                if (status != null) status.setText("二维码生成失败，请点连接微信重试");
                            }
                        }
                    }
                }
            }
        }
    }
    Bitmap qrBitmap(String content) {
        QrCode code = QrCode.encodeText(content, QrCode.Ecc.MEDIUM);
        int scale = 8, border = 4;
        int size = (code.size + border * 2) * scale;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < code.size; y++)
            for (int x = 0; x < code.size; x++) {
                int color = code.getModule(x, y) ? Color.BLACK : Color.WHITE;
                for (int dy = 0; dy < scale; dy++)
                    for (int dx = 0; dx < scale; dx++)
                        bmp.setPixel((x + border) * scale + dx, (y + border) * scale + dy, color);
            }
        return bmp;
    }

    // ---------- 扩展 ----------
    void pageExt() {
        bigTitle("插件");
        String[] panes = {"插件", "pip 库", "技能", "MCP", "管理行为"};
        tabRow(panes, new String[]{"ic_puzzle", "ic_package_down", "ic_zap",
                "ic_server_network", "ic_wrench"}, extPane,
                new java.util.function.IntConsumer() {
            public void accept(int idx) { extPane = idx; showTab(4); }
        });
        if (extPane == 0) extPlugins();
        else if (extPane == 1) extPip();
        else if (extPane == 2) extSkills();
        else if (extPane == 3) extMcp();
        else extCommands();
    }

    void extPlugins() {
        LinearLayout seg = row();
        Button segInstalled = btn("已安装", pluginTab == 0);
        if (pluginTab != 0) segInstalled.setBackground(cardBg());
        Button segMarket = btn("插件市场", pluginTab == 1);
        if (pluginTab != 1) segMarket.setBackground(cardBg());
        segInstalled.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pluginTab = 0; showTab(4); }
        });
        segMarket.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pluginTab = 1; showTab(4); }
        });
        segInstalled.setMinHeight(dp(48));
        segMarket.setMinHeight(dp(48));
        seg.addView(segInstalled, new LinearLayout.LayoutParams(0, -2, 1));
        seg.addView(spacer(8));
        seg.addView(segMarket, new LinearLayout.LayoutParams(0, -2, 1));
        pageBox.addView(seg);
        animateSegmentSelection("pluginTab", pluginTab,
                segInstalled, segMarket);
        if (pluginTab == 1) { pagePythonPlugins(); return; }
        LinearLayout card = card();
        anchor("ext-market", card);
        final EditText search = input("搜索插件，例如 群管理、关键词、提醒", "", false);
        card.addView(search);
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(listBox);
        final String[] cat = {"all"};
        LinearLayout catsBox = new LinearLayout(this);
        catsBox.setOrientation(LinearLayout.VERTICAL);
        String[][] catDefs = {{"all", "全部", "ic_grid"}, {"ai", "AI", "ic_cpu"},
                {"group", "群管理", "ic_users"}, {"tool", "工具", "ic_wrench"},
                {"automation", "自动化", "ic_clock"}};
        final List<Button> catBtns = new ArrayList<Button>();
        for (final String[] cd : catDefs) {
            Button b = btnIcon(cd[1], cd[2], "all".equals(cd[0]));
            b.setTextSize(12 * fontScale);
            b.setPadding(dp(6), dp(6), dp(6), dp(6));
            b.setMinHeight(dp(40));
            b.setMinWidth(0);
            b.setSingleLine(true);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    cat[0] = cd[0];
                    for (int ci = 0; ci < catBtns.size(); ci++) {
                        Button x = catBtns.get(ci);
                        boolean on = x == v;
                        x.setBackground(round(on ? ACCENT : ACCENT_SOFT, 999));
                        x.setTextColor(on ? Color.WHITE : ACCENT_DARK);
                        Drawable cd2 = iconDrawable(catDefs[ci][2],
                                on ? Color.WHITE : ACCENT_DARK);
                        if (cd2 != null) {
                            cd2.setBounds(0, 0, dp(16), dp(16));
                            x.setCompoundDrawables(cd2, null, null, null);
                            x.setCompoundDrawablePadding(dp(5));
                        }
                    }
                    popView(v);
                    renderBuiltinPlugins(listBox, search.getText().toString(), cat[0], true);
                }
            });
            catBtns.add(b);
        }
        for (int start = 0; start < catBtns.size(); start += 3) {
            LinearLayout crow = row();
            int end = Math.min(start + 3, catBtns.size());
            for (int i = start; i < end; i++) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
                p.setMargins(0, dp(4), i < end - 1 ? dp(8) : 0, dp(4));
                crow.addView(catBtns.get(i), p);
            }
            catsBox.addView(crow);
        }
        card.addView(catsBox, 1);
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                renderBuiltinPlugins(listBox, s.toString(), cat[0], false);
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        renderBuiltinPlugins(listBox, "", "all", false);
        pageBox.addView(card);

        pagePythonPlugins();
    }
    /** 右下角加号：选本地 zip 导入自己的 Python 插件。 */
    void importPluginZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"application/zip", "application/octet-stream"});
        try { startActivityForResult(i, REQ_PLUGIN_IMPORT); }
        catch (Exception e) { toast("打不开文件选择器：" + e.getMessage()); }
    }
    void renderBuiltinPlugins(LinearLayout listBox, String query, String cat,
                              boolean animate) {
        listBox.removeAllViews();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.CHINA);
        int shown = 0;
        for (final String[] p : Core.PLUGINS) {
            if (!"all".equals(cat) && !cat.equals(p[3])) continue;
            if (q.length() > 0 && !(p[1] + p[2]).toLowerCase(Locale.CHINA).contains(q)) continue;
            shown++;
            LinearLayout r = featureRow(p[1], p[2]);
            r.addView(tag("已内置", 1));
            final Switch s = sw(core.pluginOn(p[0]));
            s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    core.setCfgB("plugin_" + p[0], checked);
                    core.log("插件 " + p[1] + " " + (checked ? "开启" : "关闭"));
                }
            });
            r.addView(s);
            listBox.addView(r);
        }
        // 计划中的内置功能
        String[][] planned = {
                {"知识库问答", "导入文件后按资料回答", "ai"},
                {"联网搜索", "查最新信息并附来源（需搜索 API）", "ai"},
                {"禁言踢人", "管理员指令禁言、踢人、解禁", "group"},
                {"群公告", "定时公告、入群公告和活动提醒", "group"},
                {"文件总结", "总结文件、长文和聊天记录", "tool"},
                {"RSS 订阅", "订阅博客、公告和更新推送", "automation"}};
        for (String[] p : planned) {
            if (!"all".equals(cat) && !cat.equals(p[2])) continue;
            if (q.length() > 0 && !(p[0] + p[1]).toLowerCase(Locale.CHINA).contains(q)) continue;
            shown++;
            listBox.addView(planRow(p[0], p[1]));
        }
        if (shown == 0) listBox.addView(emptyState("没找到这个插件，换个关键词或分类试试"));
        listBox.addView(tv("共 " + shown + " 个功能 · 已启用内置 " + core.pluginCount() + " 个",
                12, MUTED, false), 0);
        if (animate) staggerChildren(listBox, 10, 20, 24, 10, 230);
    }

    // ---------- pip 库（纯 Python 第三方库） ----------
    void extPip() {
        LinearLayout card = card();
        card.addView(tv("pip 库", 17, INK, true));
        card.addView(tv("给 Python 插件装第三方库，只能装纯 Python 的（如 requests、"
                + "beautifulsoup4）。带编译的库如 numpy、Pillow 在安卓上没有兼容包，装不了。",
                13, MUTED, false));
        card.addView(label("包名（多个用空格分开，可带版本如 requests==2.32.0）"));
        final EditText pkgInput = input("例如 requests", "", false);
        card.addView(pkgInput);
        card.addView(label("镜像源"));
        final String[] mirrors = {
                "https://pypi.tuna.tsinghua.edu.cn/simple",
                "https://pypi.org/simple",
                "https://mirrors.aliyun.com/pypi/simple/"};
        final String[] mirrorNames = {"清华镜像（默认）", "PyPI 官方", "阿里云镜像"};
        final String curMirror = core.pluginManager.pipIndexUrl();
        final TextView mirrorText = tv("当前：" + curMirror, 12, MUTED, false);
        card.addView(mirrorText);
        LinearLayout mrow = row();
        final Button[] mirrorBtns = new Button[mirrors.length];
        for (int i = 0; i < mirrors.length; i++) {
            final String url = mirrors[i];
            final Button mb = btn(mirrorNames[i], url.equals(curMirror));
            mirrorBtns[i] = mb;
            mb.setTextSize(12 * fontScale);
            mb.setMinWidth(0);
            mb.setMinHeight(dp(48));
            mb.setPadding(dp(6), dp(8), dp(6), dp(8));
            mb.setGravity(Gravity.CENTER);
            mb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.setCfg("pipIndexUrl", url);
                    mirrorText.setText(tr("当前：") + url);
                    for (int j = 0; j < mirrorBtns.length; j++)
                        styleBtn(mirrorBtns[j], mirrors[j].equals(url));
                    toast("镜像源已切换");
                }
            });
            // 三个镜像源按钮等宽平分，不横向溢出切成竖条（0.1.5）
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, -2, 1);
            mp.setMargins(0, dp(6), i < mirrors.length - 1 ? dp(8) : 0, dp(6));
            mrow.addView(mb, mp);
        }
        card.addView(mrow);
        card.addView(label("自定义镜像源地址（留空不用）"));
        final EditText customMirror = input("https://…/simple", "", false);
        card.addView(customMirror);
        final TextView pipLog = tv("", 12, MUTED, false);
        pipLog.setTextIsSelectable(true);
        final Button installBtn = btn("安装", true);
        installBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String text = pkgInput.getText().toString().trim();
                if (text.length() == 0) { toast("先填包名"); return; }
                final java.util.List<String> specs =
                        new ArrayList<String>(java.util.Arrays.asList(text.split("\\s+")));
                String custom = customMirror.getText().toString().trim();
                final String index = custom.length() > 0 ? custom
                        : core.pluginManager.pipIndexUrl();
                dlg().setTitle("确认安装？")
                        .setMessage("将从 " + index + " 下载安装：" + text
                                + "\n\n装库等于在本机运行第三方代码，只装你信任的包。"
                                + "带编译的库如 numpy 装不了。")
                        .setPositiveButton("确认安装", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                installBtn.setEnabled(false);
                                pipLog.setText(tr("正在安装 " + text + " …\n"));
                                new Thread(new Runnable() { public void run() {
                                    try {
                                        core.pluginManager.pipInstall(specs, index,
                                            new PluginManager.PipLog() {
                                                public void line(final String s) {
                                                    handler.post(new Runnable() {
                                                        public void run() {
                                                            pipLog.append(s + "\n");
                                                        }
                                                    });
                                                }
                                            });
                                        handler.post(new Runnable() { public void run() {
                                            pipLog.append("安装完成，插件可直接 import。\n");
                                            toast("pip 安装完成");
                                            showTab(4);
                                        }});
                                    } catch (final Exception e) {
                                        handler.post(new Runnable() { public void run() {
                                            pipLog.append("失败：" + e.getMessage() + "\n");
                                            toast("pip 安装失败：" + e.getMessage());
                                            installBtn.setEnabled(true);
                                        }});
                                    }
                                }}).start();
                            }
                        })
                        .setNegativeButton("取消", null).show();
            }
        });
        card.addView(installBtn);
        card.addView(pipLog);
        pageBox.addView(card);

        section("已装的库");
        LinearLayout listCard = card();
        java.util.List<String[]> libs = core.pluginManager.pipList();
        if (libs.isEmpty()) {
            listCard.addView(emptyState("还没装过库。上面填包名安装，或插件声明 dependencies 后自动装。"));
        } else {
            for (final String[] lib : libs) {
                LinearLayout r = featureRow(lib[0], "版本 " + lib[1]);
                if (!"pip".equalsIgnoreCase(lib[0])) {
                    Button un = btn("卸载", false);
                    un.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            dlg().setTitle("卸载 " + lib[0] + "？")
                                    .setMessage("依赖它的插件可能用不了。")
                                    .setPositiveButton("卸载",
                                            new DialogInterface.OnClickListener() {
                                                public void onClick(DialogInterface d, int w) {
                                                    try {
                                                        core.pluginManager.pipUninstall(lib[0]);
                                                        toast("已卸载 " + lib[0]);
                                                        showTab(4);
                                                    } catch (Exception e) {
                                                        toast("卸载失败：" + e.getMessage());
                                                    }
                                                }
                                            })
                                    .setNegativeButton("取消", null).show();
                        }
                    });
                    r.addView(un);
                } else {
                    r.addView(tag("本体", 3));
                }
                listCard.addView(r);
            }
        }
        pageBox.addView(listCard);
    }

    void extSkills() {
        LinearLayout card = card();
        card.addView(tv("Skills 是给 AI 的做事说明：开关会真实写进 AI 提示词，影响回复方式。"
                + "从 GitHub 安装 Skill 还没接入（计划）。", 12, MUTED, false));
        card.addView(toggleRow("查资料先声明边界",
                "Skill：需要事实时先说明无法实时联网的部分，不编造来源", "skill_search", false));
        card.addView(toggleRow("文件/长文总结",
                "Skill：用户发长文时先给三行摘要，再展开", "skill_summary", false));
        card.addView(toggleRow("群聊助手",
                "Skill：群聊里提取待办和重要通知，回复简洁", "skill_group", false));
        card.addView(label("自定义 Skill 说明（会写进 AI 提示词）"));
        final EditText custom = input("例如：回答先给结论，再给理由",
                core.cfg("skillCustom", ""), false);
        custom.setMinLines(2);
        custom.setGravity(Gravity.TOP);
        card.addView(custom);
        Button save = btn("保存 Skills", true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("skillCustom", custom.getText().toString().trim());
                toast("已保存，下一次 AI 回复生效");
            }
        });
        card.addView(save);
        card.addView(planRow("GitHub 安装 Skill", "从仓库安装做事流程，安装前看来源"));
        pageBox.addView(card);
        LinearLayout mine = card();
        mine.addView(tv("我的 Skills（测试版）：自己写做事说明，启用后写进 AI 提示词。"
                + "发 /技能 可查看。", 12, MUTED, false));
        final java.util.List<JSONObject> skills = jsonStore("skillsJson");
        for (int i = 0; i < skills.size(); i++) {
            final JSONObject sk = skills.get(i);
            LinearLayout r = featureRow(Core.js(sk, "name", "Skill"),
                    Core.cut(Core.js(sk, "content", ""), 60));
            Switch sww = sw(Core.jb(sk, "enabled", true));
            sww.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    try { sk.put("enabled", checked); } catch (Exception ignored) {}
                    saveJsonStore("skillsJson", skills);
                }
            });
            r.addView(sww);
            Button del = btn("删", false);
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    skills.remove(sk);
                    saveJsonStore("skillsJson", skills);
                    showTab(4);
                }
            });
            r.addView(del);
            mine.addView(r);
        }
        final EditText skName = input("Skill 名字，例如 写周报", "", false);
        mine.addView(skName);
        final EditText skContent = input("做事说明，例如：先列本周完成，再列下周计划", "", false);
        skContent.setMinLines(2);
        mine.addView(skContent);
        Button addSk = btn("添加 Skill", true);
        addSk.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String n = skName.getText().toString().trim();
                String c = skContent.getText().toString().trim();
                if (n.length() == 0 || c.length() == 0) { toast("名字和说明都要填"); return; }
                try {
                    JSONObject sk = new JSONObject();
                    sk.put("id", "skill" + System.currentTimeMillis());
                    sk.put("name", n); sk.put("content", c); sk.put("enabled", true);
                    skills.add(sk);
                    saveJsonStore("skillsJson", skills);
                } catch (Exception ignored) {}
                toast("已添加，下一次 AI 回复生效");
                showTab(4);
            }
        });
        mine.addView(addSk);
        pageBox.addView(mine);
    }

    void extMcp() {
        LinearLayout card = card();
        LinearLayout r = featureRow("MCP Servers",
                "连接外部工具服务，让 AI 调用搜索、文件、数据库等工具");
        r.addView(tag("计划", 4));
        card.addView(r);
        card.addView(tv("已接通基础版（Streamable HTTP）：保存后发 /mcp 看工具，"
                + "/mcp call 工具名 {参数} 手动调用；打开下面开关后，AI 聊天会"
                + "自动带工具、需要时自己调用。只支持 HTTP 的 MCP 服务，"
                + "本地 stdio 服务接不了。", 12, MUTED, false));
        card.addView(label("服务器名称"));
        final EditText name = input("例如 本地文件工具", core.cfg("mcpName", ""), false);
        card.addView(name);
        card.addView(label("连接地址"));
        final EditText url = input("http://127.0.0.1:8000/mcp", core.cfg("mcpUrl", ""), false);
        card.addView(url);
        card.addView(label("访问令牌（只存本机，不导出备份）"));
        boolean hasToken = core.cfg("mcpToken", "").length() > 0;
        final EditText token = input(hasToken ? "已保存，留空不改" : "可选", "", true);
        card.addView(token);
        final TextView result = tv("", 12, MUTED, false);
        LinearLayout actions = row();
        Button save = btn("保存 MCP 配置", true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("mcpName", name.getText().toString().trim());
                core.setCfg("mcpUrl", url.getText().toString().trim());
                String t = token.getText().toString().trim();
                if (t.length() > 0) core.setCfg("mcpToken", t);
                toast("已保存，发 /mcp 看工具列表");
            }
        });
        Button test = btn("测试地址连通", false);
        test.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String u = url.getText().toString().trim();
                if (u.length() == 0) { toast("先填连接地址"); return; }
                result.setText(tr("测试中…"));
                new Thread(new Runnable() {
                    public void run() {
                        String msg;
                        try {
                            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                                    new java.net.URL(u).openConnection();
                            c.setConnectTimeout(6000);
                            c.setReadTimeout(6000);
                            int code = c.getResponseCode();
                            msg = "地址可达，HTTP " + code + "。保存后发 /mcp 验证工具列表。";
                        } catch (Exception e) {
                            msg = "连不上：" + e.getMessage();
                        }
                        final String fmsg = msg;
                        handler.post(new Runnable() {
                            public void run() { result.setText(tr(fmsg)); }
                        });
                    }
                }).start();
            }
        });
        actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(spacer(8));
        actions.addView(test, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(actions);
        card.addView(result);
        card.addView(toggleRow("AI 聊天自动用 MCP 工具",
                "开后对话模型会看到工具列表，需要时自动调用（模型要支持 tool calling）",
                "mcpAiTools", false));
        card.addView(tv("MCP 工具可能读写文件或访问网络，只连你信任的服务。"
                + "AI 自动调用没有逐次确认，危险工具慎开。", 12, pal.warn, false));
        pageBox.addView(card);
    }

    void extCommands() {
        LinearLayout card = card();
        card.addView(tv("指令开关与所属插件一致，关掉插件对应指令就不响应。", 12, MUTED, false));
        for (final String[] c : Core.COMMANDS) {
            LinearLayout r = featureRow(c[0], c[1]);
            final Switch s = sw(core.pluginOn(c[2]));
            s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    core.setCfgB("plugin_" + c[2], checked);
                    toast((checked ? "已启用 " : "已停用 ") + c[0] + "（所属插件）");
                }
            });
            r.addView(s);
            card.addView(r);
        }
        pageBox.addView(card);
        section("AI 工具与处理器");
        LinearLayout tools = card();
        tools.addView(toggleRow("AI 可用 Skills 提示", "在 Skills 页配置，真实影响提示词",
                "toolSkills", true));
        tools.addView(planRow("AI 联网工具", "控制 AI 能否联网搜索（需搜索 API）"));
        tools.addView(planRow("AI 读文件工具", "控制 AI 能否读本机文件"));
        tools.addView(planRow("消息处理器链", "入站过滤、关键词、敏感词、防刷屏已在策略层生效；自定义处理器计划中"));
        tools.addView(planRow("子智能体", "把复杂任务分给不同角色处理，再汇总结果"));
        tools.addView(planRow("Agent 沙箱 / 电脑操作", "隔离执行代码或操作外部设备，风险高，默认关闭"));
        pageBox.addView(tools);
    }

    void extTasks() {
        LinearLayout card = card();
        JSONArray tasks = core.tasks();
        if (tasks.length() == 0)
            card.addView(emptyState("还没有定时任务。创建后到点会发到所选平台"
                    + "（官方 Bot 只能本机通知）"));
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject o = tasks.optJSONObject(i);
            if (o == null) continue;
            if (taskQuery.length() > 0
                    && !o.optString("content").contains(taskQuery)) continue;
            final String id = o.optString("id");
            boolean done = o.optBoolean("done", false);
            String desc = fmt.format(new Date(o.optLong("at", 0)))
                    + " · " + platformLabel(o.optString("platform", "local"))
                    + ("daily".equals(o.optString("repeat")) ? " · 每天重复" : " · 一次性")
                    + (done ? " · 已执行" : "");
            LinearLayout r = featureRow(o.optString("content"), desc);
            if (!done) {
                final Switch s = sw(o.optBoolean("enabled", true));
                s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        core.setTaskEnabled(id, checked);
                    }
                });
                r.addView(s);
            } else {
                r.addView(tag("已执行", 3));
            }
            card.addView(r);
            LinearLayout actions = row();
            Button runNow = btn("立即执行", false);
            runNow.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    new Thread(new Runnable() {
                        public void run() { core.executeTaskNow(id); }
                    }).start();
                    toast("已执行");
                }
            });
            Button del = dangerBtn("删除");
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.deleteTask(id);
                    toast("已删除");
                    showTab(10);
                }
            });
            actions.addView(runNow, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(spacer(8));
            actions.addView(del, new LinearLayout.LayoutParams(0, -2, 1));
            card.addView(actions);
        }
        pageBox.addView(card);

        section("新建定时任务");
        LinearLayout create = card();
        create.addView(label("任务内容"));
        final EditText content = input("例如 明天早上提醒我带充电器", "", false);
        create.addView(content);
        create.addView(label("执行时间（yyyy-MM-dd HH:mm）"));
        String defaultTime = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                .format(new Date(System.currentTimeMillis() + 3600000));
        final EditText time = input(defaultTime, defaultTime, false);
        create.addView(time);
        create.addView(label("发送到（点按钮切换）"));
        final String[] platform = {"local"};
        final String[] type = {"private"};
        final Button platformBtn = btn("本机通知", false);
        platformBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ("local".equals(platform[0])) { platform[0] = "wechat"; platformBtn.setText(tr("微信 ClawBot（填微信用户ID）")); }
                else if ("wechat".equals(platform[0])) { platform[0] = "qq"; type[0] = "private"; platformBtn.setText(tr("QQ 个人号私聊（填QQ号）")); }
                else if ("qq".equals(platform[0]) && "private".equals(type[0])) { type[0] = "group"; platformBtn.setText(tr("QQ 个人号群聊（填群号）")); }
                else if ("qq".equals(platform[0])) { platform[0] = "qqofficial"; platformBtn.setText(tr("QQ 官方 Bot（只能本机通知）")); }
                else { platform[0] = "local"; type[0] = "private"; platformBtn.setText(tr("本机通知")); }
            }
        });
        create.addView(platformBtn);
        create.addView(label("目标 ID（本机通知可留空）"));
        final EditText target = input("QQ号 / 群号 / 微信用户ID", "", false);
        create.addView(target);
        final boolean[] daily = {false};
        LinearLayout repeatRow = featureRow("每天重复", "关=只执行一次");
        final Switch repeatSw = sw(false);
        repeatSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) { daily[0] = checked; }
        });
        repeatRow.addView(repeatSw);
        create.addView(repeatRow);
        Button createBtn = btn("创建定时任务", true);
        createBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String text = content.getText().toString().trim();
                if (text.length() == 0) { toast("先填任务内容"); return; }
                long at;
                try {
                    at = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                            .parse(time.getText().toString().trim()).getTime();
                } catch (Exception e) {
                    toast("时间格式不对，要 yyyy-MM-dd HH:mm");
                    return;
                }
                if (at <= System.currentTimeMillis() && !daily[0]) {
                    toast("时间已经过了，改个将来的时间");
                    return;
                }
                core.addTask(at, daily[0] ? "daily" : "none", text,
                        platform[0], type[0], target.getText().toString().trim());
                toast("已创建定时任务");
                showTab(10);
            }
        });
        create.addView(createBtn);
        create.addView(tv("主动消息受平台规则限制，不要高频群发。"
                + "服务关闭时任务不会执行，启动后过期的任务会补执行一次。", 12, MUTED, false));
        pageBox.addView(create);
    }

    // ---------- 插件市场（双切换：SkyBOT / AstrBot） ----------
    /** 当前市场来源，切换状态记住（存配置 marketSource）。 */
    String marketSource() {
        return "astrbot".equals(core.cfg("marketSource", "skybot"))
                ? "astrbot" : "skybot";
    }
    void pageGithubMarket() {
        core.pluginManager.loadAll();
        final boolean astrbot = "astrbot".equals(marketSource());
        section("插件市场");
        LinearLayout card = card();
        // 双切换：SkyBOT 市场 / AstrBot 市场
        LinearLayout seg = row();
        Button segSky = btn("SkyBOT 市场", !astrbot);
        if (astrbot) segSky.setBackground(cardBg());
        Button segAstr = btn("AstrBot 市场", astrbot);
        if (!astrbot) segAstr.setBackground(cardBg());
        segSky.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("marketSource", "skybot"); showTab(4);
            }
        });
        segAstr.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("marketSource", "astrbot"); showTab(4);
            }
        });
        segSky.setMinHeight(dp(48));
        segAstr.setMinHeight(dp(48));
        seg.addView(segSky, new LinearLayout.LayoutParams(0, -2, 1));
        seg.addView(spacer(8));
        seg.addView(segAstr, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(seg);
        animateSegmentSelection("marketSource", astrbot ? 1 : 0,
                segSky, segAstr);
        card.addView(tv(astrbot
                ? "AstrBot 官方插件市场（索引 cloud.astrbot.app）：列表显示"
                    + "名称、作者、简介和星标，点安装走 AstrBot 插件导入"
                    + "（优先下市场给的 zip，没有就下仓库源码），走兼容层运行。"
                    + "插件等于在本机运行代码，只装信任来源。"
                : "SkyBOT 市场：列表来自 GitHub 公开搜索 topic:skybot-plugin "
                    + "的仓库，不用登录。仓库名 skybot-plugin-xxxx 并加 "
                    + "Topic：skybot-plugin，就会出现在这里；点安装走该仓库 "
                    + "Release 里的 skybot-plugin-*.zip 资产。",
                12, MUTED, false));
        TextView marketDesc = (TextView) card.getChildAt(card.getChildCount() - 1);
        marketDesc.setMaxLines(3);
        marketDesc.setEllipsize(TextUtils.TruncateAt.END);
        marketDesc.setPadding(0, dp(8), 0, dp(4));
        if (astrbot) {
            card.addView(label("AstrBot 市场索引 URL（留空用官方源）"));
            final EditText idx = input(
                    "https://cloud.astrbot.app/api/v1/market/plugins.json",
                    core.cfg("astrbotMarketUrl", ""), false);
            card.addView(idx);
            Button saveIdx = btn("保存索引并刷新", false);
            saveIdx.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.setCfg("astrbotMarketUrl", idx.getText().toString().trim());
                    core.pluginManager.astrbotMarketLoaded = false;
                    core.pluginManager.astrbotMarketError = "";
                    fetchMarketUi(true);
                }
            });
            card.addView(saveIdx);
        }
        final PluginManager pm = core.pluginManager;
        final boolean loading = astrbot ? pm.astrbotMarketLoading
                : pm.githubMarketLoading;
        final String error = astrbot ? pm.astrbotMarketError
                : pm.githubMarketError;
        final boolean loaded = astrbot ? pm.astrbotMarketLoaded
                : pm.githubMarketLoaded;
        final List<PluginManager.GithubPlugin> all = new ArrayList<PluginManager.GithubPlugin>(
                astrbot ? pm.astrbotMarket : pm.githubMarket);
        // 搜索（AstrBot 市场条目多，先显示前 60 个，可搜索缩小范围）
        LinearLayout searchRow = row();
        searchRow.setPadding(0, dp(6), 0, 0);
        final EditText search = input("搜索插件名 / 作者 / 简介",
                marketSearchText, false);
        LinearLayout.LayoutParams searchLp =
                new LinearLayout.LayoutParams(0, dp(52), 1);
        searchLp.setMargins(0, 0, 0, 0);
        search.setLayoutParams(searchLp);
        searchRow.addView(search);
        searchRow.addView(spacer(8));
        Button doSearch = btnIcon("搜索", "ic_book_search", false);
        doSearch.setMinHeight(dp(52));
        LinearLayout.LayoutParams doSearchLp =
                new LinearLayout.LayoutParams(-2, dp(52));
        doSearchLp.setMargins(0, 0, 0, 0);
        doSearch.setLayoutParams(doSearchLp);
        doSearch.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                marketSearchText = search.getText().toString().trim();
                showTab(4);
            }
        });
        searchRow.addView(doSearch);
        card.addView(searchRow);
        Button refresh = btnIcon(loading ? "正在获取市场…" : "刷新市场",
                "ic_restart", false);
        refresh.setEnabled(!loading);
        if (loading) refresh.setAlpha(0.45f);
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { fetchMarketUi(true); }
        });
        card.addView(refresh);
        String q = marketSearchText.toLowerCase();
        List<PluginManager.GithubPlugin> shown =
                new ArrayList<PluginManager.GithubPlugin>();
        for (PluginManager.GithubPlugin g : all) {
            if (q.length() == 0
                    || (g.name + " " + g.displayName + " " + g.owner + " "
                            + g.description).toLowerCase().contains(q))
                shown.add(g);
        }
        if (loading) {
            card.addView(loadingPlaceholder(astrbot
                    ? "正在从 AstrBot 官方市场获取插件列表…"
                    : "正在从 GitHub 获取插件列表…"));
        } else if (error.length() > 0) {
            card.addView(tv(error, 13, pal.danger, false));
            Button retry = btn("重试", true);
            retry.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { fetchMarketUi(true); }
            });
            card.addView(retry);
        } else if (loaded && all.isEmpty()) {
            card.addView(emptyState(astrbot
                    ? "AstrBot 市场暂时没有插件条目，点刷新重试"
                    : "市场里还没有插件。把仓库命名为 skybot-plugin-xxxx "
                            + "并加上 Topic：skybot-plugin，发布 Release 后"
                            + "就会出现在这里"));
        } else if (loaded) {
            card.addView(tv("共 " + shown.size() + " 个"
                    + (shown.size() > 60 ? "，先显示前 60 个，可搜索缩小范围。" : "。"),
                    12, MUTED, false));
            if (shown.isEmpty())
                card.addView(tv("没搜到匹配的插件，换个关键词试试。",
                        13, MUTED, false));
        }
        int limit = Math.min(60, shown.size());
        for (int i = 0; i < limit; i++) {
            final PluginManager.GithubPlugin g = shown.get(i);
            // 单列清爽卡片：左固定图标，右标题/小字/两行简介，下整宽安装按钮
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable itemBg = round(INPUT_BG, 16);
            itemBg.setStroke(dp(1), LINE);
            item.setBackground(itemBg);
            item.setPadding(dp(14), dp(14), dp(14), dp(12));
            LinearLayout.LayoutParams itemLp =
                    new LinearLayout.LayoutParams(-1, -2);
            itemLp.setMargins(0, dp(10), 0, 0);
            item.setLayoutParams(itemLp);

            LinearLayout head = row();
            head.setGravity(Gravity.TOP);
            String display = g.displayName.length() > 0
                    ? g.displayName : g.name;
            FrameLayout icon = pluginIconView(display, g.imageUrls, 56);
            LinearLayout.LayoutParams iconLp =
                    new LinearLayout.LayoutParams(dp(56), dp(56));
            iconLp.setMargins(0, 0, dp(12), 0);
            head.addView(icon, iconLp);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = tvRaw(display, 16, INK, true);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);
            String updated = g.updatedAt.length() >= 10
                    ? g.updatedAt.substring(0, 10) : g.updatedAt;
            StringBuilder meta = new StringBuilder();
            meta.append(g.owner.length() > 0 ? g.owner : tr("未知作者"));
            if (g.stars > 0) meta.append(" · ").append(tr("星标"))
                    .append(" ").append(g.stars);
            if (g.version.length() > 0)
                meta.append(" · v").append(g.version);
            if (updated.length() > 0)
                meta.append(" · ").append(updated);
            TextView metaView = tv(meta.toString(), 12, MUTED, false);
            metaView.setSingleLine(true);
            metaView.setEllipsize(TextUtils.TruncateAt.END);
            metaView.setPadding(0, dp(3), 0, 0);
            texts.addView(metaView);
            if (g.description.length() > 0) {
                TextView desc = tvRaw(g.description, 13, MUTED, false);
                desc.setMaxLines(2);
                desc.setEllipsize(TextUtils.TruncateAt.END);
                desc.setLineSpacing(dp(2), 1f);
                desc.setPadding(0, dp(6), 0, 0);
                texts.addView(desc);
            }
            head.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            item.addView(head);

            final PluginManager.PluginInfo local =
                    pm.findInstalledForMarket(g);
            final boolean hasUpdate = local != null
                    && g.version.length() > 0
                    && PluginManager.compareVersion(g.version, local.version) > 0;
            LinearLayout btnRow = row();
            LinearLayout.LayoutParams btnRowLp =
                    new LinearLayout.LayoutParams(-1, -2);
            btnRowLp.setMargins(0, dp(12), 0, 0);
            btnRow.setLayoutParams(btnRowLp);
            Button install = btnIcon(hasUpdate ? "更新"
                    : (local != null ? "已安装" : "安装"),
                    "ic_package_down", true);
            install.setMinHeight(dp(48));
            if (local != null && !hasUpdate) {
                install.setEnabled(false);
                install.setAlpha(0.55f);
            }
            install.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final String link = g.downloadUrl.length() > 0
                            ? g.downloadUrl : g.htmlUrl;
                    if (link.length() == 0) {
                        toast("这个插件没给仓库或下载地址"); return;
                    }
                    downloadThenConfirm("下载插件 " + g.name, new StageTask() {
                        public PluginManager.Staged run(
                                PluginManager.Progress progress) throws Exception {
                            return core.pluginManager.stageFromUrl(link, progress);
                        }
                    });
                }
            });
            btnRow.addView(install, new LinearLayout.LayoutParams(0, -2, 1));
            if (local != null) {
                btnRow.addView(spacer(8));
                Button reload = btn("重载", false);
                reload.setMinHeight(dp(48));
                reload.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { reloadPluginUi(local); }
                });
                btnRow.addView(reload, new LinearLayout.LayoutParams(0, -2, 1));
                btnRow.addView(spacer(8));
                Button del = btn("删除", false);
                del.setMinHeight(dp(48));
                del.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { deletePluginDialog(local); }
                });
                btnRow.addView(del, new LinearLayout.LayoutParams(0, -2, 1));
            }
            item.addView(btnRow);
            card.addView(item);
        }
        pageBox.addView(card);
        // 打开时自动获取一次（之后点刷新手动更新，避免每次切页都请求限流）
        if (!loaded && !loading && error.length() == 0) {
            fetchMarketUi(false);
        }
    }
    void fetchMarketUi() { fetchMarketUi(true); }
    void fetchMarketUi(boolean refreshNow) {
        final boolean astrbot = "astrbot".equals(marketSource());
        if (astrbot ? core.pluginManager.astrbotMarketLoading
                : core.pluginManager.githubMarketLoading) return;
        if (astrbot) {
            core.pluginManager.astrbotMarketLoading = true;
            core.pluginManager.astrbotMarketError = "";
        } else {
            core.pluginManager.githubMarketLoading = true;
            core.pluginManager.githubMarketError = "";
        }
        if (refreshNow) refreshCurrentPreservingScroll();
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (astrbot) core.pluginManager.fetchAstrbotMarket();
                    else core.pluginManager.fetchGithubMarket();
                } catch (Exception ignored) {
                    // 错误已存进 marketError，界面显示并可重试
                }
                handler.post(new Runnable() {
                    public void run() { refreshCurrentPreservingScroll(); }
                });
            }
        }).start();
    }
    // 旧名字保留
    void fetchGithubMarketUi() { fetchMarketUi(true); }
    void fetchGithubMarketUi(boolean refreshNow) { fetchMarketUi(refreshNow); }
    void reloadPluginUi(final PluginManager.PluginInfo p) {
        toast(p == null ? "正在重载全部插件…" : "正在重载插件「" + p.name + "」…");
        core.pluginManager.reloadPlugins(new Runnable() {
            public void run() {
                handler.post(new Runnable() {
                    public void run() {
                        toast(core.running ? "插件已重载"
                                : "插件已重新扫描，启动 SkyBOT 后加载");
                        showTab(4);
                    }
                });
            }
        });
    }
    void deletePluginDialog(final PluginManager.PluginInfo p) {
        dlg().setTitle("删除插件？")
            .setMessage("删除「" + p.name + "」。只删插件包会保留配置和数据，"
                    + "重装后还能恢复；连配置数据一起删则不可恢复。")
            .setPositiveButton("只删插件包", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    core.pluginManager.delete(p, false);
                    toast("已删除插件包，配置和数据保留");
                    showTab(4);
                }
            })
            .setNeutralButton("连配置数据一起删",
                    new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    core.pluginManager.delete(p, true);
                    toast("已删除插件及配置数据");
                    showTab(4);
                }
            })
            .setNegativeButton("取消", null).show();
    }
    void pagePythonPlugins() {
        core.pluginManager.loadAll();
        if (pluginTab == 1) pageGithubMarket();
        section("Python 插件与 GitHub 安装");
        LinearLayout card = card();
        card.addView(tv("Python 插件等于在本机运行代码，只安装你信任来源的插件。"
                + "SkyBOT 插件包是含 plugin.json + main.py 的 zip；AstrBot 插件"
                + "是含 metadata.yaml + main.py 的 zip/仓库，走兼容层运行。"
                + "解释器已内置（Python 3.14），不用另外装。点右下角加号可导入"
                + "本地 zip（两种格式都认）。",
                12, pal.danger, false));
        card.addView(tv(core.pluginManager.pythonStatus(), 12, MUTED, false));
        Button example = btn("一键安装示例插件（/hello）", false);
        example.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            final PluginManager.PluginInfo installed =
                                    core.pluginManager.installExample();
                            handler.post(new Runnable() {
                                public void run() {
                                    toast("示例插件已安装，在聊天里发 /hello 试试");
                                    showTab(4);
                                }
                            });
                        } catch (final Exception e) {
                            handler.post(new Runnable() {
                                public void run() {
                                    toast("示例插件安装失败：" + e.getMessage());
                                }
                            });
                        }
                    }
                }).start();
            }
        });
        card.addView(example);
        card.addView(tv("命名规范：仓库名 skybot-plugin-xxxx（全小写连字符，"
                + "如 skybot-plugin-weather）并给仓库加 Topic：skybot-plugin，"
                + "市场靠这个检测；插件包文件名 skybot-plugin-xxxx-版本号.zip"
                + "（如 skybot-plugin-weather-1.0.0.zip）；plugin.json 的 id 写 xxxx"
                + "（小写字母数字连字符，如 weather），name 写中文显示名。"
                + "不符合规范会中文提示，确认后仍可安装，不拦自用插件。",
                12, MUTED, false));
        card.addView(label("GitHub 仓库链接 / Release 下载链接"));
        final EditText ghUrl = input("https://github.com/作者/skybot-plugin-xxxx",
                core.cfg("lastPluginUrl", ""), false);
        card.addView(ghUrl);
        Button ghInstall = btn("从 GitHub 获取并安装", true);
        ghInstall.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String url = ghUrl.getText().toString().trim();
                if (url.length() == 0) { toast("先填 GitHub 链接"); return; }
                core.setCfg("lastPluginUrl", url);
                downloadThenConfirm("下载插件", new StageTask() {
                    public PluginManager.Staged run(
                            PluginManager.Progress progress) throws Exception {
                        return core.pluginManager.stageFromUrl(url, progress);
                    }
                });
            }
        });
        card.addView(ghInstall);
        card.addView(label("导入 AstrBot 插件（填链接下载）"));
        card.addView(tv("也可以填链接导入 AstrBot 插件：填 GitHub 仓库链接"
                + "（没有 Release 安装包会自动下源码包）或 zip 直链。装好后"
                + "基础指令可运行；插件带 pages 面板或 _conf_schema 配置的，"
                + "已安装列表里会出现「打开面板」「插件配置」入口，没带就不显示。",
                12, MUTED, false));
        final EditText astrUrl = input(
                "https://github.com/作者/astrbot_plugin_xxxx 或 zip 直链",
                core.cfg("lastAstrBotPluginUrl", ""), false);
        card.addView(astrUrl);
        Button astrInstall = btn("下载并导入 AstrBot 插件", true);
        astrInstall.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String url = astrUrl.getText().toString().trim();
                if (url.length() == 0) { toast("先填 AstrBot 插件链接"); return; }
                core.setCfg("lastAstrBotPluginUrl", url);
                downloadThenConfirm("下载 AstrBot 插件", new StageTask() {
                    public PluginManager.Staged run(
                            PluginManager.Progress progress) throws Exception {
                        return core.pluginManager.stageFromUrl(url, progress);
                    }
                });
            }
        });
        card.addView(astrInstall);
        card.addView(label("插件市场 index.json 地址"));
        final EditText marketUrl = input("https://…/index.json", core.cfg("marketUrl", ""), false);
        card.addView(marketUrl);
        LinearLayout mr = row();
        Button refreshMarket = btn("刷新市场", false);
        refreshMarket.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String url = marketUrl.getText().toString().trim();
                if (url.length() == 0) { toast("先填市场 index.json 地址"); return; }
                core.setCfg("marketUrl", url);
                toast("正在刷新市场…");
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            core.pluginManager.refreshMarket(url);
                            final int updates = core.pluginManager.updateCount();
                            handler.post(new Runnable() {
                                public void run() {
                                    toast("市场已刷新" + (updates > 0
                                            ? "，有 " + updates + " 个插件可更新" : ""));
                                    showTab(4);
                                }
                            });
                        } catch (final Exception e) {
                            handler.post(new Runnable() {
                                public void run() { toast("刷新市场失败：" + e.getMessage()); }
                            });
                        }
                    }
                }).start();
            }
        });
        Button checkUpdate = btn(t("检查更新", "Check for updates"), false);
        checkUpdate.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (core.pluginManager.market.isEmpty()) { toast("先刷新市场再检查更新"); return; }
                int updates = core.pluginManager.updateCount();
                toast(updates > 0 ? ("有 " + updates + " 个插件可更新，在市场列表点安装") : "已是最新");
            }
        });
        mr.addView(refreshMarket, new LinearLayout.LayoutParams(0, -2, 1));
        mr.addView(spacer(8));
        mr.addView(checkUpdate, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(mr);
        pageBox.addView(card);

        if (!core.pluginManager.market.isEmpty()) {
            section("插件市场");
            LinearLayout mc = card();
            for (final PluginManager.PluginInfo m : core.pluginManager.market) {
                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                GradientDrawable itemBg = round(INPUT_BG, 16);
                itemBg.setStroke(dp(1), LINE);
                item.setBackground(itemBg);
                item.setPadding(dp(14), dp(14), dp(14), dp(12));
                LinearLayout.LayoutParams itemLp =
                        new LinearLayout.LayoutParams(-1, -2);
                itemLp.setMargins(0, dp(10), 0, 0);
                item.setLayoutParams(itemLp);
                PluginManager.PluginInfo local = core.pluginManager.findInstalled(m.id);
                boolean hasUpdate = local != null
                        && PluginManager.compareVersion(m.version, local.version) > 0;
                LinearLayout head = row();
                head.setGravity(Gravity.TOP);
                FrameLayout icon = pluginIconView(m.name, m.imageUrls, 56);
                LinearLayout.LayoutParams iconLp =
                        new LinearLayout.LayoutParams(dp(56), dp(56));
                iconLp.setMargins(0, 0, dp(12), 0);
                head.addView(icon, iconLp);
                LinearLayout texts = new LinearLayout(this);
                texts.setOrientation(LinearLayout.VERTICAL);
                TextView title = tv(m.name + "  v" + m.version
                        + (hasUpdate ? "（可更新）" : local != null ? "（已安装）" : ""),
                        16, INK, true);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(title);
                TextView meta = tv("作者：" + (m.author.length() > 0 ? m.author : "未填写")
                        + " · 权限：" + m.permissionText(), 12, MUTED, false);
                meta.setSingleLine(true);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                meta.setPadding(0, dp(3), 0, 0);
                texts.addView(meta);
                if (m.description.length() > 0) {
                    TextView desc = tvRaw(m.description, 13, MUTED, false);
                    desc.setMaxLines(2);
                    desc.setEllipsize(TextUtils.TruncateAt.END);
                    desc.setPadding(0, dp(6), 0, 0);
                    texts.addView(desc);
                }
                head.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
                item.addView(head);
                if (m.warning != null && m.warning.length() > 0)
                    item.addView(tv("命名提示：" + m.warning, 12, MUTED, false));
                if (m.error.length() > 0) {
                    item.addView(tv("这个条目有问题：" + m.error, 12, pal.danger, false));
                } else {
                    Button install = btn(hasUpdate ? "更新" : (local != null ? "已安装" : "安装"), true);
                    if (local != null && !hasUpdate) {
                        install.setEnabled(false);
                        install.setAlpha(0.55f);
                    }
                    install.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            downloadThenConfirm("下载插件 " + m.name,
                                    new StageTask() {
                                public PluginManager.Staged run(
                                        PluginManager.Progress progress)
                                        throws Exception {
                                    return core.pluginManager
                                            .stageFromMarket(m, progress);
                                }
                            });
                        }
                    });
                    item.addView(install);
                }
                mc.addView(item);
            }
            pageBox.addView(mc);
        }

        section("已安装的 Python 插件");
        LinearLayout ic = card();
        Button checkUpd = btn("检查插件更新", false);
        checkUpd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { checkPluginUpdatesOnStart(true); }
        });
        ic.addView(checkUpd);
        Button reloadAll = btn("重载全部插件", false);
        reloadAll.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { reloadPluginUi(null); }
        });
        ic.addView(reloadAll);
        synchronized (core.pluginManager.installed) {
            if (core.pluginManager.installed.isEmpty())
                ic.addView(emptyState("还没有 Python 插件。点右下角加号导入本地 zip，"
                        + "从 GitHub 或市场安装，或一键装示例插件"));
            for (final PluginManager.PluginInfo p :
                    new ArrayList<PluginManager.PluginInfo>(core.pluginManager.installed)) {
                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                GradientDrawable itemBg = round(INPUT_BG, 16);
                itemBg.setStroke(dp(1), LINE);
                item.setBackground(itemBg);
                item.setPadding(dp(14), dp(14), dp(14), dp(12));
                LinearLayout.LayoutParams itemLp =
                        new LinearLayout.LayoutParams(-1, -2);
                itemLp.setMargins(0, dp(10), 0, 0);
                item.setLayoutParams(itemLp);
                LinearLayout r = row();
                r.setGravity(Gravity.TOP);
                FrameLayout icon = pluginIconView(p.name, p.imageUrls, 52);
                LinearLayout.LayoutParams iconLp =
                        new LinearLayout.LayoutParams(dp(52), dp(52));
                iconLp.setMargins(0, 0, dp(12), 0);
                r.addView(icon, iconLp);
                LinearLayout mid = new LinearLayout(this);
                mid.setOrientation(LinearLayout.VERTICAL);
                TextView pTitle = tv(p.name + "  v" + p.version, 16, INK, true);
                pTitle.setSingleLine(true);
                pTitle.setEllipsize(TextUtils.TruncateAt.END);
                mid.addView(pTitle);
                mid.addView(tv("作者：" + (p.author.length() > 0 ? p.author : "未填写")
                        + " · 权限：" + p.permissionText(), 12, MUTED, false));
                if (p.description.length() > 0) {
                    TextView pDesc = tvRaw(p.description, 13, MUTED, false);
                    pDesc.setMaxLines(2);
                    pDesc.setEllipsize(TextUtils.TruncateAt.END);
                    mid.addView(pDesc);
                }
                if (p.error.length() > 0)
                    mid.addView(tv(p.error, 12, pal.danger, false));
                else
                    mid.addView(tv(p.loaded ? "已加载（Python 3.14）"
                            : "未加载（启动 SkyBOT 后加载）", 12, MUTED, false));
                if ("astrbot".equals(p.format))
                    mid.addView(tv("AstrBot 插件（兼容层运行）"
                            + (p.pages.isEmpty() ? "" : " · 带扩展面板")
                            + (p.hasConfigSchema ? " · 带配置表单" : ""),
                            12, MUTED, false));
                r.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
                final Switch sw = sw(p.enabled);
                sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        core.pluginManager.setEnabled(p, checked);
                        toast(checked ? "插件已启用" : "插件已停用");
                        showTab(4);
                    }
                });
                r.addView(sw);
                item.addView(r);
                // 扩展面板/配置入口：插件带了才显示，没带不显示（照 AstrBot）
                if (p.error.length() == 0
                        && (!p.pages.isEmpty() || p.hasConfigSchema)) {
                    LinearLayout entryRow = row();
                    if (!p.pages.isEmpty()) {
                        Button panel = btn("打开面板", true);
                        panel.setOnClickListener(new View.OnClickListener() {
                            public void onClick(View v) {
                                if (p.pages.size() == 1) {
                                    openPluginPanel(p, p.pages.get(0));
                                } else {
                                    final CharSequence[] names = p.pages
                                        .toArray(new CharSequence[0]);
                                    dlg().setTitle("选择面板")
                                        .setItems(names,
                                            new DialogInterface.OnClickListener() {
                                                public void onClick(
                                                        DialogInterface d, int w) {
                                                    openPluginPanel(p, p.pages.get(w));
                                                }
                                            }).show();
                                }
                            }
                        });
                        entryRow.addView(panel,
                            new LinearLayout.LayoutParams(0, -2, 1));
                    }
                    if (p.hasConfigSchema) {
                        if (!p.pages.isEmpty()) entryRow.addView(spacer(8));
                        Button cfg = btn("插件配置", false);
                        cfg.setOnClickListener(new View.OnClickListener() {
                            public void onClick(View v) { openPluginConfig(p); }
                        });
                        entryRow.addView(cfg,
                            new LinearLayout.LayoutParams(0, -2, 1));
                    }
                    item.addView(entryRow);
                }
                LinearLayout actRow = row();
                final PluginManager.PluginUpdate upd = updateFor(p.id);
                if (upd != null) {
                    Button update = btn("更新到 v" + upd.market.version, true);
                    update.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            java.util.List<PluginManager.PluginUpdate> one =
                                new java.util.ArrayList<PluginManager.PluginUpdate>();
                            one.add(upd);
                            updatePluginsUi(one);
                        }
                    });
                    actRow.addView(update,
                        new LinearLayout.LayoutParams(0, -2, 1));
                    actRow.addView(spacer(8));
                }
                Button reload = btn("重载插件", false);
                reload.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { reloadPluginUi(p); }
                });
                actRow.addView(reload, new LinearLayout.LayoutParams(0, -2, 1));
                actRow.addView(spacer(8));
                Button del = btn("删除插件", false);
                del.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { deletePluginDialog(p); }
                });
                actRow.addView(del, new LinearLayout.LayoutParams(0, -2, 1));
                item.addView(actRow);
                ic.addView(item);
            }
        }
        pageBox.addView(ic);
    }
    // ---------- 插件扩展面板（pages/<页>/index.html，WebView + bridge） ----------
    /** 面板 JS 桥：页面里 SkyBOTBridge.getConfig()/setConfig(json)，
     *  注入脚本另提供 window.skybot.getConfig()/setConfig(obj) 封装。 */
    public class PluginPanelBridge {
        final PluginManager.PluginInfo plugin;
        PluginPanelBridge(PluginManager.PluginInfo p) { plugin = p; }

        @JavascriptInterface
        public String getConfig() {
            return core.pluginManager.getPluginConfig(plugin).toString();
        }

        @JavascriptInterface
        public String setConfig(String json) {
            try {
                JSONObject incoming = new JSONObject(json);
                JSONObject cfg = core.pluginManager.getPluginConfig(plugin);
                java.util.Iterator<String> keys = incoming.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    cfg.put(k, incoming.get(k));
                }
                core.pluginManager.savePluginConfig(plugin, cfg);
                handler.post(new Runnable() {
                    public void run() { toast("插件配置已保存"); }
                });
                return "ok";
            } catch (final Exception e) {
                handler.post(new Runnable() {
                    public void run() {
                        toast("面板保存配置失败：" + e.getMessage());
                    }
                });
                return "error: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String apiCall(String method, String endpoint,
                              String paramsJson, String bodyJson) {
            return core.pluginManager.callPluginWebApi(plugin.id, method,
                    endpoint, paramsJson, bodyJson);
        }

        @JavascriptInterface
        public String getPluginInfo() {
            try {
                JSONObject o = new JSONObject();
                o.put("id", plugin.id);
                o.put("name", plugin.name);
                o.put("version", plugin.version);
                o.put("format", plugin.format);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }
    }

    /** 扩展面板 bridge 脚本：必须在页面自身脚本运行前注入，
     *  否则页面一加载调 window.AstrBotPluginPage.ready 就会因未定义报错。 */
    String pluginBridgeJs(PluginManager.PluginInfo p, String page) {
        String pid = org.json.JSONObject.quote(p.id);
        String pname = org.json.JSONObject.quote(p.name);
        String pg = org.json.JSONObject.quote(page);
        return "(function(){"
            + "if(window.AstrBotPluginPage&&window.AstrBotPluginPage.ready)return;"
            + "var ctx={pluginName:" + pid + ",displayName:" + pname
            + ",pageName:" + pg + ",pageTitle:" + pg
            + ",locale:'zh-CN',i18n:{},isDark:false,themeColors:{},target:'plugin_page',sessionId:null};"
            + "var listeners=[];"
            + "function unwrap(r){var d=r.data;if(d&&d.status==='error')throw new Error(d.message||'请求失败');if(d&&typeof d==='object'&&'data' in d&&d.data!==null)return d.data;return d;}"
            + "function call(m,e,params,body){var r=JSON.parse(SkyBOTBridge.apiCall(m,e,JSON.stringify(params||{}),JSON.stringify(body||{})));if(r.code>=400)throw new Error((r.data&&r.data.message)||('HTTP '+r.code));return unwrap(r);}"
            + "var b={pluginId:" + pid + ",page:" + pg + ","
            + "ready:async function(){listeners.forEach(function(f){try{f(ctx)}catch(e){}});return ctx;},"
            + "getContext:function(){return ctx;},getLocale:function(){return 'zh-CN';},"
            + "getI18n:function(){return{};},t:function(k,f){return f||'';},"
            + "onContext:function(h){listeners.push(h);try{h(ctx)}catch(e){}return function(){listeners=listeners.filter(function(f){return f!==h;});};},"
            + "view:{subscribe:function(){throw new Error('UNSUPPORTED_CAPABILITY');},action:async function(){throw new Error('UNSUPPORTED_CAPABILITY');}},"
            + "chat:{fill:async function(){throw new Error('UNSUPPORTED_CAPABILITY');},send:async function(){throw new Error('UNSUPPORTED_CAPABILITY');}},"
            + "apiGet:async function(e,params){return call('GET',e,params,null);},"
            + "apiPost:async function(e,body){return call('POST',e,null,body);},"
            + "upload:async function(e,file){var buf=await file.arrayBuffer();var bytes=new Uint8Array(buf);var bin='';for(var i=0;i<bytes.length;i+=8192)bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+8192));return call('POST',e,null,{__upload__:btoa(bin),filename:file.name||'',contentType:file.type||''});},"
            + "download:async function(e,params,filename){var d=call('GET',e,params,null);return{filename:filename||(d&&d.filename)||'download'};},"
            + "subscribeSSE:async function(){throw new Error('UNSUPPORTED_CAPABILITY');},"
            + "unsubscribeSSE:async function(){return{ok:true};},"
            + "getConfig:async function(){return JSON.parse(SkyBOTBridge.getConfig());},"
            + "setConfig:async function(c){return SkyBOTBridge.setConfig(JSON.stringify(c));},"
            + "getPluginInfo:async function(){return JSON.parse(SkyBOTBridge.getPluginInfo());}};"
            + "window.skybot=b;window.SkyBotPluginPage=b;window.AstrBotPluginPage=b;window.AstrBotPluginView=b;"
            + "window.dispatchEvent(new Event('skybot-ready'));"
            + "window.dispatchEvent(new Event('astrbot-ready'));})();";
    }

    void openPluginPanel(final PluginManager.PluginInfo p, String page) {
        if (root == null) { toast("界面还没准备好，稍后再打开面板"); return; }
        closePluginPanel();
        File index = new File(p.file, "pages/" + page + "/index.html");
        if (!index.exists()) {
            toast("这个插件没有面板文件 pages/" + page + "/index.html");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG1);
        LinearLayout bar = row();
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(tv(p.name + " · 面板", 16, INK, true));
        titleBox.addView(tv("pages/" + page + "（插件自带页面）", 12, MUTED, false));
        bar.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1));
        final PluginManager.PluginUpdate panelUpd = updateFor(p.id);
        if (panelUpd != null) {
            Button update = btn("更新到 v" + panelUpd.market.version, true);
            update.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    closePluginPanel();
                    java.util.List<PluginManager.PluginUpdate> one =
                        new java.util.ArrayList<PluginManager.PluginUpdate>();
                    one.add(panelUpd);
                    updatePluginsUi(one);
                }
            });
            bar.addView(update);
            bar.addView(spacer(8));
        }
        Button reloadPanel = btn("重载", false);
        reloadPanel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closePluginPanel();
                reloadPluginUi(p);
            }
        });
        bar.addView(reloadPanel);
        bar.addView(spacer(8));
        Button close = btn("关闭", false);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closePluginPanel(); }
        });
        bar.addView(close);
        box.addView(bar);

        final WebView web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        // 面板是用户确认安装的插件自带页面，允许它读自己的本地资源并调 bridge
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        web.setBackgroundColor(BG1);
        web.addJavascriptInterface(new PluginPanelBridge(p), "SkyBOTBridge");
        final String bridgeJs = pluginBridgeJs(p, page);
        web.setWebViewClient(new WebViewClient() {
            public void onPageStarted(WebView view, String url,
                                      android.graphics.Bitmap favicon) {
                // 兜底：HTML 内嵌注入为主，这里再补一次（有守卫，不重复）
                view.evaluateJavascript(bridgeJs, null);
            }
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(bridgeJs, null);
            }
        });
        box.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

        pluginPanelOverlay = new FrameLayout(this);
        pluginPanelOverlay.setBackgroundColor(BG1);
        pluginPanelOverlay.addView(box, new FrameLayout.LayoutParams(-1, -1));
        pluginPanelWeb = web;
        root.addView(pluginPanelOverlay, new FrameLayout.LayoutParams(-1, -1));
        pluginPanelOverlay.setAlpha(0f);
        pluginPanelOverlay.setTranslationY(dp(36));
        pluginPanelOverlay.animate().alpha(1f).translationY(0)
                .setDuration(280).setInterpolator(DECEL).start();
        staggerChildren(bar, 3, 80, 40, 8, 240);
        // bridge 注入 HTML 头部，保证页面脚本执行前
        // window.AstrBotPluginPage.ready 已存在（旧版在 onPageFinished
        // 才注入，页面先跑就报 ready 未定义）
        try {
            java.io.ByteArrayOutputStream bos =
                    new java.io.ByteArrayOutputStream();
            java.io.FileInputStream fis = new java.io.FileInputStream(index);
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            fis.close();
            String html = new String(bos.toByteArray(), "UTF-8");
            String inject = "<script>" + bridgeJs + "</script>";
            java.util.regex.Matcher headM = java.util.regex.Pattern
                    .compile("(?i)<head[^>]*>").matcher(html);
            if (headM.find()) {
                html = html.substring(0, headM.end()) + inject
                        + html.substring(headM.end());
            } else {
                html = inject + html;
            }
            String base = Uri.fromFile(index.getParentFile()).toString() + "/";
            web.loadDataWithBaseURL(base, html, "text/html", "UTF-8", null);
        } catch (Exception e) {
            core.log("面板 bridge 注入失败，退回直接加载：" + e.getMessage());
            web.loadUrl(Uri.fromFile(index).toString());
        }
    }

    void closePluginPanel() {
        final WebView web = pluginPanelWeb;
        final FrameLayout overlay = pluginPanelOverlay;
        pluginPanelWeb = null;
        pluginPanelOverlay = null;
        if (overlay == null) {
            if (web != null) try { web.destroy(); } catch (Exception ignored) {}
            return;
        }
        overlay.animate().cancel();
        overlay.animate().alpha(0f).translationY(dp(36))
                .setDuration(220).setInterpolator(DECEL)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (root != null) root.removeView(overlay);
                        if (web != null)
                            try { web.destroy(); } catch (Exception ignored) {}
                    }
                }).start();
    }

    // ---------- 插件配置表单（_conf_schema.json 原生渲染） ----------
    interface ConfigCollector {
        void collect(JSONObject out) throws Exception;
    }

    void openPluginConfig(final PluginManager.PluginInfo p) {
        final JSONObject schema = core.pluginManager.readConfigSchema(p);
        if (schema == null) {
            toast("这个插件没有 _conf_schema.json 配置表单");
            return;
        }
        final JSONObject current = core.pluginManager.getPluginConfig(p);
        final List<ConfigCollector> collectors = new ArrayList<ConfigCollector>();
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18), dp(6), dp(18), dp(12));
        form.addView(tv("保存后传给插件 config 并重载插件生效。"
                + "字段来自插件的 _conf_schema.json。", 12, MUTED, false));
        renderSchemaFields(form, schema, current, collectors, 0);
        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(form);
        final AlertDialog dialog = dlg()
                .setTitle(p.name + " · 插件配置")
                .setView(scrollView)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            JSONObject out = new JSONObject(current.toString());
                            for (ConfigCollector c : collectors) c.collect(out);
                            core.pluginManager.savePluginConfig(p, out);
                            toast("插件配置已保存，插件已重载");
                            dialog.dismiss();
                        } catch (Exception e) {
                            toast("配置填写有误：" + e.getMessage());
                        }
                    }
                });
    }

    void renderSchemaFields(LinearLayout form, JSONObject schema,
            final JSONObject values, final List<ConfigCollector> collectors,
            int depth) {
        java.util.Iterator<String> keys = schema.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            final JSONObject field = schema.optJSONObject(key);
            if (field == null) continue;
            final String type = field.optString("type", "string");
            String desc = field.optString("description", key);
            if (desc.length() == 0) desc = key;
            form.addView(label(desc + (depth > 0 ? "" : "（" + key + "）")));
            String hint = field.optString("hint", "");
            if (hint.length() > 0) form.addView(tv(hint, 12, MUTED, false));
            final Object cur = values.opt(key);

            JSONArray options = field.optJSONArray("options");
            if (options != null && options.length() > 0
                    && !"object".equals(type) && !"list".equals(type)) {
                final List<String> opts = new ArrayList<String>();
                for (int i = 0; i < options.length(); i++)
                    opts.add(String.valueOf(options.opt(i)));
                final String[] selected = {
                    cur == null ? (opts.isEmpty() ? "" : opts.get(0))
                                : String.valueOf(cur)};
                final Button pick = btn(selected[0], false);
                pick.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        dlg().setTitle("选择")
                            .setItems(opts.toArray(new CharSequence[0]),
                                new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d, int w) {
                                        selected[0] = opts.get(w);
                                        pick.setText(selected[0]);
                                    }
                                }).show();
                    }
                });
                form.addView(pick);
                collectors.add(new ConfigCollector() {
                    public void collect(JSONObject out) throws Exception {
                        if ("int".equals(type))
                            out.put(key, Integer.parseInt(selected[0]));
                        else if ("float".equals(type))
                            out.put(key, Double.parseDouble(selected[0]));
                        else if ("bool".equals(type))
                            out.put(key, Boolean.parseBoolean(selected[0]));
                        else out.put(key, selected[0]);
                    }
                });
            } else if ("bool".equals(type)) {
                LinearLayout r = row();
                r.addView(tv(cur != null && Boolean.parseBoolean(
                        String.valueOf(cur)) ? "已开启" : "已关闭",
                        13, MUTED, false),
                        new LinearLayout.LayoutParams(0, -2, 1));
                final Switch sw = sw(cur != null
                        && Boolean.parseBoolean(String.valueOf(cur)));
                r.addView(sw);
                form.addView(r);
                collectors.add(new ConfigCollector() {
                    public void collect(JSONObject out) throws Exception {
                        out.put(key, sw.isChecked());
                    }
                });
            } else if ("object".equals(type)) {
                JSONObject subSchema = field.optJSONObject("items");
                final JSONObject subValues = values.optJSONObject(key);
                final List<ConfigCollector> subCollectors =
                        new ArrayList<ConfigCollector>();
                LinearLayout sub = new LinearLayout(this);
                sub.setOrientation(LinearLayout.VERTICAL);
                sub.setPadding(dp(14), 0, 0, dp(6));
                sub.setBackground(round(ACCENT_SOFT, 14));
                if (subSchema != null) {
                    renderSchemaFields(sub, subSchema,
                            subValues == null ? new JSONObject() : subValues,
                            subCollectors, depth + 1);
                } else {
                    sub.addView(tv("这个对象没有 items 定义，保存时保留原值",
                            12, MUTED, false));
                }
                form.addView(sub);
                collectors.add(new ConfigCollector() {
                    public void collect(JSONObject out) throws Exception {
                        JSONObject subOut = subValues == null
                                ? new JSONObject()
                                : new JSONObject(subValues.toString());
                        for (ConfigCollector c : subCollectors) c.collect(subOut);
                        out.put(key, subOut);
                    }
                });
            } else if ("list".equals(type)) {
                JSONObject items = field.optJSONObject("items");
                String itemType = items == null ? ""
                        : items.optString("type", "");
                final boolean lineMode = "string".equals(itemType)
                        || "text".equals(itemType) || itemType.length() == 0;
                StringBuilder text = new StringBuilder();
                JSONArray arr = values.optJSONArray(key);
                if (arr != null) {
                    if (lineMode) {
                        for (int i = 0; i < arr.length(); i++) {
                            if (text.length() > 0) text.append("\n");
                            text.append(String.valueOf(arr.opt(i)));
                        }
                    } else {
                        text.append(arr.toString());
                    }
                }
                final EditText edit = input(lineMode
                        ? "每行一项" : "JSON 数组，如 [1, 2, 3]",
                        text.toString(), false);
                edit.setSingleLine(false);
                edit.setMinLines(3);
                form.addView(edit);
                collectors.add(new ConfigCollector() {
                    public void collect(JSONObject out) throws Exception {
                        String t = edit.getText().toString().trim();
                        if (t.startsWith("[")) {
                            out.put(key, new JSONArray(t));
                        } else {
                            JSONArray a = new JSONArray();
                            for (String line : t.split("\n")) {
                                String v = line.trim();
                                if (v.length() > 0) a.put(v);
                            }
                            out.put(key, a);
                        }
                    }
                });
            } else {
                final EditText edit = input(desc,
                        cur == null ? "" : String.valueOf(cur), false);
                if ("text".equals(type)) {
                    edit.setSingleLine(false);
                    edit.setMinLines(3);
                } else if ("int".equals(type)) {
                    edit.setInputType(InputType.TYPE_CLASS_NUMBER
                            | InputType.TYPE_NUMBER_FLAG_SIGNED);
                } else if ("float".equals(type)) {
                    edit.setInputType(InputType.TYPE_CLASS_NUMBER
                            | InputType.TYPE_NUMBER_FLAG_SIGNED
                            | InputType.TYPE_NUMBER_FLAG_DECIMAL);
                }
                form.addView(edit);
                collectors.add(new ConfigCollector() {
                    public void collect(JSONObject out) throws Exception {
                        String t = edit.getText().toString();
                        try {
                            if ("int".equals(type))
                                out.put(key, t.trim().length() == 0 ? 0
                                        : Integer.parseInt(t.trim()));
                            else if ("float".equals(type))
                                out.put(key, t.trim().length() == 0 ? 0d
                                        : Double.parseDouble(t.trim()));
                            else out.put(key, t);
                        } catch (NumberFormatException e) {
                            throw new Exception("「" + key + "」要填数字，"
                                    + "现在填的是：" + t);
                        }
                    }
                });
            }
        }
    }


    // ---------- 插件安装实时进度弹窗 ----------
    interface StageTask {
        PluginManager.Staged run(PluginManager.Progress progress) throws Exception;
    }

    class InstallProgress implements PluginManager.Progress {
        android.app.AlertDialog dialog;
        TextView stageView;
        ProgressBar bar;
        TextView logView;
        ScrollView logScroll;
        int lastPercent = 0;
        volatile boolean cancelled = false;

        public void update(final String stage, final int percent,
                           final String log) {
            if (cancelled) throw new RuntimeException("已取消安装");
            handler.post(new Runnable() {
                public void run() {
                    lastPercent = Math.max(lastPercent, Math.min(100, percent));
                    if (stageView != null)
                        stageView.setText(stage + "  " + lastPercent + "%");
                    if (bar != null) bar.setProgress(lastPercent);
                    if (log != null && logView != null) {
                        logView.append(log + "\n");
                        logScroll.post(new Runnable() {
                            public void run() {
                                logScroll.fullScroll(View.FOCUS_DOWN);
                            }
                        });
                    }
                }
            });
        }

        void finish(String stage) {
            update(stage, 100, null);
            handler.post(new Runnable() {
                public void run() {
                    if (dialog != null) dialog.dismiss();
                }
            });
        }

        void fail(final String message) {
            handler.post(new Runnable() {
                public void run() {
                    if (stageView != null) stageView.setText(
                            message != null && message.contains("已取消")
                                    ? "已取消" : "安装失败");
                    if (logView != null) logView.append(message + "\n");
                }
            });
        }
    }

    InstallProgress showInstallProgress(String title) {
        final InstallProgress ip = new InstallProgress();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        ip.stageView = tv("准备中…  0%", 14, INK, true);
        box.addView(ip.stageView);
        ip.bar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        ip.bar.setMax(100);
        LinearLayout.LayoutParams barLp =
                new LinearLayout.LayoutParams(-1, dp(10));
        barLp.setMargins(0, dp(10), 0, dp(10));
        box.addView(ip.bar, barLp);
        ip.logView = tvRaw("", 12, MUTED, false);
        ip.logScroll = new ScrollView(this);
        ip.logScroll.addView(ip.logView);
        box.addView(ip.logScroll, new LinearLayout.LayoutParams(-1, dp(220)));
        ip.dialog = dlg().setTitle(title).setView(box)
                .setNegativeButton("取消安装",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        ip.cancelled = true;
                        if (ip.stageView != null)
                            ip.stageView.setText("正在取消…");
                        if (ip.logView != null)
                            ip.logView.append("用户取消安装\n");
                        core.log("插件安装已取消（用户点取消按钮）");
                    }
                })
                .setPositiveButton("关闭", null)
                .setCancelable(false).show();
        return ip;
    }

    /** 下载（带实时进度）后弹确认安装。 */
    void downloadThenConfirm(String title, final StageTask task) {
        final InstallProgress ip = showInstallProgress(title);
        new Thread(new Runnable() {
            public void run() {
                try {
                    final PluginManager.Staged staged = task.run(ip);
                    ip.finish("下载完成");
                    handler.post(new Runnable() {
                        public void run() { confirmInstall(staged); }
                    });
                } catch (final Exception e) {
                    ip.fail("下载插件失败：" + e.getMessage());
                }
            }
        }).start();
    }

    void confirmInstall(final PluginManager.Staged staged) {
        PluginManager.PluginInfo p = staged.info;
        String msg = "插件：" + p.name + " v" + p.version + "\n"
                + "类型：" + ("astrbot".equals(p.format)
                        ? "AstrBot 插件（兼容层）" : "SkyBOT 插件") + "\n"
                + "作者：" + (p.author.length() > 0 ? p.author : "未填写") + "\n"
                + "来源：" + staged.source + "\n"
                + "权限：" + p.permissionText() + "\n"
                + (p.pages.isEmpty() ? "" : ("扩展面板：有（" + p.pages + "）\n"))
                + (p.hasConfigSchema ? "配置表单：有（_conf_schema.json）\n" : "")
                + (p.description.length() > 0 ? ("说明：" + p.description + "\n") : "")
                + (staged.warning != null && staged.warning.length() > 0
                        ? ("\n提示：" + staged.warning + "\n") : "")
                + "\nPython 插件等于在本机运行代码，能访问消息和网络。只安装你信任来源的插件。";
        dlg()
                .setTitle("确认安装插件？")
                .setMessage(msg)
                .setPositiveButton("安装", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final InstallProgress ip =
                                showInstallProgress("安装插件");
                        new Thread(new Runnable() {
                            public void run() {
                                try {
                                    final PluginManager.PluginInfo installed =
                                            core.pluginManager.installStaged(staged, ip);
                                    ip.finish("安装完成");
                                    handler.post(new Runnable() {
                                        public void run() {
                                            toast(installed.error.length() > 0
                                                    ? ("已安装但加载失败：" + installed.error)
                                                    : ("插件已安装：" + installed.name));
                                            showTab(4);
                                        }
                                    });
                                } catch (final Exception e) {
                                    ip.fail("安装失败：" + e.getMessage());
                                }
                            }
                        }).start();
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        core.pluginManager.discardStaged(staged);
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    public void onCancel(DialogInterface d) {
                        core.pluginManager.discardStaged(staged);
                    }
                })
                .show();
    }

    // ---------- AI ----------
    void pageAi() {
        // 试聊页：只放试聊和 Token 统计。识图/生图/语音等 AI 能力
        // 统一在「模型提供商」页配置，这里不放计划项。
        // 人设在「人设」、全套设置在「配置文件」，这里不放散落的全局设置。
        pageTryChat();

        section("Token / 费用统计");
        LinearLayout tok = card();
        long in = core.cfgLong("tokenIn", 0), out = core.cfgLong("tokenOut", 0);
        long est = core.cfgLong("tokenEst", 0);
        tok.addView(tv("今日输入 " + fmtTokens(in) + " · 输出 " + fmtTokens(out)
                + " · 合计 " + fmtTokens(in + out) + " Token"
                + (est > 0 ? "（其中估算 " + fmtTokens(est) + "，接口没返回 usage 时按字数估）" : ""),
                13, INK, false));
        double cost = core.tokenTodayCost();
        tok.addView(tv(cost > 0
                ? "估算费用 ¥" + String.format(Locale.CHINA, "%.2f", cost) + "（按所填单价，实际以服务商账单为准）"
                : "填每千 Token 单价后这里估算费用", 12, MUTED, false));
        tok.addView(label("每千 Token 单价（元，可选）"));
        final EditText price = input("例如 0.01", core.cfg("tokenPrice", ""), false);
        price.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        tok.addView(price);
        tok.addView(toggleRow("每日 Token 上限", "超限后暂停 AI 回复", "tokenLimitOn", false));
        tok.addView(label("每日上限（Token）"));
        final EditText limit = input("200000", core.cfg("tokenLimit", "200000"), false);
        limit.setInputType(InputType.TYPE_CLASS_NUMBER);
        tok.addView(limit);
        Button saveTok = btn("保存 Token 设置", false);
        saveTok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("tokenPrice", price.getText().toString().trim());
                core.setCfg("tokenLimit", limit.getText().toString().trim());
                toast("已保存");
                showTab(5);
            }
        });
        tok.addView(saveTok);
        pageBox.addView(tok);

    }

    void pageTryChat() {
        TextView tryTitle = section("聊天试聊");
        anchor("trychat", tryTitle);
        LinearLayout chat = card();
        chat.addView(tv("试聊按选中的配置文件生效（人设、称呼、模型、插件、策略全套），"
                + "不会发到微信或 QQ。", 12, MUTED, false));
        final Button cfgPick = btn("试聊配置文件："
                + core.profileName(core.cfg("activeConfigId", "")) + "（点选切换）", false);
        cfgPick.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                List<JSONObject> cs;
                synchronized (core.configs) { cs = new ArrayList<JSONObject>(core.configs); }
                final String[] picked = {core.cfg("activeConfigId", "")};
                chooseFromList("选择试聊配置文件", cs, new Runnable() {
                    public void run() {
                        core.setCfgCommit("activeConfigId", picked[0]);
                        cfgPick.setText(tr("试聊配置文件：" + core.profileName(picked[0])
                                + "（点选切换）"));
                        toast("试聊已切换到这个配置文件");
                    }
                }, picked);
            }
        });
        chat.addView(cfgPick);
        final TextView chatLog = tv(core.botName() + "：你好，今天想聊什么？", 14, INK, false);
        chatLog.setTextIsSelectable(true);
        chat.addView(chatLog);
        LinearLayout cr = row();
        final EditText chatInput = input("发消息试聊", "", false);
        cr.addView(chatInput, new LinearLayout.LayoutParams(0, -2, 1));
        Button send = btn("发送", true);
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String text = chatInput.getText().toString().trim();
                if (text.length() == 0) return;
                chatInput.setText("");
                chatLog.setText(chatLog.getText() + "\n你：" + text + "\n"
                        + core.botName() + "：思考中…");
                new Thread(new Runnable() {
                    public void run() {
                        final String reply = core.dispatch("local", "private", 0, 0, text);
                        handler.post(new Runnable() {
                            public void run() {
                                String cur = chatLog.getText().toString()
                                        .replace(core.botName() + "：思考中…",
                                                core.botName() + "：" + (reply == null ? "（无回复）" : reply));
                                setTextFade(chatLog, cur);
                                core.addMsg(t("试聊", "Try chat"), text, reply == null ? "" : reply);
                            }
                        });
                    }
                }).start();
            }
        });
        cr.addView(spacer(6));
        cr.addView(send);
        chat.addView(cr);
        pageBox.addView(chat);
    }

    void pagePersonalization() {
        TextView t = section("外观");
        anchor("personalization", t);
        LinearLayout card = card();
        LinearLayout head = row();
        FrameLayout avatarBox = new FrameLayout(this);
        ImageView av = new ImageView(this);
        av.setScaleType(ImageView.ScaleType.CENTER_CROP);
        TextView avText = tv("S", 36, Color.WHITE, true);
        avText.setGravity(Gravity.CENTER);
        avatarBox.addView(av, new FrameLayout.LayoutParams(-1, -1));
        avatarBox.addView(avText, new FrameLayout.LayoutParams(-1, -1));
        applyAvatar(av, avText, 92);
        head.addView(avatarBox, new LinearLayout.LayoutParams(dp(92), dp(92)));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(14), 0, 0, 0);
        mid.addView(tv(core.botName(), 18, INK, true));
        mid.addView(tv("头像和名字保存在本机，首页和通知同步。", 12, MUTED, false));
        LinearLayout abtns = row();
        abtns.setPadding(0, dp(8), 0, 0);
        Button upload = btn("上传头像", true);
        upload.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.setType("image/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try { startActivityForResult(i, REQ_AVATAR); }
                catch (Exception e) { toast("打不开相册：" + e.getMessage()); }
            }
        });
        Button reset = btn("恢复默认", false);
        reset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("avatarMode", "default");
                refreshHeader();
                showTab(tab);
                toast("已恢复默认头像");
            }
        });
        abtns.addView(upload, new LinearLayout.LayoutParams(0, -2, 1));
        abtns.addView(spacer(8));
        abtns.addView(reset, new LinearLayout.LayoutParams(0, -2, 1));
        mid.addView(abtns);
        head.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(head);

        card.addView(toggleRow("圆形裁切头像", "关=圆角方形", "avatarCircle", true));
        card.addView(label("预置头像（点一下切换）"));
        LinearLayout presets = row();
        for (int i = 0; i < AVATAR_PRESETS.length; i++) {
            final int idx = i;
            TextView p = tv(AVATAR_PRESETS[i][0], 18, Color.WHITE, true);
            p.setGravity(Gravity.CENTER);
            p.setBackground(round(presetColor(AVATAR_PRESETS[i][1]), 14));
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(46), dp(46));
            pp.setMargins(0, dp(4), dp(8), dp(4));
            p.setLayoutParams(pp);
            p.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.setCfg("avatarMode", "preset");
                    core.setCfg("avatarPreset", String.valueOf(idx));
                    refreshHeader();
                    showTab(tab);
                }
            });
            presets.addView(p);
        }
        card.addView(presets);

        // 头像历史
        boolean hasHistory = false;
        LinearLayout histRow = row();
        for (int i = 1; i <= 3; i++) {
            final File hf = new File(getFilesDir(), "avatar_hist_" + i + ".png");
            if (!hf.exists()) continue;
            hasHistory = true;
            ImageView hv = new ImageView(this);
            hv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap bmp = BitmapFactory.decodeFile(hf.getAbsolutePath());
            if (bmp != null) hv.setImageBitmap(bmp);
            hv.setBackground(round(ACCENT_SOFT, 14));
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(46), dp(46));
            hp.setMargins(0, dp(4), dp(8), dp(4));
            hv.setLayoutParams(hp);
            hv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Bitmap b = BitmapFactory.decodeFile(hf.getAbsolutePath());
                    if (b != null) { saveAvatarBitmap(b); showTab(tab); }
                }
            });
            histRow.addView(hv);
        }
        if (hasHistory) {
            card.addView(label("头像历史（点一下切回）"));
            card.addView(histRow);
        }

        card.addView(label("机器人名字"));
        LinearLayout nameRow = row();
        final EditText nameInput = input("Sky Bot", core.botName(), false);
        nameRow.addView(nameInput, new LinearLayout.LayoutParams(0, -2, 1));
        Button saveName = btn("保存名字", true);
        saveName.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String name = nameInput.getText().toString().trim();
                if (name.length() == 0) { toast("名字不能为空"); return; }
                if (name.length() > 20) name = name.substring(0, 20);
                core.setCfg("botName", name);
                refreshHeader();
                refreshServiceNotification();
                toast("名字已改为「" + name + "」，标题/人设/试聊/通知已同步");
                showTab(tab);
            }
        });
        nameRow.addView(spacer(6));
        nameRow.addView(saveName);
        card.addView(nameRow);
        LinearLayout chips = row();
        String[] names = {"Sky Bot", "鲸鲸", "小悠"};
        for (final String n : names) {
            Button chip = btn(n, false);
            chip.setTextSize(12 * fontScale);
            chip.setMinHeight(dp(36));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            cp.setMargins(0, 0, dp(6), dp(6));
            chip.setLayoutParams(cp);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { nameInput.setText(n); }
            });
            chips.addView(chip);
        }
        card.addView(chips);
        card.addView(tv("应用内改名不改桌面图标名字（安卓限制）。", 12, pal.noticeText, false));
        pageBox.addView(card);

        LinearLayout look = card();
        look.addView(label("主题色（极光紫）"));
        LinearLayout swatches = row();
        String[][] themes = {{"aurora", "极光紫"}};
        int[] themeColors = {0xFF8B7CFF};
        for (int i = 0; i < themes.length; i++) {
            final String themeKey = themes[i][0];
            FrameLayout swatch = new FrameLayout(this);
            swatch.setBackground(round(themeColors[i], 999));
            if (core.cfg("themeColor", "aurora").equals(themeKey)) {
                ImageView check = iconView("ic_check", 20, Color.WHITE);
                FrameLayout.LayoutParams ckp = new FrameLayout.LayoutParams(dp(20), dp(20));
                ckp.gravity = Gravity.CENTER;
                check.setLayoutParams(ckp);
                swatch.addView(check);
            }
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(42), dp(42));
            sp.setMargins(0, dp(6), dp(10), dp(6));
            swatch.setLayoutParams(sp);
            swatch.setContentDescription(themes[i][1]);
            swatch.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.setCfg("themeColor", themeKey);
                    applyThemeAnimated();
                    toast("主题色已切换");
                }
            });
            swatches.addView(swatch);
        }
        look.addView(swatches);
        look.addView(label("深浅外观（立即生效并保存，重启保留）"));
        look.addView(themeModeRow());
        look.addView(tv("跟随系统时随手机深色模式同步。", 12, MUTED, false));
        look.addView(label("字体大小"));
        LinearLayout fontRow = row();
        String[] fontNames = {"小", "标准", "大"};
        for (int i = 0; i < 3; i++) {
            final int fi = i;
            Button fb = btn(fontNames[i], core.cfgI("fontSize", 1) == i);
            fb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.setCfg("fontSize", String.valueOf(fi));
                    applyThemeAnimated();
                }
            });
            fontRow.addView(fb, new LinearLayout.LayoutParams(0, -2, 1));
            if (i < 2) fontRow.addView(spacer(8));
        }
        look.addView(fontRow);
        look.addView(planRow("上传背景图", "首页背景图自定义"));
        look.addView(planRow("首页卡片排序", "连接状态/待办/系统概览的显示与排序"));
        look.addView(planRow("桌面小组件", "桌面查看连接状态、今日消息和 Token"));
        LinearLayout floatRow = featureRow("悬浮窗小球",
                "头像小球常驻桌面，点开可启动 / 重启 / 关闭和看连接状态");
        Button floatOpen = btn(core.cfgB("floatEnabled", false) ? "已开启" : "去开启", false);
        floatOpen.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(7, "keepalive"); }
        });
        floatRow.addView(floatOpen);
        look.addView(floatRow);
        pageBox.addView(look);
    }

void pageProfiles() {
        TextView t = section("人设库与配置文件");
        anchor("profiles", t);
        LinearLayout card = card();
        card.addView(tv("像 AstrBot 一样分工：人设库管人设本体（名字/系统提示/性格），"
                + "配置文件选人设并带全套运行设置，机器人在机器人页绑定配置文件。"
                + "多个机器人可以共用同一个配置文件，也可以各用各的。", 12, MUTED, false));
        card.addView(kvRow("机器人", core.botOnlineCount() + "/" + core.bots.size() + " 在线"));
        card.addView(kvRow("人设", core.personas.size() + " 个"));
        card.addView(kvRow("配置文件", core.configs.size() + " 个"));
        card.addView(tv("配置文件是最全面的设置集合：人设、称呼、唤醒词、回复长度/风格、"
                + "模型选择、插件开关、回复策略都在里面，API 在模型提供商页设置。点「编辑」进去改。", 12, MUTED, false));
        List<JSONObject> cfgList;
        synchronized (core.configs) { cfgList = new ArrayList<JSONObject>(core.configs); }
        for (final JSONObject config : cfgList) {
            final String cid = Core.js(config, "id", "");
            JSONObject pe = core.personaOfConfig(config);
            int usedBy = 0;
            synchronized (core.bots) {
                for (JSONObject b : core.bots)
                    if (cid.equals(Core.js(b, "configId", ""))) usedBy++;
            }
            boolean isActive = cid.equals(core.cfg("activeConfigId", ""));
            LinearLayout item = featureRow(Core.js(config, "name", "配置文件")
                    + (isActive ? "（试聊使用中）" : ""),
                    "人设「" + (pe == null ? "无" : Core.js(pe, "name", "")) + "」· 模型 "
                            + core.chatModelName(config, false)
                            + " · 被 " + usedBy + " 个机器人绑定");
            Button edit = btn("编辑", true);
            edit.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    expandedConfigs.add(cid);
                    go(3, "platform-configs");
                }
            });
            item.addView(edit);
            card.addView(item);
        }
        LinearLayout btns = row();
        Button b1 = btn("全部机器人", true);
        b1.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(1, "platform-bots"); }
        });
        Button b2 = btn("人设库", false);
        b2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(2, "platform-personas"); }
        });
        Button b3 = btn("配置文件", false);
        b3.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(3, "platform-configs"); }
        });
        btns.addView(b1, new LinearLayout.LayoutParams(0, -2, 1));
        btns.addView(spacer(8));
        btns.addView(b2, new LinearLayout.LayoutParams(0, -2, 1));
        btns.addView(spacer(8));
        btns.addView(b3, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(btns);
        pageBox.addView(card);
    }

    void pagePersonaMemory() {
        TextView t = section("记忆与知识库");
        anchor("persona", t);
        LinearLayout card = card();
        card.addView(tv("人设说明在人设库里改；长期记忆和自动记摘要的开关在每个配置文件里"
                + "（机器人页 → 配置文件 → 回复策略）。这里只看和清理已记住的内容。", 12, MUTED, false));
        List<String[]> memories = core.memoryList();
        if (memories.isEmpty()) {
            card.addView(emptyState("还没有长期记忆。聊天时发「记住：我喜欢喝奶茶」就会记下来"));
        } else {
            for (final String[] m : memories) {
                LinearLayout item = featureRow(m[0], m[1]);
                Button del = btn("清空", false);
                del.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        core.memoryClear(m[2]);
                        toast("已清空这个会话的记忆");
                        showTab(2);
                    }
                });
                item.addView(del);
                card.addView(item);
            }
            Button clearAll = dangerBtn("清空全部长期记忆");
            clearAll.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dlg()
                            .setTitle("清空全部长期记忆？")
                            .setMessage("所有会话记住的事实和摘要都会删掉，不能恢复。")
                            .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    core.memoryClear(null);
                                    toast("已清空");
                                    showTab(2);
                                }
                            })
                            .setNegativeButton("取消", null).show();
                }
            });
            card.addView(clearAll);
        }
        card.addView(planRow("知识库多库", "多个资料库分开管理，会话可同时引用多个库"));
        pageBox.addView(card);
    }

    // ---------- 数据 ----------
    void pageLogsSections() {
        startLivePoll();
        bigTitle("数据与日志");
        tabRow(new String[]{"统计", "对话", "日志", "追踪"}, dataTab,
                new java.util.function.IntConsumer() {
                    public void accept(int idx) { dataTab = idx; showTab(6); }
                });
        if (dataTab == 0) {
        TextView statsTitle = section("统计");
        anchor("stats", statsTitle);
        int activeSessions = core.sessionList().size();
        statPair(statCard(String.valueOf(core.todayMsg.get()), "今日消息", null),
                statCard(fmtTokens(core.tokenTodayTotal()), "今日 Token", null));
        statPair(statCard(String.valueOf(activeSessions), "活跃会话", null),
                statCard(core.running ? "运行中" : "已关闭", "服务状态",
                        core.connectionSummary()));
        LinearLayout trend = card();
        trend.addView(label("消息趋势"));
        int msgTotal;
        synchronized (core.messages) { msgTotal = core.messages.size(); }
        trend.addView(kvRow("平台实例数", core.bots.size() + " 个机器人"));
        trend.addView(kvRow("消息记录总数", msgTotal + " 条（本机保存）"));
        trend.addView(kvRow("今日消息量", core.todayMsg.get() + " 条"));
        trend.addView(kvRow("今日 Token", fmtTokens(core.tokenTodayTotal())));
        trend.addView(tv("暂无按天历史数据，趋势图等积累几天后显示；"
                + "上面的数字都是本机真实统计。", 12, MUTED, false));
        pageBox.addView(trend);
        }
        if (dataTab == 1) {
        TextView sessTitle = section("会话管理");
        anchor("sessions", sessTitle);
        LinearLayout sess = card();
        List<JSONObject> sessions = core.sessionList();
        if (sessions.isEmpty())
            sess.addView(emptyState("还没有会话。QQ / 微信发消息或试聊后会出现在这里"));
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        for (final JSONObject o : sessions) {
            final String key = o.optString("platform") + ":" + o.optString("type")
                    + ":" + o.optString("id");
            String desc = "机器人：" + o.optString("bot", "-") + " · 配置文件："
                    + o.optString("configName", core.profileName(o.optString("profile", "")))
                    + " · " + o.optInt("count", 0) + " 条 · "
                    + fmt.format(new Date(o.optLong("at", 0)))
                    + "\n" + o.optString("last");
            LinearLayout r = featureRow(platformLabel(o.optString("platform"))
                    + ("group".equals(o.optString("type")) ? "群聊 " : "私聊 ")
                    + o.optString("id"), desc);
            Button view = btn("查看", false);
            view.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    infoDialog("会话详情", "会话：" + key
                            + "\n机器人：" + o.optString("bot", "-") + " · 配置文件："
                            + o.optString("configName", core.profileName(o.optString("profile", "")))
                            + "\n消息数：" + o.optInt("count", 0)
                            + "\n最近一条：" + o.optString("last")
                            + "\n长期记忆：\n" + core.memoryText(key));
                }
            });
            Button del = btn("删除", false);
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    core.deleteSession(key);
                    toast("会话已删除（含上下文）");
                    showTab(6);
                }
            });
            r.addView(view);
            r.addView(spacer(6));
            r.addView(del);
            sess.addView(r);
        }
        LinearLayout sessActions = row();
        Button clearCtx = btn("清空全部上下文", false);
        clearCtx.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.clearAllContext();
                toast("上下文已清空（长期记忆保留）");
            }
        });
        Button exportRecords = btn("导出记录", false);
        exportRecords.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { shareText("消息记录", recordsText()); }
        });
        sessActions.addView(clearCtx, new LinearLayout.LayoutParams(0, -2, 1));
        sessActions.addView(spacer(8));
        sessActions.addView(exportRecords, new LinearLayout.LayoutParams(0, -2, 1));
        sess.addView(sessActions);
        pageBox.addView(sess);

        section("消息记录");
        LinearLayout mc = card();
        synchronized (core.messages) {
            if (core.messages.isEmpty())
                mc.addView(emptyState("还没有消息记录，收到第一条消息后会出现在这里"));
            int n = 0;
            for (String[] m : core.messages) {
                if (n++ >= 20) break;
                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, dp(6), 0, dp(6));
                item.addView(tv(m[0], 14, INK, true));
                item.addView(tv(m[1] + "\n回复：" + m[2], 12, MUTED, false));
                mc.addView(item);
            }
        }
        pageBox.addView(mc);

        }
        if (dataTab == 2) {
        section("日志");
        LinearLayout logCard = card();
        liveLogText = logsText(120);
        final TextView logView = tvRaw(liveLogText, 12, pal.logText, false);
        liveLogView = logView;
        startLivePoll();
        logView.setTypeface(Typeface.MONOSPACE);
        liveLogScroll = logScroller(logView);
        logCard.addView(liveLogScroll, new LinearLayout.LayoutParams(-1, dp(420)));
        LinearLayout logActions = row();
        Button shareLogs = btn("分享日志", false);
        shareLogs.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { shareText("日志", logsText(500)); }
        });
        Button exportTrace = btn("导出 Trace", false);
        exportTrace.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { shareText("Trace", tracesText()); }
        });
        Button clearLogs = btn("清空", false);
        clearLogs.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                synchronized (core.logs) { core.logs.clear(); }
                synchronized (core.traces) { core.traces.clear(); }
                showTab(6);
            }
        });
        logActions.addView(shareLogs, new LinearLayout.LayoutParams(0, -2, 1));
        logActions.addView(spacer(8));
        logActions.addView(exportTrace, new LinearLayout.LayoutParams(0, -2, 1));
        logActions.addView(spacer(8));
        logActions.addView(clearLogs, new LinearLayout.LayoutParams(0, -2, 1));
        logCard.addView(logActions);
        pageBox.addView(logCard);

        }
        if (dataTab == 3) {
        section("追踪（每次消息处理）");
        LinearLayout traceCard = card();
        liveTraceText = tracesText();
        TextView traceView = tvRaw(liveTraceText, 12, pal.logText, false);
        liveTraceView = traceView;
        startLivePoll();
        traceView.setTypeface(Typeface.MONOSPACE);
        liveTraceScroll = logScroller(traceView);
        traceCard.addView(liveTraceScroll, new LinearLayout.LayoutParams(-1, dp(420)));
        pageBox.addView(traceCard);

        }
        if (dataTab == 2) {
        TextView diagTitle = section("错误诊断");
        anchor("diagnostics", diagTitle);
        LinearLayout diag = card();
        final TextView diagText = tv("点「开始诊断」检查微信登录态、QQ 个人号连接端口、"
                + "官方 Bot 状态、模型接口和存储。", 13, MUTED, false);
        diagText.setTextIsSelectable(true);
        diag.addView(diagText);
        LinearLayout diagActions = row();
        Button runDiag = btn("开始诊断", true);
        runDiag.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                    try { diagText.setText(core.diagnostics()); }
                    catch (Exception e) {
                        diagText.setText("诊断失败（中文提示：" + e.getClass().getSimpleName()
                                + (e.getMessage() == null ? "" : "：" + e.getMessage())
                                + "）。可到设置-关于导出崩溃日志。");
                    }
                }
        });
        Button exportDiag = btn("导出诊断包", false);
        exportDiag.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String diag;
                    try { diag = core.diagnostics(); }
                    catch (Exception e) { diag = "诊断失败：" + e.getMessage(); }
                    shareText("诊断包", diag + "\n\n日志：\n" + logsText(200));
            }
        });
        diagActions.addView(runDiag, new LinearLayout.LayoutParams(0, -2, 1));
        diagActions.addView(spacer(8));
        diagActions.addView(exportDiag, new LinearLayout.LayoutParams(0, -2, 1));
        diag.addView(diagActions);
        diag.addView(tv("诊断包只含状态和日志，不含密钥、AppSecret 与登录态。", 12, MUTED, false));
        pageBox.addView(diag);
        }
    }


    // ---------- 模型提供商 ----------
    static final String[][] PROVIDER_KINDS = {
            {"chat", "对话"}, {"vision", "识图"}, {"image", "生图"},
            {"stt", "语音转文字"}, {"tts", "文字转语音"}, {"rerank", "重排"}};
    int kindTabIndex(String kind) {
        for (int i = 0; i < PROVIDER_KINDS.length; i++)
            if (PROVIDER_KINDS[i][0].equals(kind)) return i;
        return 0;
    }
    /** 某类提供商列表；旧数据没写 kind 的算对话。 */
    List<JSONObject> providersOfKind(String kind) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        for (JSONObject pr : jsonStore("providersJson")) {
            String k = Core.js(pr, "kind", "chat");
            if (k.length() == 0) k = "chat";
            if (kind.equals(k)) out.add(pr);
        }
        return out;
    }

    /** 官方 API 预置：名称 + 官方接口地址，一键添加后只填密钥和模型。 */
    static final String[][] PROVIDER_PRESETS_CHAT = {
            {"OpenAI", "https://api.openai.com/v1"},
            {"Anthropic Claude", "https://api.anthropic.com/v1"},
            {"Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/"},
            {"DeepSeek", "https://api.deepseek.com/v1"},
            {"通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1"},
            {"Kimi（月之暗面）", "https://api.moonshot.cn/v1"},
            {"智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"},
            {"豆包（火山方舟）", "https://ark.cn-beijing.volces.com/api/v3"},
            {"腾讯混元", "https://api.hunyuan.cloud.tencent.com/v1"},
            {"百度千帆", "https://qianfan.baidubce.com/v2"},
            {"MiniMax", "https://api.minimax.io/v1"},
            {"MiniMax（国内站）", "https://api.minimaxi.com/v1"},
            {"阶跃星辰 StepFun", "https://api.stepfun.com/v1"},
            {"硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1"},
            {"OpenRouter", "https://openrouter.ai/api/v1"},
            {"Groq", "https://api.groq.com/openai/v1"},
            {"xAI Grok", "https://api.x.ai/v1"},
            {"Mistral AI", "https://api.mistral.ai/v1"},
            {"Together AI", "https://api.together.xyz/v1"},
            {"Ollama（本地）", "http://127.0.0.1:11434/v1"},
            {"LM Studio（本地）", "http://127.0.0.1:1234/v1"}};
    static final String[][] PROVIDER_PRESETS_VISION = {
            {"OpenAI", "https://api.openai.com/v1"},
            {"Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/"},
            {"通义千问 VL（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1"},
            {"智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"},
            {"豆包（火山方舟）", "https://ark.cn-beijing.volces.com/api/v3"},
            {"Kimi（月之暗面）", "https://api.moonshot.cn/v1"},
            {"硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1"},
            {"OpenRouter", "https://openrouter.ai/api/v1"}};
    static final String[][] PROVIDER_PRESETS_IMAGE = {
            {"OpenAI", "https://api.openai.com/v1"},
            {"通义万相（阿里云百炼）", "https://dashscope.aliyuncs.com/api/v1"},
            {"豆包（火山方舟）", "https://ark.cn-beijing.volces.com/api/v3"},
            {"智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"},
            {"硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1"},
            {"MiniMax", "https://api.minimax.io/v1"}};
    static final String[][] PROVIDER_PRESETS_STT = {
            {"OpenAI", "https://api.openai.com/v1"},
            {"Groq", "https://api.groq.com/openai/v1"},
            {"硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1"},
            {"通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1"}};
    static final String[][] PROVIDER_PRESETS_TTS = {
            {"OpenAI", "https://api.openai.com/v1"},
            {"MiniMax", "https://api.minimax.io/v1"},
            {"硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1"},
            {"通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1"},
            {"豆包（火山方舟）", "https://ark.cn-beijing.volces.com/api/v3"}};
    static final String[][] PROVIDER_PRESETS_RERANK = {
            {"硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1"},
            {"Jina AI", "https://api.jina.ai/v1"},
            {"Cohere", "https://api.cohere.com/v2"},
            {"通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1"}};
    String[][] providerPresets(String kind) {
        if ("vision".equals(kind)) return PROVIDER_PRESETS_VISION;
        if ("image".equals(kind)) return PROVIDER_PRESETS_IMAGE;
        if ("stt".equals(kind)) return PROVIDER_PRESETS_STT;
        if ("tts".equals(kind)) return PROVIDER_PRESETS_TTS;
        if ("rerank".equals(kind)) return PROVIDER_PRESETS_RERANK;
        return PROVIDER_PRESETS_CHAT;
    }
    void addProvider(String kind, String kindName, String name, String base) {
        List<JSONObject> list = jsonStore("providersJson");
        try {
            JSONObject pr = new JSONObject();
            pr.put("id", "prov" + System.currentTimeMillis());
            pr.put("kind", kind);
            pr.put("name", name);
            pr.put("base", base);
            pr.put("key", "");
            pr.put("model", "");
            list.add(pr);
            saveJsonStore("providersJson", list);
            selectedProviderId = pr.optString("id");
        } catch (Exception ignored) {}
        showTab(8);
        toast("已添加「" + name + "」，填 API 密钥和模型后保存");
    }
    void pageProviders() {
        anchor("providers", pageBox);
        bigTitle("模型提供商");
        pageDesc("对话、识图、生图、语音、重排的模型接口都在这里统一配置，"
                + "配置文件里只选已配好的模型。");
        String[] tabNames = new String[PROVIDER_KINDS.length];
        for (int i = 0; i < PROVIDER_KINDS.length; i++)
            tabNames[i] = PROVIDER_KINDS[i][1];
        tabRow(tabNames, providerTab,
                new java.util.function.IntConsumer() {
                    public void accept(int idx) { providerTab = idx; showTab(8); }
                });
        final String kind = PROVIDER_KINDS[providerTab][0];
        final String kindName = PROVIDER_KINDS[providerTab][1];
        if (!"chat".equals(kind)) {
            LinearLayout note = card();
            note.addView(tv(kindName + "已接通（测试版）：填接口地址、密钥和模型保存，"
                    + "再去配置文件里选它。需要 OpenAI 兼容接口"
                    + "（识图 /chat/completions、生图 /images/generations、"
                    + "语音转文字 /audio/transcriptions、文字转语音 /audio/speech、"
                    + "重排 /rerank），非兼容的官方原生接口会报错。",
                    12, MUTED, false));
            pageBox.addView(note);
        }
        List<JSONObject> provs = providersOfKind(kind);
        Button add = btn("+  新增" + kindName + "提供商（官方预置）", true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String[][] presets = providerPresets(kind);
                String[] items = new String[presets.length + 1];
                for (int i = 0; i < presets.length; i++)
                    items[i] = presets[i][0] + "\n" + presets[i][1];
                items[presets.length] = "自定义\n自己填名称和接口地址";
                dlg().setTitle("选择" + kindName + "提供商（官方地址已填好）")
                        .setItems(items, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                if (w < presets.length)
                                    addProvider(kind, kindName, presets[w][0], presets[w][1]);
                                else
                                    addProvider(kind, kindName,
                                            "新" + kindName + "提供商", "");
                            }
                        }).show();
            }
        });
        pageBox.addView(add);
        if (provs.isEmpty()) {
            LinearLayout c = card();
            c.addView(emptyState("还没有" + kindName + "提供商。点「新增"
                    + kindName + "提供商」，填接口地址和密钥，"
                    + "从官方预置里选一家，填密钥和模型，再去配置文件里选它。"));
            pageBox.addView(c);
            return;
        }
        final JSONObject sel = findIn(provs, selectedProviderId);
        selectedProviderId = Core.js(sel, "id", "");
        Button selector = selectorBtn(Core.js(sel, "name", "提供商"),
                Core.js(sel, "base", ""));
        selector.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final List<JSONObject> list = providersOfKind(kind);
                String[] names = new String[list.size()];
                int checkedProv = -1;
                for (int i = 0; i < list.size(); i++) {
                    JSONObject pr = list.get(i);
                    if (selectedProviderId.equals(Core.js(pr, "id", ""))) checkedProv = i;
                    String model = Core.js(pr, "model", "").trim();
                    String base = Core.js(pr, "base", "").trim();
                    names[i] = Core.js(pr, "name", "提供商") + "\n"
                            + (model.length() > 0 ? model : "还没填模型名")
                            + (base.length() > 0 ? " · " + base : "");
                }
                dlg().setTitle("选择" + kindName + "提供商")
                        .setSingleChoiceItems(names, checkedProv,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                selectedProviderId = Core.js(list.get(w), "id", "");
                                showTab(8);
                            }
                        }).show();
            }
        });
        pageBox.addView(selector);
        LinearLayout card = card();
        card.addView(label("提供商名称"));
        final EditText nameIn = input("例如 OpenAI / DeepSeek",
                Core.js(sel, "name", ""), false);
        card.addView(nameIn);
        card.addView(label("接口地址"));
        final EditText baseIn = input("https://api.openai.com/v1",
                Core.js(sel, "base", ""), false);
        card.addView(baseIn);
        card.addView(label("API 密钥（只存本机，不显示在日志里）"));
        final EditText[] keyHolder = new EditText[1];
        card.addView(passwordRow("sk-…", keyHolder));
        final EditText keyIn = keyHolder[0];
        keyIn.setText(Core.js(sel, "key", ""));
        card.addView(label("模型"));
        final EditText modelIn = input("模型名", Core.js(sel, "model", ""), false);
        card.addView(modelIn);
        Button fetch = btn("获取模型列表", false);
        final LinearLayout modelListBox = new LinearLayout(this);
        modelListBox.setOrientation(LinearLayout.VERTICAL);
        fetch.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String base = baseIn.getText().toString().trim();
                final String key = keyIn.getText().toString().trim();
                toast("正在获取模型列表…");
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            final String r = core.fetchModels(base, key);
                            handler.post(new Runnable() {
                                public void run() {
                                    modelListBox.removeAllViews();
                                    TextView tvv = tv(r, 12, MUTED, false);
                                    tvv.setTextIsSelectable(true);
                                    modelListBox.addView(tvv);
                                }
                            });
                        } catch (final Exception e) {
                            handler.post(new Runnable() {
                                public void run() {
                                    toast("获取模型失败（中文提示：检查地址/密钥/网络）："
                                            + e.getMessage());
                                }
                            });
                        }
                    }
                }).start();
            }
        });
        card.addView(fetch);
        card.addView(modelListBox);
        final String providerIdForSave = selectedProviderId;
        final Runnable providerAutosave = new Runnable() {
            public void run() {
                List<JSONObject> list = jsonStore("providersJson");
                JSONObject target = null;
                for (JSONObject o : list)
                    if (providerIdForSave.equals(Core.js(o, "id", ""))) target = o;
                if (target == null) return;
                try {
                    target.put("kind", kind);
                    target.put("name", nameIn.getText().toString().trim());
                    target.put("base", baseIn.getText().toString().trim());
                    target.put("key", keyIn.getText().toString().trim());
                    target.put("model", modelIn.getText().toString().trim());
                } catch (Exception ignored) {}
                saveJsonStore("providersJson", list);
            }
        };
        watchAutosave(nameIn, providerAutosave);
        watchAutosave(baseIn, providerAutosave);
        watchAutosave(keyIn, providerAutosave);
        watchAutosave(modelIn, providerAutosave);
        Button save = btn("保存提供商", true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                List<JSONObject> list = jsonStore("providersJson");
                JSONObject target = findIn(list, selectedProviderId);
                try {
                    target.put("kind", kind);
                    target.put("name", nameIn.getText().toString().trim());
                    target.put("base", baseIn.getText().toString().trim());
                    target.put("key", keyIn.getText().toString().trim());
                    target.put("model", modelIn.getText().toString().trim());
                } catch (Exception ignored) {}
                saveJsonStore("providersJson", list);
                toast("已保存。去配置文件里选这个提供商生效");
            }
        });
        card.addView(save);
        Button del = dangerBtn("删除这个提供商");
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg().setTitle("删除提供商")
                        .setMessage("删掉后，选了它的配置文件会变成未选择对应模型，"
                                + "需要重新选一个。确定删除？")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                List<JSONObject> list = jsonStore("providersJson");
                                for (int i = list.size() - 1; i >= 0; i--)
                                    if (selectedProviderId.equals(
                                            Core.js(list.get(i), "id", "")))
                                        list.remove(i);
                                saveJsonStore("providersJson", list);
                                selectedProviderId = "";
                                showTab(8);
                            }
                        }).show();
            }
        });
        card.addView(del);
        pageBox.addView(card);
    }

    // ---------- 知识库 ----------
    void pageKnowledge() {
        anchor("knowledge", pageBox);
        bigTitle("知识库");
        pageDesc("把资料文本存成知识库，在配置文件里选用后，内容会注入 AI 提示，"
                + "让机器人照着资料回答。本地文本版，不联网、不上传。");
        Button add = btn("+  创建知识库", true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                List<JSONObject> list = jsonStore("kbJson");
                try {
                    JSONObject kb = new JSONObject();
                    kb.put("id", "kb" + System.currentTimeMillis());
                    kb.put("name", "新知识库");
                    kb.put("content", "");
                    list.add(kb);
                    saveJsonStore("kbJson", list);
                } catch (Exception ignored) {}
                showTab(9);
            }
        });
        pageBox.addView(add);
        List<JSONObject> list = jsonStore("kbJson");
        if (list.isEmpty()) {
            LinearLayout c = card();
            c.addView(emptyState("还没有知识库。点「创建知识库」，把资料粘进去，"
                    + "再去配置文件里选用。"));
            pageBox.addView(c);
            return;
        }
        for (final JSONObject kb : list) {
            LinearLayout card = card();
            card.addView(label("知识库名称"));
            final EditText nameIn = input("名称", Core.js(kb, "name", ""), false);
            card.addView(nameIn);
            card.addView(label("资料内容（注入提示时最多取前 4000 字）"));
            final EditText contentIn = input("把资料文本粘到这里",
                    Core.js(kb, "content", ""), false);
            contentIn.setSingleLine(false);
            contentIn.setMinLines(4);
            card.addView(contentIn);
            final Runnable kbAutosave = new Runnable() {
                public void run() {
                    List<JSONObject> all = jsonStore("kbJson");
                    JSONObject target = null;
                    for (JSONObject o : all)
                        if (Core.js(kb, "id", "").equals(Core.js(o, "id", "")))
                            target = o;
                    if (target == null) return;
                    try {
                        target.put("name", nameIn.getText().toString().trim());
                        target.put("content", contentIn.getText().toString());
                    } catch (Exception ignored) {}
                    saveJsonStore("kbJson", all);
                }
            };
            watchAutosave(nameIn, kbAutosave);
            watchAutosave(contentIn, kbAutosave);
            Button save = btn("保存", true);
            save.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    List<JSONObject> all = jsonStore("kbJson");
                    JSONObject target = findIn(all, Core.js(kb, "id", ""));
                    try {
                        target.put("name", nameIn.getText().toString().trim());
                        target.put("content", contentIn.getText().toString());
                    } catch (Exception ignored) {}
                    saveJsonStore("kbJson", all);
                    toast("已保存知识库");
                }
            });
            card.addView(save);
            Button del = dangerBtn("删除");
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    List<JSONObject> all = jsonStore("kbJson");
                    for (int i = all.size() - 1; i >= 0; i--)
                        if (Core.js(kb, "id", "").equals(Core.js(all.get(i), "id", "")))
                            all.remove(i);
                    saveJsonStore("kbJson", all);
                    showTab(9);
                }
            });
            card.addView(del);
            pageBox.addView(card);
        }
    }

    // ---------- 未来任务 ----------
    void pageFutureTasks() {
        anchor("tasks", pageBox);
        bigTitle("未来任务");
        pageDesc("定时提醒和主动消息都在这里。服务关闭时任务不会执行，"
                + "启动后过期的任务会补执行一次。");
        LinearLayout searchRow = row();
        final EditText search = input("搜索任务…", taskQuery, false);
        Button searchBtn = btn("搜索", false);
        searchBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                taskQuery = search.getText().toString().trim();
                showTab(10);
            }
        });
        searchRow.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        searchRow.addView(spacer(8));
        searchRow.addView(searchBtn);
        pageBox.addView(searchRow);
        extTasks();
    }

    // ---------- 系统设置分段 ----------
    void settingsGeneral() {
        TextView t = section("常规");
        anchor("set-general", t);
        LinearLayout c = card();
        c.addView(label("时区"));
        c.addView(tv("定时任务和统计按这个时区算。", 12, MUTED, false));
        final EditText tz = input("Asia/Shanghai",
                core.cfg("timezone", "Asia/Shanghai"), false);
        c.addView(tz);
        c.addView(kvRow("启动方式", "手动启动（首页点启动，进入应用不自动启动）"));
        c.addView(label("日志级别"));
        final String[] levels = {"全部", "重要", "仅错误"};
        final String[] levelItems = {"全部\n所有日志都记，排查问题最全",
                "重要\n只记重要信息和错误", "仅错误\n只记失败和异常"};
        final Button levelBtn = btn(core.cfg("logLevel", "全部") + "（点选）", false);
        levelBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int checkedLevel = 0;
                for (int i = 0; i < levels.length; i++)
                    if (levels[i].equals(core.cfg("logLevel", "全部"))) checkedLevel = i;
                dlg().setTitle("日志级别").setSingleChoiceItems(levelItems, checkedLevel,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                core.setCfg("logLevel", levels[w]);
                                levelBtn.setText(tr(levels[w] + "（点选）"));
                            }
                        }).show();
            }
        });
        c.addView(levelBtn);
        c.addView(toggleRow("文件日志", "把日志同时写到 App 文件，方便导出排查",
                "fileLog", true));
        LinearLayout cacheRow = featureRow("缓存清理", "清掉临时缓存，不动配置和登录态");
        Button clearCache = btn("清理", false);
        clearCache.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                long freed = deleteRecursive(getCacheDir());
                toast("已清理缓存约 " + Math.max(0, freed / 1024) + " KB");
            }
        });
        cacheRow.addView(clearCache);
        c.addView(cacheRow);
        c.addView(tv("用户改进计划：SkyBOT 不收集、不上传你的使用数据，"
                + "没有这个开关。", 12, MUTED, false));
        Button save = btn("保存常规设置", true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String z = tz.getText().toString().trim();
                core.setCfg("timezone", z.length() > 0 ? z : "Asia/Shanghai");
                toast("已保存");
            }
        });
        c.addView(save);
        pageBox.addView(c);
    }
    long deleteRecursive(java.io.File f) {
        long total = 0;
        if (f == null || !f.exists()) return 0;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) total += deleteRecursive(k);
        total += f.length();
        f.delete();
        return total;
    }
    void settingsNetwork() {
        TextView t = section("网络");
        anchor("set-network", t);
        LinearLayout c = card();
        c.addView(label("HTTP 代理"));
        c.addView(tv("模型和平台请求走这个代理，格式 主机:端口，留空不用。"
                + "保存后重启 SkyBOT 生效。", 12, MUTED, false));
        final EditText proxy = input("例如 127.0.0.1:7890",
                core.cfg("httpProxy", ""), false);
        c.addView(proxy);
        c.addView(label("GitHub 镜像源（插件市场下载用）"));
        final String[] mirrorNames = {"不使用", "自定义"};
        final String[] mirrorItems = {"不使用\n直接连 GitHub 下载",
                "自定义\n用自己填的镜像前缀下载"};
        final Button mirrorBtn = btn(
                core.cfg("githubMirrorMode", "不使用") + "（点选）", false);
        mirrorBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int checkedMirror = "自定义".equals(
                        core.cfg("githubMirrorMode", "不使用")) ? 1 : 0;
                dlg().setTitle("GitHub 镜像源")
                        .setSingleChoiceItems(mirrorItems, checkedMirror,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                core.setCfg("githubMirrorMode", mirrorNames[w]);
                                mirrorBtn.setText(tr(mirrorNames[w] + "（点选）"));
                            }
                        }).show();
            }
        });
        c.addView(mirrorBtn);
        final EditText mirror = input("镜像前缀，例如 https://ghproxy.example/",
                core.cfg("githubMirror", ""), false);
        c.addView(mirror);
        LinearLayout btnRow = row();
        Button save = btn("保存网络设置", true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("httpProxy", proxy.getText().toString().trim());
                core.setCfg("githubMirror", mirror.getText().toString().trim());
                core.applyNetworkSettings();
                toast("已保存，代理重启 SkyBOT 后完全生效");
            }
        });
        Button test = btn("测试连通性", false);
        test.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String m = mirror.getText().toString().trim();
                final String url = ("自定义".equals(core.cfg("githubMirrorMode", "不使用"))
                        && m.length() > 0)
                        ? (m.endsWith("/") ? m : m + "/") + "https://github.com/"
                        : "https://api.github.com/";
                toast("正在测试 " + url + " …");
                new Thread(new Runnable() {
                    public void run() {
                        String result;
                        try {
                            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                                    new java.net.URL(url).openConnection();
                            conn.setConnectTimeout(8000);
                            conn.setReadTimeout(8000);
                            conn.setRequestMethod("HEAD");
                            result = "连通，状态码 " + conn.getResponseCode();
                            conn.disconnect();
                        } catch (Exception e) {
                            result = "连不上（中文提示：检查镜像地址和网络）："
                                    + e.getMessage();
                        }
                        final String r = result;
                        handler.post(new Runnable() {
                            public void run() { toast(r); }
                        });
                    }
                }).start();
            }
        });
        btnRow.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        btnRow.addView(spacer(8));
        btnRow.addView(test, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(btnRow);
        pageBox.addView(c);
    }
    void settingsOpenApi() {
        TextView t = section("OpenAPI");
        anchor("set-openapi", t);
        LinearLayout c = card();
        c.addView(emptyState("OpenAPI 暂未开放（计划中）。以后开放后，这里可以创建"
                + "本地 API Key，让别的程序调用 SkyBOT；现在不会假装能创建。"));
        pageBox.addView(c);
    }
    void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast("打开失败（中文提示：没有能打开链接的应用）");
        }
    }

    void pageData(boolean logsOnly) {
        if (logsOnly) { pageLogsSections(); return; }
        // 系统设置（照 AstrBot 设置页：顶部固定分类条 + 整页分段滚动）
        bigTitle("系统设置");
        anchor("settings", pageBox);
        // 图标对应 AstrBot Settings.vue settingsNavItems：
        // 常规 tune-variant / 外观 palette-outline / 网络 lan-connect /
        // 安全 shield-lock-outline / 维护 tools / OpenAPI api / 关于 information-outline
        final String[][] cats = {
                {"常规", "set-general", "ic_tune"},
                {"外观", "personalization", "ic_palette"},
                {"网络", "set-network", "ic_lan"},
                {"安全", "policy", "ic_shield_lock"},
                {"维护", "backup", "ic_wrench"},
                {"OpenAPI", "set-openapi", "ic_api"},
                {"关于", "about", "ic_info"}};
        LinearLayout catBar = new LinearLayout(this);
        catBar.setOrientation(LinearLayout.VERTICAL);
        catBar.setBackground(cardBg());
        catBar.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout.LayoutParams catBarLp = new LinearLayout.LayoutParams(-1, -2);
        catBarLp.setMargins(0, dp(6), 0, dp(10));
        catBar.setLayoutParams(catBarLp);
        for (int start = 0; start < cats.length; start += 4) {
            LinearLayout crow = row();
            int end = Math.min(start + 4, cats.length);
            for (int i = start; i < end; i++) {
                final String[] c = cats[i];
                Button b = btnIcon(c[0], c[2], false);
                b.setBackgroundColor(0);
                b.setMinWidth(0);
                b.setMinHeight(dp(42));
                b.setTextSize(13 * fontScale);
                b.setPadding(dp(4), dp(6), dp(4), dp(6));
                b.setSingleLine(true);
                b.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { go(7, c[1]); }
                });
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, -2, 1);
                bp.setMargins(0, dp(2), i < end - 1 ? dp(6) : 0, dp(2));
                crow.addView(b, bp);
            }
            catBar.addView(crow);
        }
        pageBox.addView(catBar);
        settingsGeneral();
        pagePersonalization();
        settingsNetwork();

        section("安全");
        TextView policyTitle = label("权限、黑白名单与频率限制");
        anchor("policy", policyTitle);
        LinearLayout policy = card();
        policy.addView(label("管理员名单（QQ号/用户ID，逗号分隔）"));
        final EditText admins = input("例如 123456,789012", core.cfg("adminIds", ""), false);
        policy.addView(admins);
        policy.addView(label("白名单（留空表示不限制；可填用户ID或群号）"));
        final EditText white = input("留空不限制", core.cfg("whitelist", ""), false);
        policy.addView(white);
        policy.addView(label("黑名单（用户ID或群号，逗号分隔）"));
        final EditText black = input("命中直接忽略", core.cfg("blacklist", ""), false);
        policy.addView(black);
        LinearLayout rateRow = row();
        LinearLayout rateLeft = new LinearLayout(this);
        rateLeft.setOrientation(LinearLayout.VERTICAL);
        rateLeft.addView(label("每人每分钟上限（0=不限）"));
        final EditText rateUser = input("0", core.cfg("rateUserPerMin", "0"), false);
        rateUser.setInputType(InputType.TYPE_CLASS_NUMBER);
        rateLeft.addView(rateUser);
        LinearLayout rateRight = new LinearLayout(this);
        rateRight.setOrientation(LinearLayout.VERTICAL);
        rateRight.addView(label("每群每分钟上限（0=不限）"));
        final EditText rateGroup = input("0", core.cfg("rateGroupPerMin", "0"), false);
        rateGroup.setInputType(InputType.TYPE_CLASS_NUMBER);
        rateRight.addView(rateGroup);
        rateRow.addView(rateLeft, new LinearLayout.LayoutParams(0, -2, 1));
        rateRow.addView(spacer(10));
        rateRow.addView(rateRight, new LinearLayout.LayoutParams(0, -2, 1));
        policy.addView(rateRow);
        policy.addView(toggleRow("防重复回复", "多路适配器收到同一消息时只回复一次",
                "dedupeOn", true));
        policy.addView(toggleRow("群聊只在被 @ 时回复",
                "指令和唤醒词不受影响，私聊不受影响", "groupOnlyAt", true));
        policy.addView(toggleRow("群聊全部消息触发 AI", "开启后群里每条消息都回（费 Token）",
                "groupAiAll", false));
        policy.addView(toggleRow("仅管理员触发 AI", "管理员名单为空时不生效", "adminOnlyAi", false));
        Button savePolicy = btn("保存权限设置", true);
        savePolicy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("adminIds", admins.getText().toString().trim());
                core.setCfg("whitelist", white.getText().toString().trim());
                core.setCfg("blacklist", black.getText().toString().trim());
                core.setCfg("rateUserPerMin", rateUser.getText().toString().trim());
                core.setCfg("rateGroupPerMin", rateGroup.getText().toString().trim());
                toast("权限设置已保存，立即生效");
            }
        });
        policy.addView(savePolicy);
        pageBox.addView(policy);

        TextView sysTitle = label("账号与安全");
        anchor("system", sysTitle);
        LinearLayout sys = card();
        sys.addView(toggleRow("安全模式", "危险工具和主动消息需要管理员确认（工具接入后生效）",
                "safeMode", true));
        LinearLayout agreeActions = row();
        agreeActions.setPadding(0, dp(8), 0, 0);
        String[][] agreeBtns = {{"privacy", "隐私协议"}, {"terms", "使用协议"},
                {"mit", "开源协议"}};
        for (int i = 0; i < agreeBtns.length; i++) {
            final String kind = agreeBtns[i][0];
            Button ab = btn(agreeBtns[i][1], false);
            ab.setTextSize(12 * fontScale);
            ab.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showAgreement(kind, null); }
            });
            agreeActions.addView(ab, new LinearLayout.LayoutParams(0, -2, 1));
            if (i < agreeBtns.length - 1) agreeActions.addView(spacer(8));
        }
        sys.addView(agreeActions);
        LinearLayout introRow = featureRow("重新查看介绍",
                "再看一遍首次三页介绍图，看完回到这一页，不清数据");
        Button viewIntro = btn("查看", false);
        viewIntro.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                introReplay = true;
                introReturnTab = tab;
                introPage = 0;
                showIntro();
            }
        });
        introRow.addView(viewIntro);
        sys.addView(introRow);
        Button saveSys = btn("保存", true);
        saveSys.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toast("已保存");
            }
        });
        sys.addView(saveSys);
        pageBox.addView(sys);

        TextView backupTitle = section("维护 · 数据与备份");
        anchor("backup", backupTitle);
        LinearLayout backup = card();
        backup.addView(tv("备份不导出密钥和登录态。", 12, MUTED, false));
        LinearLayout backupActions = row();
        Button exportBackup = btn("导出备份", true);
        exportBackup.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.setType("application/json");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.putExtra(Intent.EXTRA_TITLE, "skybot-backup.json");
                try { startActivityForResult(i, REQ_EXPORT); }
                catch (Exception e) { shareText("备份", core.exportBackup()); }
            }
        });
        Button importBackup = btn("导入备份", false);
        importBackup.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.setType("*/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try { startActivityForResult(i, REQ_IMPORT); }
                catch (Exception e) { toast("打不开文件选择：" + e.getMessage()); }
            }
        });
        backupActions.addView(exportBackup, new LinearLayout.LayoutParams(0, -2, 1));
        backupActions.addView(spacer(8));
        backupActions.addView(importBackup, new LinearLayout.LayoutParams(0, -2, 1));
        backup.addView(backupActions);
        // AstrBot 配置导入 / 导出（与 Windows 版同一映射口径）
        backup.addView(label("AstrBot 配置导入 / 导出"));
        backup.addView(tv("导出为 AstrBot 兼容的 cmd_config.json（配置文件、人格、"
                + "模型提供商、机器人都在里面），可放进 AstrBot 的 data 目录，"
                + "也能导回 SkyBOT。导入支持 AstrBot 的 cmd_config.json、单个"
                + "配置文件（abconf_*.json）和 SkyBOT 导出的文件，同名自动改名不覆盖。",
                12, MUTED, false));
        final CheckBox astrSecrets = new CheckBox(this);
        astrSecrets.setText(tr("包含密钥（模型密钥、机器人令牌）"));
        astrSecrets.setTextSize(13 * fontScale);
        astrSecrets.setTextColor(INK);
        final TextView astrWarn = tv("默认不包含：密钥脱敏为空，导入后重新填写，"
                + "分享给别人也安全。", 12, MUTED, false);
        astrSecrets.setOnCheckedChangeListener(
                new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                astrWarn.setText(checked
                        ? "警告：导出的文件将包含真实密钥和令牌，拿到文件的人"
                                + "就能用你的模型额度和机器人账号。只存到自己"
                                + "可信的地方，不要发给别人、不要上传公开网盘。"
                        : "默认不包含：密钥脱敏为空，导入后重新填写，"
                                + "分享给别人也安全。");
            }
        });
        backup.addView(astrSecrets);
        backup.addView(astrWarn);
        LinearLayout astrActions = row();
        Button exportAstr = btn("导出 AstrBot 配置", true);
        exportAstr.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final boolean include = astrSecrets.isChecked();
                final Runnable go = new Runnable() {
                    public void run() {
                        pendingAstrBotSecrets = include;
                        pendingAstrBotExport =
                                AstrBotIO.exportAstrBot(core, include);
                        dlg().setTitle("导出 AstrBot 配置")
                                .setMessage(include
                                        ? "这份文件包含真实密钥和令牌，保存后"
                                                + "请妥善保管，不要外发。"
                                        : "密钥已脱敏（为空），导入后重新填写。")
                                .setPositiveButton("保存为文件",
                                        new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d, int w) {
                                        Intent i = new Intent(
                                                Intent.ACTION_CREATE_DOCUMENT);
                                        i.setType("application/json");
                                        i.addCategory(Intent.CATEGORY_OPENABLE);
                                        i.putExtra(Intent.EXTRA_TITLE,
                                                "cmd_config.json");
                                        try {
                                            startActivityForResult(i,
                                                    REQ_ASTRBOT_EXPORT);
                                        } catch (Exception e) {
                                            shareText("AstrBot 配置",
                                                    pendingAstrBotExport);
                                        }
                                    }
                                })
                                .setNeutralButton("分享",
                                        new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d, int w) {
                                        shareText("AstrBot 配置",
                                                pendingAstrBotExport);
                                    }
                                })
                                .setNegativeButton("取消", null).show();
                    }
                };
                if (include) {
                    dlg().setTitle("包含密钥导出？")
                            .setMessage("警告：导出的 JSON 将包含模型密钥、"
                                    + "QQ 官方 AppSecret、Discord/Telegram/Matrix "
                                    + "令牌等真实凭据。泄露后别人能盗用你的额度和"
                                    + "机器人账号。确定要包含吗？")
                            .setPositiveButton("确定包含",
                                    new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    go.run();
                                }
                            })
                            .setNegativeButton("取消", null).show();
                } else go.run();
            }
        });
        Button importAstr = btn("导入 AstrBot 配置", false);
        importAstr.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.setType("*/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try { startActivityForResult(i, REQ_ASTRBOT_IMPORT); }
                catch (Exception e) { toast("打不开文件选择：" + e.getMessage()); }
            }
        });
        astrActions.addView(exportAstr, new LinearLayout.LayoutParams(0, -2, 1));
        astrActions.addView(spacer(8));
        astrActions.addView(importAstr, new LinearLayout.LayoutParams(0, -2, 1));
        backup.addView(astrActions);
        String lastBackup = core.cfg("lastBackupAt", "");
        backup.addView(tv(lastBackup.length() > 0 ? "上次备份：" + lastBackup : "还没备份过",
                12, MUTED, false));
        backup.addView(label("App 更新检查 · GitHub 仓库（作者/仓库）"));
        final EditText repo = input("默认 youran717/skybot", core.cfg("updateRepo", ""), false);
        backup.addView(repo);
        final TextView updateResult = tv("", 12, MUTED, false);
        updateResult.setTextIsSelectable(true);
        Button checkUpdate = btn("检查 App 更新", false);
        checkUpdate.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                core.setCfg("updateRepo", repo.getText().toString().trim());
                updateResult.setText(tr("检查中…"));
                new Thread(new Runnable() {
                    public void run() {
                        final String r = core.checkAppUpdate();
                        handler.post(new Runnable() {
                            public void run() { updateResult.setText(tr(r)); }
                        });
                    }
                }).start();
            }
        });
        backup.addView(checkUpdate);
        backup.addView(updateResult);
        LinearLayout pluginUpdateRow = featureRow("插件更新检查",
                "从 GitHub / 市场清单检查 Python 插件新版本");
        Button pluginCheck = btn("检查", false);
        pluginCheck.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (core.pluginManager.market.isEmpty()) {
                    toast("先在插件页刷新插件市场");
                    extPane = 0;
                    go(4, "ext-market");
                    return;
                }
                int updates = core.pluginManager.updateCount();
                toast(updates > 0 ? "有 " + updates + " 个插件可更新" : "插件已是最新");
            }
        });
        pluginUpdateRow.addView(pluginCheck);
        backup.addView(pluginUpdateRow);
        pageBox.addView(backup);

        LinearLayout maintCard = card();
        LinearLayout restartRow = featureRow("重启 SkyBOT",
                "停掉再重新启动机器人服务");
        Button restartBtn = btn("重启", false);
        restartBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restartBot(); }
        });
        restartRow.addView(restartBtn);
        maintCard.addView(restartRow);
        LinearLayout diagRow = featureRow("诊断与导出诊断包",
                "在「数据与日志 → 日志」里开始诊断");
        Button diagBtn = btn("去诊断", false);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { go(6, "diagnostics"); }
        });
        diagRow.addView(diagBtn);
        maintCard.addView(diagRow);
        pageBox.addView(maintCard);
        TextView keepTitle = label("运行与保活");
        anchor("keepalive", keepTitle);
        LinearLayout keep = card();
        keep.addView(kvRow("前台服务", core.running
                ? "常驻通知运行中" : "已关闭（首页或悬浮窗启动）"));
        keep.addView(kvRow("悬浮窗小球", floatStatusText()));
        keep.addView(kvRow("唤醒锁", core.cfgB("wakeLock", true)
                ? "开启（默认）" : "关闭"));

        keep.addView(kvRow("启动方式", core.cfgB("bootStart", false)
                ? "开机自启动 + 手动启动" : "手动启动（首页点启动）"));
        LinearLayout bootRow = featureRow("开机自启动",
                "重启手机后自动拉起机器人并恢复连接（还需在系统设置允许自启动）");
        final Switch bootSw = sw(core.cfgB("bootStart", false));
        bootSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                core.setCfgB("bootStart", checked);
                refreshCurrentPreservingScroll();
                if (checked) {
                    showBootStartGuide();
                } else {
                    toast("开机自启动已关闭，下次重启不会自动拉起");
                }
            }
        });
        bootRow.addView(bootSw);
        keep.addView(bootRow);

        // 悬浮窗开关
        LinearLayout floatRow = featureRow("悬浮窗小球", "桌面小球控制启动 / 重启 / 关闭");
        final Switch floatSw = sw(core.cfgB("floatEnabled", false)
                && Settings.canDrawOverlays(this));
        floatSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                if (checked) {
                    if (!Settings.canDrawOverlays(MainActivity.this)) {
                        b.setChecked(false);
                        requestOverlayPermission();
                    } else {
                        enableFloat(true);
                    }
                } else {
                    core.setCfgB("floatEnabled", false);
                    try { stopService(new Intent(MainActivity.this, FloatService.class)); }
                    catch (Exception ignored) {}
                    toast("悬浮窗小球已移除");
                    refreshCurrentPreservingScroll();
                }
            }
        });
        floatRow.addView(floatSw);
        keep.addView(floatRow);

        // 唤醒锁开关（默认开，可关，说明耗电）
        LinearLayout wakeRow = featureRow("唤醒锁（WakeLock）", "更稳但更耗电，关后锁屏可能断连");
        final Switch wakeSw = sw(core.cfgB("wakeLock", true));
        wakeSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                core.setCfgB("wakeLock", checked);
                // 服务在跑时立刻通知它重新应用，不用等下次启动
                if (core.desiredRunning() && core.running) pokeBotService();
                toast(checked ? "唤醒锁已开启（更稳、更耗电）"
                        : "唤醒锁已关闭（省电，后台可能被暂停）");
                refreshCurrentPreservingScroll();
            }
        });
        wakeRow.addView(wakeSw);
        keep.addView(wakeRow);

        keep.addView(label("保活权限清单（逐项开，厂商系统仍可能杀后台，不能保证绝对不被杀）"));
        keep.addView(permissionRow("ic_float", "悬浮窗权限",
                Settings.canDrawOverlays(this),
                Settings.canDrawOverlays(this) ? "已允许" : "未允许，小球出不来",
                new Runnable() { public void run() { openOverlaySettings(); } }));
        keep.addView(permissionRow("ic_bell", "通知权限",
                notificationsEnabled(),
                notificationsEnabled() ? "已允许，常驻通知可见"
                        : "未允许，前台服务通知看不到、更容易被杀",
                new Runnable() { public void run() { openNotificationSettings(); } }));
        keep.addView(permissionRow("ic_battery", "忽略电池优化",
                ignoringBattery(),
                ignoringBattery() ? "已忽略，系统不主动限制后台"
                        : "未忽略，锁屏后可能被系统冻结",
                new Runnable() { public void run() { openBatterySettings(); } }));
        keep.addView(permissionRow("ic_restart", "自启动 / 后台运行",
                false, "vivo：设置 → 应用 → Sky Bot → 自启动打开，后台高耗电也打开（无统一状态可读）",
                new Runnable() { public void run() { openAutostartSettings(); } }));

        keep.addView(tv("四项都开并在最近任务锁定本 App，后台最稳。", 12, MUTED, false));
        keep.addView(planRow("桌面小组件", "桌面查看连接状态、今日消息和 Token 用量"));
        keep.addView(planRow("快捷指令", "桌面图标一键试聊、重启服务、打开插件市场"));
        pageBox.addView(keep);

        settingsOpenApi();
        TextView aboutTitle = section("关于");
        anchor("about", aboutTitle);
        LinearLayout about = card();
        about.addView(kvRow("Sky Bot", Core.APP_VERSION.replace("-test","") + (Core.APP_VERSION.contains("-test") ? " 测试版" : "")));
        LinearLayout updRow = featureRow(t("检查更新", "Check for updates"), "更新页看版本列表，应用内下载安装");
        Button updBtn = btn(t("检查更新", "Check for updates"), false);
        updBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showTab(11); }
        });
        updRow.addView(updBtn);
        about.addView(updRow);
        about.addView(kvRow("开源协议", "MIT"));
        LinearLayout introRow2 = featureRow("重新查看介绍", "再看一遍首次三页介绍图");
        Button viewIntro2 = btn("查看", false);
        viewIntro2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                introReplay = true;
                introReturnTab = tab;
                introPage = 0;
                showIntro();
            }
        });
        introRow2.addView(viewIntro2);
        about.addView(introRow2);
        final String crashText = readCrashLog();
        LinearLayout crashRow = featureRow("崩溃日志",
                crashText.length() > 0 ? "有上次崩溃记录，可查看/导出" : "暂无崩溃记录");
        Button crashBtn = btn("查看", false);
        crashBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String text = readCrashLog();
                if (text.length() == 0) { toast("暂无崩溃记录"); return; }
                dlg().setTitle("崩溃日志")
                        .setMessage(text.length() > 6000
                                ? text.substring(0, 6000) + "\n…（已截断，导出看全文）" : text)
                        .setPositiveButton("导出/分享", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                try {
                                    Intent send = new Intent(Intent.ACTION_SEND);
                                    send.setType("text/plain");
                                    send.putExtra(Intent.EXTRA_SUBJECT, "Sky Bot 崩溃日志");
                                    send.putExtra(Intent.EXTRA_TEXT, text);
                                    startActivity(Intent.createChooser(send, "导出崩溃日志"));
                                } catch (Exception e) {
                                    toast("导出失败：" + e.getMessage());
                                }
                            }
                        })
                        .setNegativeButton("关闭", null).show();
            }
        });
        crashRow.addView(crashBtn);
        about.addView(crashRow);
        LinearLayout changeRow = featureRow("更新日志", "1.0.0 正式版");
        Button changeBtn = btn("查看", false);
        changeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg().setTitle("更新日志").setMessage(
                        "1.0.0 正式版\n· 修表情包管理器加载失败 AttributeError: 'function' object has no attribute 'command'：安卓指令组装饰器返回普通函数没挂 .command，@meme_manager.command 子指令注册崩；组函数补 .command/.group 嵌套与 alias，filter 钩子接受 priority 参数，ComponentType/ResultContentType/MessageType 枚举与 star_handlers_registry 补齐；Linux/Windows 插件改包式加载，相对导入可用。拿真实表情包管理器 v5.6.0 本地三端加载成功（安卓纯标准库 43 个处理器、89 条 Web API，Linux/Windows 28 个处理器），面板 packs 接口返回 200。三端同步 1.0.0。\n\n" + "0.6.4 正式版\n· 修插件加载失败 ValueError: pydantic_core.__spec__ is None：手工注册的替身/兼容模块（pydantic/pydantic_core/yaml/mcp/faiss/quart/werkzeug/PIL 与 astrbot.*、skybot）统一补正规 ModuleSpec，插件调 importlib.util.find_spec 不再整插件加载失败。三端同步 0.6.4。\n\n" + "0.6.3 正式版\n· 补齐 AstrBot 全部依赖模块：对照 AstrBot 源码目录树注册 astrbot.* 全部 739 个子模块（含 astrbot.core.agent），清单外新模块按需生成兼容层，不再因 No module named astrbot.core.xxx 整插件加载失败；已知类映射真实现，未知类可继承/可当装饰器/可作异常降级。yaml/pydantic/mcp/faiss/quart/PIL 替身三端齐全，常用第三方库装不上时占位不崩插件。三端同步 0.6.3。\n\n" + "0.6.2 正式版\n· 大退应用不删插件：插件在 filesDir/pyplugins、依赖在 python-packages、配置同步落盘，大退/划掉后台/强行停止都不清；安装中途被杀留下的隐藏备份启动自动恢复；插件数据目录与安装目录分开（plugin-data），更新/重装保留运行时数据；市场已安装显示已安装不可点（有新版显示更新），已装插件可重载/删除，覆盖装后打开即扫描不消失；astrbot.api.event.filter 改真子模块。三端同步 0.6.2。\n\n" + "0.6.1 正式版\n· 插件 Web API 未注册修复：补 Quart/Werkzeug 兼容层（jsonify/make_response/send_file/request/abort）与 PIL 替身，astrbot.api 补 llm_tool 等导出；此前表情包管理器等插件因 import quart/PIL 失败整个加载失败，community/packs 等接口报「没有注册」。路由多段前缀匹配、tuple 返回解包、注册去重、404 诊断提示一并补齐。三端同步 0.6.1。\n\n" + "0.6.0 正式版\n· Linux/Windows 网页扩展面板 bridge 注入 head 最前面修 ready 报错；插件安装取消自动删除本次已装数据，更新取消恢复旧版\n\n" + "0.5.9 正式版\n· 安卓插件依赖 pydantic/pydantic-core/PyYAML/mcp 装不上修：预置纯 Python 替身（yaml 读写、pydantic BaseModel、mcp ClientSession/FastMCP 常用 API），装插件不再 pip 下载这几个；扩展面板 bridge 改为页面脚本运行前注入，修 window.AstrBotPluginPage.ready 报错\n\n" + "0.5.8 正式版\n· 插件依赖安装全程显示日志（Linux/Termux 终端实时可见）；插件安装新增取消按钮；扩展面板补 AstrBot bridge（ready/getContext/apiGet/apiPost/upload/download/SSE）与 register_web_api 后端\n\n" + "0.5.7 正式版\n· 安卓和 Windows 版不要登录密码，打开直接用；只有 Linux/Termux 网页保留登录（固定用户名 skybot，初始密码看终端）\n\n" + "0.5.6 正式版\n· 插件安装实时进度（下载/解压/pip 依赖进度条 + 日志流，三端），装完市场显示已安装不可点\n· 依赖逐个自动下载，无轮子/重编译库（如 faiss-cpu）跳过降级并给 faiss 纯 Python 替身，没声明的常用库扫 import 自动补（如 mcp）\n· 补 AstrBot 插件兼容 API（@filter.llm_tool 真注册并接入 AI 工具调用、add_llm_tools、Context 主动发消息/llm_generate、更多事件钩子）\n· AstrBot 式登录页（固定用户名 skybot，随机初始密码看终端/日志，登录一次长会话 30 天，进去设置自己的密码）\n· 带扩展面板且已启用的插件在抽屉扩展区显示插件名，点进面板\n\n" + "0.5.2 正式版\n· Linux/Windows 控制台照 AstrBot 重排：电脑左栏分组（系统/扩展功能，系统设置在底部），手机浏览器汉堡抽屉\n· Linux/Windows 终端启动后全部机器人自动连接，网页不再单独启动/关闭全局（安卓仍手动启动不变）\n· 三端版本号同步 0.5.2\n\n" + "0.5.1 正式版\n· 开机自启动：系统设置「运行与保活」加开关（默认关），打开后重启手机自动拉起机器人并恢复连接；打开时会引导去系统里放行自启动（vivo：设置 → 应用 → Sky Bot → 自启动 / 后台高耗电）\n· 插件市场双切换：可切换 SkyBOT 市场（GitHub topic：skybot-plugin）和 AstrBot 官方市场（名称/作者/简介/星标，可搜索，切换状态记住；AstrBot 索引 URL 可配置，默认官方源）\n· 内存/存储显示改 GB 一位小数\n· 应用内下载更新：检查更新后直接在 App 内下载安装包带进度（包大小/速度 MB），sha256 有校验值时校验，下载完弹系统安装，不跳外部浏览器\n· QQ 个人号端口统一 7493 起分配不变\n\n" + "0.5.0 正式版\n· 版本号由 0.2.5 测试版升为 0.5.0 正式版，QQ 个人号端口统一 7493 起分配（避开 6185/6199/7473/7474，旧端口自动迁移、手填拦截），其余功能与 0.2.5 测试版一致\n\n" + "0.2.5 测试版\n· 端口不撞 AstrBot：QQ 个人号 WS 端口默认 7474 起，6185/6199 不让填（那是 AstrBot 面板和 QQ 连接端口），导入 AstrBot 配置带 6199 会自动换 7474 起空闲端口，旧配置里撞端口的机器人启动自动迁走\n\n" + "0.2.4 测试版\n· 插件扩展面板：插件带 pages/<页>/index.html 才显示「打开面板」，App 内 WebView 打开，页面可用 skybot.getConfig()/setConfig() 读写插件配置；没带面板的插件不显示入口\n· AstrBot 插件兼容：可导入 metadata.yaml + main.py 的 AstrBot 插件（本地 zip 或填 GitHub 仓库/zip 链接，仓库没 Release 自动下源码包），基础指令/关键词/正则可运行；市场只显示 SkyBOT 插件，AstrBot 插件自己填链接导入，不抓 AstrBot 市场\n· 插件配置表单：插件带 _conf_schema.json 时显示「插件配置」，原生表单渲染 string/text/int/float/bool/options/list/object，保存传给插件 config\n\n" + "0.2.3 测试版\n· AstrBot 配置导入导出：系统设置「数据与备份」可导出 AstrBot 兼容 cmd_config.json（配置文件/人格/模型提供商/机器人），密钥默认脱敏、勾选包含时有警告；可导入 AstrBot cmd_config、单个 abconf 配置文件和 SkyBOT 导出文件，同名自动改名不覆盖，导入机器人默认停用\n\n" + "0.2.2 测试版\n· 界面照手机预览打磨：左抽屉分组（系统/扩展）加运行状态与在线/插件/任务徽标，无底栏\n· 浅蓝主题对齐预览：浅色 #eaf4ff 底、深色深海军蓝，顶栏可一键切深浅\n· 列表更清楚：卡片圆角加大、行距放宽、抽屉未选中项去卡片框\n\n" + "0.2.1 测试版\n· 修退出后数据消失：重要配置同步写盘，表单自动保存，退出切后台落盘，选中项重启保留\n· 配置文件不再填 API：地址/密钥/模型名只在模型提供商页设置，配置文件只选对话/备用/识图/生图/语音/重排模型，旧 API 自动迁移不丢\n· 选择弹窗改大：圆角卡片、图标+名称+副标题、选中高亮带勾、按压反馈\n\n" + "0.2.0 测试版\n· 识图接通：QQ个人号/Discord/Telegram/Matrix 发图片自动识别进 AI（先在模型提供商配识图、配置文件选它）\n· 生图：/生图 描述，图片发回平台\n· 语音：语音消息转文字进 AI，/语音 内容 转语音，/语音回复 开 让 AI 回复带语音\n· 重排：知识库检索先关键词候选，配了重排模型再重排，没配降级\n· 新平台 Telegram（Bot Token 长轮询）、Matrix（homeserver+token 长轮询）\n· MCP 基础版：/mcp 看工具、手动调用，开关打开后 AI 自动用工具；Skills 可自建\n· 都是测试功能，没真机验证，接口需 OpenAI 兼容\n\n" + "0.1.7\n· 官方文档已上线：关于页可打开官网与插件开发文档\n· 总览相关资源 GitHub 改为已开源，直达仓库 youran717/skybot\n\n" + "0.1.6\n· 修 pip 镜像源高亮不同步：点切换后高亮立即跟到选中的按钮，与当前镜像源文字一致\n\n" + "0.1.5\n· 修插件页页签和 pip 镜像源按钮被切一半：页签等宽换行、镜像源按钮等宽平分，分类条一并改，不再横向溢出\n\n" + "0.1.4\n· 修检查更新被 GitHub 限流（403）：改走 releases 订阅拿版本列表，不吃 API 限额；失败显示上次缓存，报错中文简洁不显示英文原文\n\n" + "0.1.3\n· 修一点检查更新就闪退（更新页标题重复挂载）\n· 加 pip：插件页「pip 库」可装纯 Python 第三方库（如 requests），可选镜像源，带编译的库如 numpy 装不了；插件 plugin.json 写 dependencies 会自动装依赖\n\n" + "0.1.2\n· 检查更新接通 GitHub Releases：照 AstrBot 做更新页：当前版本、新版横幅、更新日志、版本列表（可开预发布），点查看看说明并手动下载该版本安装包覆盖安装，不自动安装\n\n" + "0.1.1\n· 修弹窗按钮被塞进圆角：弹窗左右留边距，按钮栏加内边距，取消/保存按钮完整在弹窗内，不再被边缘裁切\n\n" + "0.1\n· 选择器弹窗改小：宽约屏宽 88%、高不超过屏高 60%，内部滚动，顶部可搜索过滤；机器人/配置文件/提供商等选择器一并收小\n· 全 App 弹窗统一大圆角（24dp），菜单 22dp，弹窗按钮和列表行圆角，遮罩柔和\n\n" + "0.0.9\n· 全界面留白放宽：卡片、按钮、输入框、标签、列表行间距加大，不再贴在一起\n· 模型提供商新增官方预置：OpenAI、Claude、Gemini、DeepSeek、通义千问、Kimi、智谱、豆包、混元、千帆、MiniMax、阶跃、硅基流动、OpenRouter、Groq、xAI、Mistral、Together、Ollama、LM Studio 等一键添加，只填密钥和模型；识图/生图/语音/重排也有对应预置\n\n" + "0.0.8\n· 插件改 Python：解释器内置（Python 3.14），插件包 plugin.json + main.py，右下角加号导入本地 zip，一键示例插件；Java 插件不再支持\n· 模型提供商扩为对话/识图/生图/语音转文字/文字转语音/重排六类，配置文件只选已配好的模型\n\n" + "0.0.7\n· 选项下拉菜单缩小：宽度约屏宽 48%（上限 280dp）、"
                        + "行高 48dp、图标 20dp、字号 15，照 AstrBot 比例\n"
                        + "· 插件页删掉群聊插件设置、关键词回复、主动发消息三个设置区块，"
                        + "插件列表和市场保留\n\n"
                        + "0.0.6\n· 选项菜单照 AstrBot 改右上角下拉小菜单：三点图标入口、"
                        + "图标加文字行、主题在菜单内展开切换、锁定红色\n\n"
                        + "0.0.5\n· 界面照 AstrBot 面板重排：抽屉分组、总览、机器人选择器、"
                        + "模型提供商、插件、配置文件、数据与日志、人格设定、知识库、未来任务\n"
                        + "· 系统设置照 AstrBot 设置页：常规/外观/网络/安全/维护/OpenAPI/关于\n"
                        + "· 进入应用手动启动，诊断判空，崩溃日志\n\n"
                        + "0.0.3\n· 多机器人 / 人格 / 配置文件三分，WS 端口自定义\n\n"
                        + "0.0.2\n· Discord，介绍只出现一次，端口避开 AstrBot")
                        .setPositiveButton("知道了", null).show();
            }
        });
        changeRow.addView(changeBtn);
        about.addView(changeRow);
        LinearLayout ghRow = featureRow("GitHub", "源码开源（MIT）：youran717/skybot");
        Button ghBtn = btn("打开", false);
        ghBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openUrl("https://github.com/youran717/skybot"); }
        });
        ghRow.addView(ghBtn);
        about.addView(ghRow);
        LinearLayout docRow = featureRow("官方文档", "官网与插件开发文档已上线：youran717.github.io/skybot");
        Button docBtn = btn("打开", false);
        docBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openUrl("https://youran717.github.io/skybot/"); }
        });
        docRow.addView(docBtn);
        about.addView(docRow);
        LinearLayout faqRow = featureRow("常见问题", "连接、保活、插件市场");
        Button faqBtn = btn("查看", false);
        faqBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg().setTitle("常见问题").setMessage(
                        "微信扫码连不上？先停掉 AstrBot 里同一个微信号的适配器，避免两边抢连。\n\n"
                        + "QQ 个人号怎么连？LLBot/NapCat 反向 WebSocket 填 ws://手机IP:7493"
                        + "（端口可在机器人页改）。\n\n"
                        + "后台被杀？系统设置 → 维护里开悬浮窗、唤醒锁，并给电池优化放行；"
                        + "厂商系统仍可能杀后台，不能保证绝对不被杀。\n\n"
                        + "插件市场是空的？市场来自 GitHub topic:skybot-plugin，"
                        + "目前可能还没有人发布，属正常。")
                        .setPositiveButton("知道了", null).show();
            }
        });
        faqRow.addView(faqBtn);
        about.addView(faqRow);
        pageBox.addView(about);
    }

    // ---------- 保活：悬浮窗 / 唤醒锁 / 权限引导 ----------
    void startBotService() {
        Intent i = new Intent(this, BotService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }
    /** 服务已在跑时再发一次启动意图，让它立刻重新应用唤醒锁等设置。 */
    void pokeBotService() {
        try { startBotService(); } catch (Exception ignored) {}
    }
    void startFloatService() {
        try {
            Intent i = new Intent(this, FloatService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Exception e) {
            toast("悬浮窗启动失败：" + e.getMessage());
        }
    }
    String floatStatusText() {
        if (!core.cfgB("floatEnabled", false)) return "未开启";
        if (!Settings.canDrawOverlays(this)) return "已开启但无悬浮窗权限";
        return FloatService.running ? "运行中（关闭机器人后保留）" : "已开启，启动中";
    }
    String keepAliveSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(core.running ? "前台服务运行中" : "服务已关闭");
        sb.append(" · 悬浮窗").append(core.cfgB("floatEnabled", false) ? "开" : "关");
        sb.append(" · 唤醒锁").append(core.cfgB("wakeLock", true) ? "开" : "关");
        sb.append(" · 开机自启动").append(core.cfgB("bootStart", false) ? "开" : "关");
        return sb.toString();
    }
    void enableFloat(boolean showGuideIfFirst) {
        core.setCfgB("floatEnabled", true);
        startFloatService();
        toast("悬浮窗小球已开启，可拖动贴边，点小球开菜单");
        refreshCurrentPreservingScroll();
        if (showGuideIfFirst && !core.cfgB("floatGuideDone", false)) {
            handler.postDelayed(new Runnable() {
                public void run() { showKeepAliveGuide(); }
            }, 500);
        }
    }
    void requestOverlayPermission() {
        dlg().setTitle("需要悬浮窗权限")
                .setMessage("悬浮窗小球要显示在其他 App 上面，需要在系统设置里允许"
                        + "「显示在其他应用的上层」。点去设置后找到 Sky Bot 打开开关，"
                        + "再返回这里，小球会自动开启。")
                .setPositiveButton("去设置", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        pendingFloatEnable = true;
                        openOverlaySettings();
                    }
                })
                .setNegativeButton("先不开启", null).show();
    }
    void openOverlaySettings() {
        pendingPermissionRefresh = true;
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Exception e2) {
                toast("打不开悬浮窗设置，请到系统设置-应用-Sky Bot-悬浮窗手动允许");
            }
        }
    }
    boolean notificationsEnabled() {
        try {
            NotificationManager nm =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            return nm != null && nm.areNotificationsEnabled();
        } catch (Exception e) { return false; }
    }
    void openNotificationSettings() {
        pendingPermissionRefresh = true;
        // 安卓 13+ 先弹运行时通知权限，没给再跳系统设置
        if (Build.VERSION.SDK_INT >= 33 && !notificationsEnabled()) {
            try {
                requestPermissions(
                        new String[]{"android.permission.POST_NOTIFICATIONS"}, 51);
                return;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e2) { toast("打不开通知设置：" + e2.getMessage()); }
        }
    }
    boolean ignoringBattery() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) { return false; }
    }
    void openBatterySettings() {
        pendingPermissionRefresh = true;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) { toast("打不开电池设置：" + e2.getMessage()); }
        }
    }
    /** 打开开机自启动开关后的引导：光开 App 内开关不够，vivo 等厂商
     *  还要在系统里放行自启动，否则开机广播会被拦、拉不起来。 */
    void showBootStartGuide() {
        dlg().setTitle("开机自启动已开启，还差一步")
                .setMessage("App 内的开关已经打开并保存，重启手机后会自动拉起机器人"
                        + "服务并恢复连接。\n\n"
                        + "但 vivo / OriginOS 还要在系统里放行，不然开机时会被拦住：\n"
                        + "设置 → 应用 → Sky Bot → 自启动，打开；"
                        + "同一页有「后台高耗电 / 允许后台运行」也一并打开。\n"
                        + "也可以走：i管家 → 应用管理 → 权限管理 → 自启动，"
                        + "找到 Sky Bot 打开。\n\n"
                        + "点「去设置」会先试着直达自启动页，跳不过去就打开"
                        + " Sky Bot 的应用详情页，在里面找自启动打开。")
                .setPositiveButton("去设置", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        openAutostartSettings();
                    }
                })
                .setNegativeButton("知道了", null).show();
    }
    /** 打开本 App 的应用详情设置页（自启动页跳不过去时的退路）。 */
    boolean openAppDetailsSettings() {
        pendingPermissionRefresh = true;
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
    /** 自启动没有统一入口：按厂商逐个试已知页面（含 vivo 自启动页），
     *  都跳不过去就退到应用详情设置页，再不行给文字路径说明。 */
    void openAutostartSettings() {
        pendingPermissionRefresh = true;
        String[][] candidates = {
                {"com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.process.ProtectActivity"},
                {"com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.coloros.safecenter",
                        "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
                {"com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
                {"com.oneplus.security",
                        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"},
                {"com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"},
                {"com.asus.mobilemanager",
                        "com.asus.mobilemanager.autostart.AutoStartActivity"},
                {"com.samsung.android.lool",
                        "com.samsung.android.sm.ui.battery.BatteryActivity"}};
        // vivo / iQOO 先试自家自启动页，免得被别家同名页面抢先
        String maker = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase();
        boolean vivoFirst = maker.contains("vivo") || maker.contains("iqoo");
        for (int pass = 0; pass < 2; pass++) {
            for (String[] c : candidates) {
                boolean vivoPage = c[0].contains("vivo") || c[0].contains("iqoo");
                if (vivoFirst && (pass == 0) != vivoPage) continue;
                try {
                    Intent i = new Intent();
                    i.setComponent(new ComponentName(c[0], c[1]));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (getPackageManager().resolveActivity(i, 0) != null) {
                        startActivity(i);
                        toast("在列表里找到 Sky Bot，打开自启动 / 后台高耗电");
                        return;
                    }
                } catch (Exception ignored) {}
            }
            if (!vivoFirst) break;
        }
        // 直达自启动页试不通：退到应用详情页，vivo 在里面有自启动开关
        if (openAppDetailsSettings()) {
            toast("已打开 Sky Bot 应用详情，请找「自启动」打开，"
                    + "「后台高耗电 / 允许后台运行」也一并打开");
            return;
        }
        dlg().setTitle("自启动设置（手动）")
                .setMessage("这台手机没有能直接跳过去的自启动页面，请手动设置：\n\n"
                        + "vivo：设置 → 应用 → Sky Bot → 自启动，打开；"
                        + "同一页「后台高耗电 / 允许后台运行」也打开。"
                        + "或 i管家 → 应用管理 → 权限管理 → 自启动，打开 Sky Bot；\n"
                        + "小米：手机管家 - 应用管理 - 权限 - 自启动管理，打开 Sky Bot；\n"
                        + "华为/荣耀：手机管家 - 应用启动管理，Sky Bot 改为手动管理并全开；\n"
                        + "OPPO：手机管家 - 权限隐私 - 自启动管理，打开 Sky Bot；\n"
                        + "三星：设置 - 电池和设备维护 - 电池 - 后台使用限制，"
                        + "把 Sky Bot 移出休眠应用；\n"
                        + "其他机型：系统设置里搜「自启动」，允许 Sky Bot 自启动和后台运行。")
                .setPositiveButton("知道了", null).show();
    }
    LinearLayout permissionRow(String icon, String title, boolean ok, String desc,
                               final Runnable action) {
        LinearLayout r = row();
        r.setPadding(0, dp(7), 0, dp(7));
        r.addView(iconTile(icon));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(10), 0, 0, 0);
        mid.addView(tv(title, 15, INK, true));
        mid.addView(tv(desc, 12, MUTED, false));
        r.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(tag(ok ? "已允许" : (title.contains("自启动") ? "手动设置" : "去设置"),
                ok ? 1 : (title.contains("自启动") ? 3 : 2)));
        r.addView(spacer(6));
        Button b = btn("设置", false);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        r.addView(b);
        return r;
    }
    /** 首次开启悬浮窗的保活引导：四项权限逐个跳设置。 */
    void showKeepAliveGuide() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(tv("小球已经出来了。为了让它和机器人尽量不被系统杀掉，"
                + "建议把下面四项都开好。厂商系统仍可能杀后台，"
                + "这里只能降低概率，不能保证绝对不被杀。", 13, MUTED, false));
        String[][] items = {
                {"悬浮窗权限", "小球显示在其他 App 上面（已开启）"},
                {"通知权限", "前台服务常驻通知可见"},
                {"忽略电池优化", "锁屏后不被系统冻结"},
                {"自启动 / 后台运行", "在厂商管家允许自启动"}};
        final Runnable[] actions = {
                new Runnable() { public void run() { openOverlaySettings(); } },
                new Runnable() { public void run() { openNotificationSettings(); } },
                new Runnable() { public void run() { openBatterySettings(); } },
                new Runnable() { public void run() { openAutostartSettings(); } }};
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            LinearLayout r = featureRow(items[i][0], items[i][1]);
            Button b = btn("去设置", false);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { actions[idx].run(); }
            });
            r.addView(b);
            box.addView(r);
        }
        dlg().setTitle("保活设置引导")
                .setView(box)
                .setPositiveButton("完成", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        core.setCfgB("floatGuideDone", true);
                    }
                })
                .setNegativeButton("稍后再说", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        core.setCfgB("floatGuideDone", true);
                        toast("之后可在设置页「运行与保活」里逐项设置");
                    }
                }).show();
    }
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 51) {
            toast(notificationsEnabled() ? "通知权限已允许"
                    : "通知还没允许，可在设置页运行与保活里再开");
            refreshCurrentPreservingScroll();
        }
    }

    void verifyPasswordDialog(String title, final Runnable onOk) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(tv("输入管理员密码确认", 13, MUTED, false));
        EditText[] holder = new EditText[1];
        box.addView(passwordRow("管理员密码", holder));
        final EditText pw = holder[0];
        dlg().setTitle(title).setView(box)
                .setPositiveButton("确认", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (AdminAccount.verify(core, null, pw.getText().toString())) {
                            onOk.run();
                        } else {
                            toast("密码不对，操作取消");
                        }
                    }
                })
                .setNegativeButton("取消", null).show();
    }
    void changePasswordDialog() {
        if (!AdminAccount.hasAccount(core)) { toast("先完成首次账号设置"); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(label("当前密码"));
        EditText[] h1 = new EditText[1];
        box.addView(passwordRow("当前密码", h1));
        box.addView(label("新密码（至少 8 位）"));
        EditText[] h2 = new EditText[1];
        box.addView(passwordRow("新密码", h2));
        final TextView strengthText = tv("密码强度：未填写", 12, MUTED, false);
        box.addView(strengthText);
        h2[0].addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                int score = AdminAccount.strength(s.toString());
                strengthText.setText(tr(s.length() == 0 ? "密码强度：未填写"
                        : "密码强度：" + AdminAccount.strengthLabel(score)));
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        box.addView(label("确认新密码"));
        EditText[] h3 = new EditText[1];
        box.addView(passwordRow("再输一次新密码", h3));
        final EditText cur = h1[0], np = h2[0], np2 = h3[0];
        dlg().setTitle("修改管理员密码").setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (!AdminAccount.verify(core, null, cur.getText().toString())) {
                            toast("当前密码不对，未修改");
                            return;
                        }
                        String err = AdminAccount.validatePassword(
                                AdminAccount.username(core), np.getText().toString());
                        if (err == null && !np.getText().toString()
                                .equals(np2.getText().toString()))
                            err = "两次输入的新密码不一致";
                        if (err != null) { toast(err); return; }
                        if (AdminAccount.changePassword(core, np.getText().toString()))
                            toast("密码已修改（只存加盐哈希）");
                        else toast("修改失败，请重试");
                    }
                })
                .setNegativeButton("取消", null).show();
    }
    String themeLabel() { return "极光紫"; }
    String logsText(int max) {
        StringBuilder sb = new StringBuilder();
        synchronized (core.logs) {
            int from = Math.max(0, core.logs.size() - max);
            for (int i = from; i < core.logs.size(); i++)
                sb.append(core.logs.get(i)).append("\n");
        }
        return sb.length() == 0 ? "暂无日志" : sb.toString().trim();
    }
    String tracesText() {
        StringBuilder sb = new StringBuilder();
        synchronized (core.traces) {
            int n = 0;
            for (String t : core.traces) {
                if (n++ >= 60) break;
                sb.append(t).append("\n");
            }
        }
        return sb.length() == 0 ? "暂无 Trace，发一条消息后这里会记录平台/耗时/结果"
                : sb.toString().trim();
    }
    String recordsText() {
        StringBuilder sb = new StringBuilder();
        synchronized (core.messages) {
            for (String[] m : core.messages)
                sb.append(m[0]).append("：").append(m[1]).append("\n回复：").append(m[2]).append("\n\n");
        }
        return sb.length() == 0 ? "暂无记录" : sb.toString();
    }
    void shareText(String title, String text) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, core.botName() + " " + title);
        i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, "分享" + title));
    }

    String queryDisplayName(Uri uri) {
        try {
            android.database.Cursor c = getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                    null, null, null);
            if (c != null) {
                String name = "";
                if (c.moveToFirst()) name = c.getString(0);
                c.close();
                if (name != null && name.length() > 0) return name;
            }
        } catch (Exception ignored) {}
        return "plugin.zip";
    }
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_BOT_AVATAR) {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                Bitmap bmp = BitmapFactory.decodeStream(in);
                if (in != null) in.close();
                if (bmp == null) { toast("这张图片读不出来，换一张试试"); return; }
                int max = 512;
                if (bmp.getWidth() > max || bmp.getHeight() > max) {
                    float scale = Math.min((float) max / bmp.getWidth(),
                            (float) max / bmp.getHeight());
                    bmp = Bitmap.createScaledBitmap(bmp,
                            Math.max(1, (int) (bmp.getWidth() * scale)),
                            Math.max(1, (int) (bmp.getHeight() * scale)), true);
                }
                FileOutputStream fos = new FileOutputStream(
                        new File(getFilesDir(), "avatar_" + pendingBotAvatarId + ".png"));
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.close();
                toast("机器人头像已保存到本机");
                refreshCurrentPreservingScroll();
            } catch (Exception e) {
                toast("头像读取失败：" + e.getMessage());
            }
        } else if (requestCode == REQ_AVATAR) {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                Bitmap bmp = BitmapFactory.decodeStream(in);
                if (in != null) in.close();
                if (bmp == null) { toast("这张图片读不出来，换一张试试"); return; }
                saveAvatarBitmap(bmp);
                showTab(7);
            } catch (Exception e) {
                toast("头像读取失败：" + e.getMessage());
            }
        } else if (requestCode == REQ_EXPORT) {
            try {
                OutputStream out = getContentResolver().openOutputStream(uri);
                out.write(core.exportBackup().getBytes("UTF-8"));
                out.close();
                toast("备份已导出（不含密钥与登录态）");
                showTab(7);
            } catch (Exception e) {
                toast("备份导出失败：" + e.getMessage());
            }
        } else if (requestCode == REQ_PLUGIN_IMPORT) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        InputStream in = getContentResolver().openInputStream(uri);
                        java.io.ByteArrayOutputStream bos =
                                new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 20 * 1024 * 1024)
                                throw new Exception("插件包太大（超过 20MB）");
                        }
                        in.close();
                        String name = queryDisplayName(uri);
                        final PluginManager.Staged staged =
                                core.pluginManager.stageFromBytes(bos.toByteArray(),
                                        "本地文件导入", name);
                        handler.post(new Runnable() {
                            public void run() { confirmInstall(staged); }
                        });
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            public void run() {
                                toast("导入插件失败：" + e.getMessage());
                            }
                        });
                    }
                }
            }).start();
        } else if (requestCode == REQ_ASTRBOT_EXPORT) {
            try {
                OutputStream out = getContentResolver().openOutputStream(uri);
                out.write(pendingAstrBotExport.getBytes("UTF-8"));
                out.close();
                toast(pendingAstrBotSecrets
                        ? "AstrBot 配置已导出（含密钥，请妥善保管不要外发）"
                        : "AstrBot 配置已导出（密钥已脱敏）");
                showTab(7);
            } catch (Exception e) {
                toast("AstrBot 配置导出失败：" + e.getMessage());
            }
        } else if (requestCode == REQ_ASTRBOT_IMPORT) {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 10 * 1024 * 1024)
                        throw new Exception("文件太大（超过 10MB），不像配置文件");
                }
                in.close();
                String result = AstrBotIO.importAstrBot(core, bos.toString("UTF-8"));
                infoDialog("导入 AstrBot 配置", result);
                showTab(7);
            } catch (Exception e) {
                toast("AstrBot 配置导入失败：" + e.getMessage());
            }
        } else if (requestCode == REQ_IMPORT) {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                in.close();
                String result = core.importBackup(bos.toString("UTF-8"));
                applyThemeAnimated();
                if (core.cfgB("floatEnabled", false) && Settings.canDrawOverlays(this)
                        && !FloatService.running) startFloatService();
                infoDialog("导入备份", result);
            } catch (Exception e) {
                toast("备份导入失败：" + e.getMessage());
            }
        }
    }
}
