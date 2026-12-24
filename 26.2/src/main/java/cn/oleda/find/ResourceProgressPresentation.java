package cn.oleda.find;

import cn.oleda.find.resources.ResourceDownloadCache;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Presents already-reported resource work without inventing progress. Fast real stages
 * are queued briefly so users can see verification, decryption, and application steps.
 */
final class ResourceProgressPresentation {
    static final long MIN_VISIBLE_NANOS = TimeUnit.MILLISECONDS.toNanos(300);
    /**
     * 2026-12-13 用户反馈「资源校验慢」:完成态原来停 4 秒。活已经干完,卡片还挂着,就是用户看到的
     * 「慢」;完成通知随后照常弹出,这里不用停那么久。
     */
    static final long READY_HOLD_NANOS = TimeUnit.MILLISECONDS.toNanos(1_500);
    private static final Pattern LIVE_ITEM_COUNT = Pattern.compile("\\s*·\\s*\\d+\\s*项\\s*$");

    private final long minVisibleNanos;
    private final long readyHoldNanos;
    private final ArrayDeque<ResourceDownloadCache.Progress> queued = new ArrayDeque<>();
    private ResourceDownloadCache.Progress visible;
    private long visibleAt;
    private long readyAt;

    ResourceProgressPresentation() {
        this(MIN_VISIBLE_NANOS, READY_HOLD_NANOS);
    }

    ResourceProgressPresentation(long minVisibleNanos, long readyHoldNanos) {
        if (minVisibleNanos < 0 || readyHoldNanos < 0) {
            throw new IllegalArgumentException("negative presentation timing");
        }
        this.minVisibleNanos = minVisibleNanos;
        this.readyHoldNanos = readyHoldNanos;
    }

    synchronized void reset() {
        queued.clear();
        visible = null;
        visibleAt = 0;
        readyAt = 0;
    }

    synchronized void offer(ResourceDownloadCache.Progress next, long now) {
        if (next == null) return;
        if (visible != null && sameStep(visible, next)) {
            visible = next;
            return;
        }
        if (visible == null || queued.isEmpty() && now - visibleAt >= minVisibleNanos) {
            show(next, now);
            return;
        }
        if (!queued.isEmpty() && sameStep(queued.peekLast(), next)) queued.removeLast();
        if (!sameStep(visible, next)) queued.addLast(next);
    }

    synchronized ResourceDownloadCache.Progress visible(long now) {
        if (visible == null) return null;
        if (!queued.isEmpty() && now - visibleAt >= minVisibleNanos) {
            show(queued.removeFirst(), now);
        }
        if (visible.stage() == ResourceDownloadCache.Stage.READY
                && readyAt > 0 && now - readyAt >= readyHoldNanos) return null;
        return visible;
    }

    /** True while a reported step is still on screen or waiting in the queue. */
    synchronized boolean presenting(long now) {
        return visible(now) != null;
    }

    private void show(ResourceDownloadCache.Progress next, long now) {
        visible = next;
        visibleAt = now;
        readyAt = next.stage() == ResourceDownloadCache.Stage.READY ? now : 0;
    }

    private static boolean sameStep(ResourceDownloadCache.Progress left,
                                    ResourceDownloadCache.Progress right) {
        return left.stage() == right.stage()
                && Objects.equals(stepName(left.task()), stepName(right.task()))
                && Objects.equals(left.source(), right.source());
    }

    private static String stepName(String task) {
        if (task == null) return "";
        return LIVE_ITEM_COUNT.matcher(task).replaceFirst("");
    }
}
