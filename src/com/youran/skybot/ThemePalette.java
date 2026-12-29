package com.youran.skybot;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/**
 * 全局主题变量：浅色 / 深色 / 跟随系统三档，外加五种主题色。
 * MainActivity 五页、抽屉、启动页、弹窗和悬浮窗菜单共用同一份调色板，
 * 切换时整棵视图按新变量重绘，不靠简单反色：
 * 深色用深海军蓝分层底色、抬升卡片面和提亮的强调文字色，保证对比度。
 *
 * 持久化键：themeMode = light / dark / system。
 * 旧版只有 darkMode 布尔开关，首次读取时迁移：开过深色 -> dark，没开过 -> light，
 * 不改变老用户已经选好的样子；之后每次切换三档都会同步写回 darkMode 兼容旧逻辑。
 */
public class ThemePalette {
    public static final String MODE_LIGHT = "light";
    public static final String MODE_DARK = "dark";
    public static final String MODE_SYSTEM = "system";

    public String mode = MODE_LIGHT;
    public boolean dark = false;

    public int accent;       // 主按钮 / 选中面
    public int accentText;   // 强调文字（深色下提亮，保证可读）
    public int accentSoft;   // 强调浅底（图标托、次按钮、选中导航）
    public int ink;          // 主文字
    public int muted;        // 次要文字
    public int line;         // 描边 / 分隔
    public int card;         // 卡片面
    public int inputBg;      // 输入框底
    public int bg1, bg2;     // 页面渐变底
    public int navBg;        // 底部导航底
    public int drawerBg;     // 抽屉底
    public int hint;         // 输入框提示文字
    public int success, successBg;
    public int warn, warnBg;
    public int danger, dangerBg;
    public int plan, planBg;
    public int grayBg;
    public int noticeBg, noticeText;
    public int logText;

    /** 当前三档选择（带旧 darkMode 迁移）。 */
    public static String modeOf(Core core) {
        String m = core.cfg("themeMode", "");
        if (MODE_LIGHT.equals(m) || MODE_DARK.equals(m) || MODE_SYSTEM.equals(m)) return m;
        return core.cfgB("darkMode", false) ? MODE_DARK : MODE_LIGHT;
    }

    public static String modeLabel(String mode) {
        if (MODE_DARK.equals(mode)) return "深色";
        if (MODE_SYSTEM.equals(mode)) return "跟随系统";
        return "浅色";
    }

    /** 系统当前是否深色（读 Configuration uiMode）。 */
    public static boolean systemDark(Context ctx) {
        int night = ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean resolveDark(Context ctx, Core core) {
        String m = modeOf(core);
        if (MODE_DARK.equals(m)) return true;
        if (MODE_SYSTEM.equals(m)) return systemDark(ctx);
        return false;
    }

    /** 保存三档选择，并同步旧 darkMode 布尔（存解析后的深浅）。 */
    public static void saveMode(Context ctx, Core core, String mode) {
        core.setCfg("themeMode", mode);
        core.setCfgB("darkMode", resolveDark(ctx, core));
    }

    public static ThemePalette load(Context ctx, Core core) {
        ThemePalette p = new ThemePalette();
        p.mode = modeOf(core);
        p.dark = resolveDark(ctx, core);
        String theme = core.cfg("themeColor", "blue");
        // 每种主题色：浅色 accent / accentText / accentSoft / bg1 / bg2，
        // 深色 accent（略提亮）/ accentText（明显提亮做文字）/ accentSoft（深色托底）
        int[] light, darkSet;
        if ("purple".equals(theme)) {
            light = new int[]{0xFF7B6CF0, 0xFF5546C9, 0xFFECE9FF, 0xFFE6E2FF, 0xFFF3F1FF};
            darkSet = new int[]{0xFF8B7CF5, 0xFFC2BAFF, 0xFF2C2752};
        } else if ("pink".equals(theme)) {
            light = new int[]{0xFFFF8FB3, 0xFFC93A68, 0xFFFFE7EF, 0xFFFFE0EA, 0xFFFFF2F6};
            darkSet = new int[]{0xFFFF9DBD, 0xFFFFB9CE, 0xFF472636};
        } else if ("green".equals(theme)) {
            light = new int[]{0xFF1FA98A, 0xFF0E7A5F, 0xFFDFF7EF, 0xFFD8F5EC, 0xFFEFFAF6};
            darkSet = new int[]{0xFF2FBF9B, 0xFF6FE3C1, 0xFF173D33};
        } else if ("orange".equals(theme)) {
            light = new int[]{0xFFF08A24, 0xFFB85E04, 0xFFFFF0DD, 0xFFFFE8CF, 0xFFFFF7EC};
            darkSet = new int[]{0xFFFF9F43, 0xFFFFC27A, 0xFF453016};
        } else {
            light = new int[]{0xFF2F8CFF, 0xFF0F6CBD, 0xFFE0EFFF, 0xFFDBEAFE, 0xFFEAF4FF}; // 预览浅蓝
            darkSet = new int[]{0xFF4DA3FF, 0xFF8CCBFF, 0xFF14365E}; // 预览深蓝
        }
        if (p.dark) {
            p.accent = darkSet[0];
            p.accentText = darkSet[1];
            p.accentSoft = darkSet[2];
            p.bg1 = 0xFF07182E;
            p.bg2 = 0xFF0A213D;
            p.card = 0xFF0E2747;
            p.inputBg = 0xFF0A213D;
            p.ink = 0xFFE6F2FF;
            p.muted = 0xFF9DBFDD;
            p.line = 0xFF1D4068;
            p.navBg = 0xF20E1F30;
            p.drawerBg = 0xFF0A213D;
            p.hint = 0xFF7E9BB5;
            p.success = 0xFF4ADE9C; p.successBg = 0xFF14352A;
            p.warn = 0xFFF2C14E;    p.warnBg = 0xFF3A3016;
            p.danger = 0xFFFF9A94;  p.dangerBg = 0xFF3D2327;
            p.plan = 0xFFC2BAFF;    p.planBg = 0xFF2A2450;
            p.grayBg = 0xFF22364C;
            p.noticeBg = 0xFF3A3016; p.noticeText = 0xFFF0DFA3;
            p.logText = 0xFFC4DAEE;
        } else {
            p.accent = light[0];
            p.accentText = light[1];
            p.accentSoft = light[2];
            p.bg1 = light[3];
            p.bg2 = light[4];
            p.card = Color.WHITE;
            p.inputBg = 0xFFF0F7FF;
            p.ink = 0xFF0F2A4A;
            p.muted = 0xFF5B7A9E;
            p.line = 0xFFD6E7FA;
            p.navBg = 0xF2FFFFFF;
            p.drawerBg = 0xFFF0F7FF;
            p.hint = 0xFF8AA9C2;
            p.success = 0xFF0E7A45; p.successBg = 0xFFE2F5EA;
            p.warn = 0xFF8A5F00;    p.warnBg = 0xFFFFF1D6;
            p.danger = 0xFFB3261E;  p.dangerBg = 0xFFFFE7E4;
            p.plan = 0xFF5B3FC4;    p.planBg = 0xFFF1EAFF;
            p.grayBg = 0xFFEEF2F6;
            p.noticeBg = 0xFFFFF7E0; p.noticeText = 0xFF7A5B00;
            p.logText = 0xFF33536E;
        }
        return p;
    }
}
