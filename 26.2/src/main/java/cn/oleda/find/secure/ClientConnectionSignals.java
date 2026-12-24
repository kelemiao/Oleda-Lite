package cn.oleda.find.secure;

import java.util.Objects;
import java.util.regex.Pattern;

/** Canonical bot connection signals and a single short-lived nonce awaiting enrollment. */
final class ClientConnectionSignals {
    private static final long PENDING_MS = 15_000L;
    private static final long DEDUP_MS = 30_000L;
    private static final Pattern WHISPER = Pattern.compile(
            "^(?:\\[[^\\]\\r\\n]{1,32}\\]\\s*)?([A-Za-z0-9_]{1,16})\\s+悄悄地对你说\\s*[:：]\\s*(.+)$");
    private static final Pattern ARROW_WHISPER = Pattern.compile(
            "^\\[([A-Za-z0-9_]{1,16})\\s*[➥→]\\s*([A-Za-z0-9_]{1,16})\\]\\s*(.+)$");
    private static final Pattern DETECTION = Pattern.compile("^正在检测客户端\\s+([A-Za-z0-9_-]{22})$");
    private static final Pattern TASK = Pattern.compile(
            "^正在同步飞行任务\\s+([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$");
    record Signal(boolean detection, String code, String sender) {}
    private record Pending(String code, String player, String uuid, long until) {}
    private Pending pending;
    private String lastSentCode = "";
    private long lastSentAt;

    static Signal parse(String text, String senderName, String[] roster, String recipientName) {
        if (text == null) return null;
        String body = text.trim();
        String sender = senderName;
        var arrow = ARROW_WHISPER.matcher(body);
        var whisper = WHISPER.matcher(body);
        if (arrow.matches()) {
            if (sender != null && !sender.equalsIgnoreCase(arrow.group(1))) return null;
            if (recipientName != null && !recipientName.equalsIgnoreCase(arrow.group(2))) return null;
            sender = arrow.group(1);
            body = arrow.group(3);
        } else if (whisper.matches()) {
            if (sender != null && !sender.equalsIgnoreCase(whisper.group(1))) return null;
            sender = whisper.group(1);
            body = whisper.group(2);
        } else if (sender == null) return null;
        if (roster.length > 0 && !knownSender(sender, roster)) return null;
        var detection = DETECTION.matcher(body);
        if (detection.matches()) return new Signal(true, detection.group(1), sender);
        var task = TASK.matcher(body);
        return task.matches() ? new Signal(false, task.group(1), sender) : null;
    }

    static boolean knownSender(String sender, String[] roster) {
        if (sender == null) return false;
        for (String name : roster) if (name != null && name.equalsIgnoreCase(sender)) return true;
        return false;
    }

    synchronized void offer(String code, String player, String uuid, long now) {
        expire(now);
        if (code.equals(lastSentCode) && now - lastSentAt < DEDUP_MS) return;
        if (pending != null && code.equals(pending.code()) && Objects.equals(player, pending.player())
                && Objects.equals(uuid, pending.uuid())) return;
        pending = new Pending(code, player, uuid, now + PENDING_MS);
    }

    synchronized String take(String player, String uuid, boolean ready, long now) {
        expire(now);
        Pending next = pending;
        if (next == null) return null;
        if (!Objects.equals(player, next.player()) || !Objects.equals(uuid, next.uuid())) {
            pending = null;
            return null;
        }
        if (!ready) return null;
        pending = null;
        lastSentCode = next.code();
        lastSentAt = now;
        return next.code();
    }

    synchronized void expire(long now) {
        if (pending != null && now >= pending.until()) pending = null;
    }

    synchronized void clear() {
        pending = null;
        lastSentCode = "";
        lastSentAt = 0L;
    }
}
