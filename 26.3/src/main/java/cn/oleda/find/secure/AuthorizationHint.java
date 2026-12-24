package cn.oleda.find.secure;

/** 等待服务器授权时给玩家看的文字(纯计算,便于单测)。 */
public final class AuthorizationHint {
    /** 武装后这么久还没拿到授权,才说明在等什么。 */
    static final long SLOW_MS = 10_000L;

    private AuthorizationHint() {
    }

    static boolean slow(long armedAtMs, long nowMs) {
        return armedAtMs != 0L && nowMs - armedAtMs >= SLOW_MS;
    }

    /**
     * 状态卡片上的一行。服务端 2026-12-13 起只认机器人私聊验证:bot 私信一枚码,mod 自动回传,
     * 回传通过就授权,不需要玩家移动或转动视角。通常一两秒就到,所以先只说「正在等待」;
     * 等了很久还没到(那条私信没送到或被屏蔽;服务端会按间隔重发)才说明在等私聊验证。
     * 还没武装(0)时永远只说在等待。
     */
    public static String waiting(long armedAtMs, long nowMs) {
        return slow(armedAtMs, nowMs)
                ? "正在等待机器人私聊验证，无需移动或转动视角" : "正在等待服务器授权";
    }

    /** 授权前就下单时的失败提示(同一个判断,两种说法)。 */
    public static String rejected(long armedAtMs, long nowMs) {
        return slow(armedAtMs, nowMs)
                ? "服务器正在等待机器人私聊验证，请稍候后再次使用"
                : "服务器正在授权，请稍候几秒后再次使用";
    }
}
