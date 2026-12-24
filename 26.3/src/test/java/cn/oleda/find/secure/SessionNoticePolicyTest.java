package cn.oleda.find.secure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 进服后「服务器校验」提示的去留(2026-12-19 主人:默认不弹,超过 60 秒未授权才提示授权失败)。 */
class SessionNoticePolicyTest {
    private static final long JOINED = 1_000_000L;
    private static final long TIMEOUT = SessionNoticePolicy.AUTHORIZATION_TIMEOUT_MS;

    @Test
    void authorizationFailureIsRaisedOnceSixtySecondsAfterJoining() {
        assertEquals(60_000L, TIMEOUT);
        SessionNoticePolicy policy = new SessionNoticePolicy();
        assertFalse(policy.failureDue(JOINED), "刚进服不提示");
        assertFalse(policy.failureDue(JOINED + TIMEOUT - 1));
        assertTrue(policy.failureDue(JOINED + TIMEOUT), "满 60 秒提示一次");
        assertFalse(policy.failureDue(JOINED + 5 * TIMEOUT), "同一次连接不重复");
    }

    @Test
    void theClockStartsOnTheFirstTickInTheWorld() {
        // 计时从进服后第一次 tick 算起,不是从进程启动:第一次调用只负责开始计时,不提示。
        SessionNoticePolicy policy = new SessionNoticePolicy();
        long joinedLate = JOINED + 10 * TIMEOUT;
        assertFalse(policy.failureDue(joinedLate));
        assertFalse(policy.failureDue(joinedLate + TIMEOUT - 1));
        assertTrue(policy.failureDue(joinedLate + TIMEOUT));
    }

    @Test
    void authorizationOrLeavingRestartsTheClockForTheNextConnection() {
        SessionNoticePolicy policy = new SessionNoticePolicy();
        assertFalse(policy.failureDue(JOINED));
        assertTrue(policy.failureDue(JOINED + TIMEOUT), "这次连接里提示过一次");
        policy.reset(); // 授权成功 / 离开世界
        assertFalse(policy.failureDue(JOINED + TIMEOUT + 5), "下一次连接重新计时");
        assertFalse(policy.failureDue(JOINED + 2 * TIMEOUT + 4));
        assertTrue(policy.failureDue(JOINED + 2 * TIMEOUT + 5), "重新满 60 秒才再提示");
    }

    @Test
    void registrationSuccessIsShownForTheFirstInstallOrWhenTheSettingIsOn() {
        assertTrue(SessionNoticePolicy.showRegistrationSuccess(false, true), "第一次安装那次连接成功要显示");
        assertTrue(SessionNoticePolicy.showRegistrationSuccess(true, false), "设置打开了每次都显示");
        assertFalse(SessionNoticePolicy.showRegistrationSuccess(false, false), "其余情况不弹");
    }
}
