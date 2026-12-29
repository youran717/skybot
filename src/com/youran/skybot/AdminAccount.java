package com.youran.skybot;

import android.util.Base64;

import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 本机管理员账号：只存在这台手机上，不是云账号，不上传任何服务器。
 * 密码只存 PBKDF2-HmacSHA256 加盐哈希（随机盐 + 足够迭代），不存明文；
 * 备份导出/导入会排除 admin* 键，哈希不会随备份泄露或被覆盖。
 * 忘记密码没有找回通道：只能清除 App 数据重新设置，
 * 配置可用之前导出的备份在重设账号后导入恢复。
 */
public class AdminAccount {
    static final int ITERATIONS = 120000;
    static final int SALT_BYTES = 16;
    static final int KEY_BITS = 256;

    public static boolean hasAccount(Core core) {
        return core.cfg("adminUser", "").length() > 0
                && core.cfg("adminHash", "").length() > 0
                && core.cfg("adminSalt", "").length() > 0;
    }

    public static String username(Core core) {
        return core.cfg("adminUser", "");
    }

    public static boolean firstFlowDone(Core core) {
        return core.cfgB("firstFlowDone", false) && hasAccount(core);
    }

    public static boolean appLockOn(Core core) {
        return core.cfgB("appLockOn", false) && hasAccount(core);
    }

    /** 创建账号并标记首次流程完成。调用前先 validate。 */
    public static boolean create(Core core, String user, String password) {
        if (!storePassword(core, password)) return false;
        core.setCfgCommit("adminUser", user.trim());
        core.setCfgBCommit("introSeen", true);
        core.setCfgBCommit("firstFlowDone", true);
        return true;
    }

    /** AstrBot 式：固定用户名 skybot；没账号时生成随机初始密码，
     * 返回明文给调用方打日志，登录后必须改密。已有账号返回空串，
     * 用户名统一迁到 skybot（密码不变）。 */
    public static String ensureInitial(Core core) {
        if (hasAccount(core)) {
            if (!"skybot".equals(username(core)))
                core.setCfgCommit("adminUser", "skybot");
            return "";
        }
        String chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789";
        SecureRandom rnd = new SecureRandom();
        StringBuilder pw = new StringBuilder();
        for (int i = 0; i < 12; i++)
            pw.append(chars.charAt(rnd.nextInt(chars.length())));
        if (!storePassword(core, pw.toString())) return "";
        core.setCfgCommit("adminUser", "skybot");
        core.setCfgBCommit("mustChangePassword", true);
        core.setCfgBCommit("firstFlowDone", true);
        return pw.toString();
    }

    public static boolean mustChangePassword(Core core) {
        return core.cfgB("mustChangePassword", false);
    }

    /** 长会话：登录一次 30 天内冷启动免登录。 */
    public static void startSession(Core core) {
        core.setCfgCommit("sessionUntil",
                String.valueOf(System.currentTimeMillis() + 30L * 24 * 3600 * 1000));
    }

    public static boolean sessionValid(Core core) {
        try {
            return Long.parseLong(core.cfg("sessionUntil", "0"))
                    > System.currentTimeMillis();
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean changePassword(Core core, String newPassword) {
        boolean ok = storePassword(core, newPassword);
        if (ok) core.setCfgBCommit("mustChangePassword", false);
        return ok;
    }

    static boolean storePassword(Core core, String password) {
        try {
            byte[] salt = new byte[SALT_BYTES];
            new SecureRandom().nextBytes(salt);
            byte[] hash = pbkdf2(password, salt, ITERATIONS);
            core.setCfgCommit("adminSalt", Base64.encodeToString(salt, Base64.NO_WRAP));
            core.setCfgCommit("adminHash", Base64.encodeToString(hash, Base64.NO_WRAP));
            core.setCfgCommit("adminIter", String.valueOf(ITERATIONS));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean verify(Core core, String user, String password) {
        try {
            if (!hasAccount(core)) return false;
            if (user != null && !username(core).equals(user.trim())) return false;
            byte[] salt = Base64.decode(core.cfg("adminSalt", ""), Base64.NO_WRAP);
            byte[] expected = Base64.decode(core.cfg("adminHash", ""), Base64.NO_WRAP);
            int iter = core.cfgI("adminIter", ITERATIONS);
            if (iter < 10000) iter = ITERATIONS;
            byte[] actual = pbkdf2(password, salt, iter);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    static byte[] pbkdf2(String password, byte[] salt, int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS);
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return f.generateSecret(spec).getEncoded();
    }

    /** 返回错误提示，null 表示可用。 */
    public static String validateUsername(String user) {
        String u = user == null ? "" : user.trim();
        if (u.length() < 2) return "用户名至少 2 个字符";
        if (u.length() > 20) return "用户名最多 20 个字符";
        if (u.contains(" ") || u.contains("\t")) return "用户名不能带空格";
        return null;
    }

    public static String validatePassword(String user, String password) {
        if (password == null || password.length() < 8) return "密码至少 8 位";
        if (password.length() > 64) return "密码最多 64 位";
        if (user != null && password.equalsIgnoreCase(user.trim()))
            return "密码不能和用户名相同";
        boolean allSame = true;
        for (int i = 1; i < password.length(); i++)
            if (password.charAt(i) != password.charAt(0)) allSame = false;
        if (allSame) return "密码不能全是同一个字符";
        return null;
    }

    /** 强度 0-4：长度、大小写、数字、符号综合。 */
    public static int strength(String password) {
        if (password == null || password.length() == 0) return 0;
        int score = 0;
        if (password.length() >= 8) score++;
        if (password.length() >= 12) score++;
        boolean lower = false, upper = false, digit = false, symbol = false;
        for (char c : password.toCharArray()) {
            if (Character.isLowerCase(c)) lower = true;
            else if (Character.isUpperCase(c)) upper = true;
            else if (Character.isDigit(c)) digit = true;
            else symbol = true;
        }
        int classes = (lower ? 1 : 0) + (upper ? 1 : 0) + (digit ? 1 : 0) + (symbol ? 1 : 0);
        if (classes >= 2) score++;
        if (classes >= 3) score++;
        return Math.min(4, score);
    }

    public static String strengthLabel(int score) {
        if (score <= 1) return "弱";
        if (score == 2) return "中";
        if (score == 3) return "强";
        return "很强";
    }
}
