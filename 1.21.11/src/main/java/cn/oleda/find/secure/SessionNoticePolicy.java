package cn.oleda.find.secure;

/**
 * 进服后「服务器校验」提示的去留(2026-12-19 主人:「服务器校验弹窗不再显示(只在第一次游戏启动时连接成功显示,
 * 其余除非在设置中打开否则都不再显示),只有在超过60s未成功授权弹出授权失败提示」)。纯计算,便于单测。
 */
final class SessionNoticePolicy {
    /** 进服后这么久还没通过授权,才提示授权失败。 */
    static final long AUTHORIZATION_TIMEOUT_MS = 60_000L;
    static final String REGISTRATION_SUCCESS_TITLE = "服务器注册成功";
    static final String AUTHORIZATION_FAILURE_TITLE = "服务器授权失败";

    private long waitingSinceMs;
    private boolean failureNotified;

    /** 通过服务器授权时要不要弹「服务器注册成功」:设置打开了,或者是第一次安装的那一次。 */
    static boolean showRegistrationSuccess(boolean settingOn, boolean firstInstall) {
        return settingOn || firstInstall;
    }

    /** 进服后每个 tick 问一次「要不要提示授权失败」:第一次等满 60 秒才返回 true,之后这次连接里不再重复。 */
    synchronized boolean failureDue(long nowMs) {
        if (waitingSinceMs == 0L) waitingSinceMs = nowMs;
        if (failureNotified || nowMs - waitingSinceMs < AUTHORIZATION_TIMEOUT_MS) return false;
        failureNotified = true;
        return true;
    }

    /** 授权成功、换身份或离开世界:计时作废,下一次进服重新计。 */
    synchronized void reset() {
        waitingSinceMs = 0L;
        failureNotified = false;
    }
}
