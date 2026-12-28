package com.youran.skybot.api;

/**
 * 一条来自 QQ / 微信的消息事件。插件 API v1。
 * senderId 是平台内的发送者标识（QQ 号或微信 iLink 用户 ID），
 * groupId 仅 QQ 群聊时有值，其余为 0。
 */
public final class MessageEvent {
    public final String platform;   // "qq" 或 "wechat"
    public final String chatType;   // "private" 或 "group"
    public final String senderId;
    public final long groupId;
    public final String text;
    public final long timestampMs;
    public final String botId;    // 哪个机器人收到的（多机器人隔离）
    public final String botName;

    public MessageEvent(String platform, String chatType, String senderId,
                        long groupId, String text, long timestampMs) {
        this.platform = platform;
        this.chatType = chatType;
        this.senderId = senderId;
        this.groupId = groupId;
        this.text = text;
        this.timestampMs = timestampMs;
        this.botId = "";
        this.botName = "";
    }
    public MessageEvent(String platform, String chatType, String senderId,
                        long groupId, String text, long timestampMs,
                        String botId, String botName) {
        this.platform = platform;
        this.chatType = chatType;
        this.senderId = senderId;
        this.groupId = groupId;
        this.text = text;
        this.timestampMs = timestampMs;
        this.botId = botId == null ? "" : botId;
        this.botName = botName == null ? "" : botName;
    }

    public boolean isGroup() { return "group".equals(chatType); }
    public boolean isPrivate() { return !"group".equals(chatType); }
}
