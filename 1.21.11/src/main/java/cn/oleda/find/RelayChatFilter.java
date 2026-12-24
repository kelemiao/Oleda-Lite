package cn.oleda.find;

import java.util.regex.Pattern;

/**
 * Suppresses the server-side private-chat messages emitted by a relay teleport.
 *
 * <p>The relay protocol itself is intentionally observed before this filter runs:
 * hiding an invite must never prevent the client from consuming it and sending
 * {@code /tpaccept}.  The server also emits success receipts after the invite;
 * those arrive after the accept gate has been consumed, so this filter owns its
 * own short-lived window instead of piggy-backing on the accept gate.
 */
final class RelayChatFilter {
    private static final long ACCEPT_GRACE_MS = 30_000L;

    private static final Pattern INVITE = Pattern.compile(
            "邀你传送到|邀请你传送到|让你传送到|请求你传送到|请求传送到你"
                    + "|请求来到你身边|想(?:要)?(?:传送到|传送至)你|申请(?:传送到|传送至)你"
                    + "|has requested to teleport to you|wants? to teleport to you"
                    + "|requests? to teleport to you|wants? you to teleport to"
                    + "|asks? you to teleport to|has asked you to teleport to",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern RECEIPT = Pattern.compile(
            "已(?:邀请|请求|接受|拒绝|取消|收到|同意|传送|回|到达|向|自动)"
                    + "|未能传送到|没有找到有效的传送请求"
                    + "|You\\s+(?:have\\s+)?(?:requested|invited|accepted|teleported|denied|cancelled)\\b",
            Pattern.CASE_INSENSITIVE);

    private long until;

    void begin(long now, long windowMs) {
        until = Math.max(until, now + Math.max(1_000L, windowMs));
    }

    void accepted(long now, String botName) {
        if (botName != null && !botName.isBlank()) {
            until = Math.max(until, now + ACCEPT_GRACE_MS);
        }
    }

    void clear() {
        until = 0L;
    }

    boolean active(long now) {
        return now < until;
    }

    boolean suppress(String text, long now) {
        if (text == null || !active(now)) return false;
        String compact = text.replace("≡", "").replace("»", "").replace("✔", "").trim();
        if (!looksLikeServerAction(compact)) return false;
        return INVITE.matcher(compact).find()
                || RECEIPT.matcher(compact).find()
                || compact.contains("60 秒内有效") && compact.contains("传送");
    }

    private static boolean looksLikeServerAction(String text) {
        return text.startsWith("已")
                || text.contains("TSL")
                || text.contains("[TSL]")
                || text.contains("的传送请求")
                || text.contains("60 秒内有效") && text.contains("传送");
    }
}
