package cn.oleda.find;

import cn.oleda.find.resources.ResourceDownloadCache;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ResourceProgressPresentationTest {
    private static final long STAGE = ResourceProgressPresentation.MIN_VISIBLE_NANOS;
    private static final long HOLD = ResourceProgressPresentation.READY_HOLD_NANOS;

    @Test
    void keepsEachReportedVerificationAndApplyStageVisible() {
        var presentation = new ResourceProgressPresentation(STAGE, HOLD);
        presentation.offer(progress(ResourceDownloadCache.Stage.DOWNLOADING, "下载资源包", 10), 0);
        presentation.offer(progress(ResourceDownloadCache.Stage.VERIFYING, "校验资源包与组件", 0), 10);
        presentation.offer(progress(ResourceDownloadCache.Stage.APPLYING, "解密结构与群系资源", 0), 20);
        presentation.offer(progress(ResourceDownloadCache.Stage.APPLYING, "解析结构坐标", 1), 30);
        presentation.offer(progress(ResourceDownloadCache.Stage.READY, "资源校验与应用完成", 1), 40);

        assertEquals("下载资源包", presentation.visible(STAGE - 1).task());
        assertEquals("校验资源包与组件", presentation.visible(STAGE).task());
        assertEquals("校验资源包与组件", presentation.visible(2 * STAGE - 1).task());
        assertEquals("解密结构与群系资源", presentation.visible(2 * STAGE).task());
        assertEquals("解析结构坐标", presentation.visible(3 * STAGE).task());
        assertEquals("资源校验与应用完成", presentation.visible(4 * STAGE).task());
        assertNotNull(presentation.visible(4 * STAGE + HOLD - 1));
        assertNull(presentation.visible(4 * STAGE + HOLD));
    }

    @Test
    void theDefaultCardDoesNotLingerOnceTheWorkIsDone() {
        // 2026-12-13 用户反馈「资源校验慢」:完成态默认停 1.5 秒(原来 4 秒),完成通知随后照常弹出。
        var presentation = new ResourceProgressPresentation();
        presentation.offer(progress(ResourceDownloadCache.Stage.READY, "资源校验与应用完成", 1), 100);

        assertNotNull(presentation.visible(100 + TimeUnit.MILLISECONDS.toNanos(1_499)));
        assertNull(presentation.visible(100 + TimeUnit.MILLISECONDS.toNanos(1_500)));
    }

    @Test
    void updatesLiveBytesWithoutQueueingEveryChunk() {
        var presentation = new ResourceProgressPresentation(STAGE, HOLD);
        presentation.offer(progress(ResourceDownloadCache.Stage.DOWNLOADING, "下载资源包", 10), 0);
        presentation.offer(progress(ResourceDownloadCache.Stage.DOWNLOADING, "下载资源包", 20), 1);

        assertEquals(20, presentation.visible(1).completed());
    }

    @Test
    void rapidStructureMilestonesUpdateTheVisibleStepInsteadOfBuildingABacklog() {
        var presentation = new ResourceProgressPresentation(STAGE, HOLD);
        presentation.offer(progress(ResourceDownloadCache.Stage.APPLYING, "解析结构坐标", 0), 0);
        for (int item = 1; item <= 800; item++) {
            presentation.offer(progress(ResourceDownloadCache.Stage.APPLYING,
                    "解析结构坐标 · " + item * 1024L + " 项", item), item);
        }

        assertEquals(800, presentation.visible(801).completed(),
                "live item counters are one step, not 800 separate stages");
    }

    private static ResourceDownloadCache.Progress progress(
            ResourceDownloadCache.Stage stage, String task, long completed) {
        return new ResourceDownloadCache.Progress(stage, "source", completed, 100, 0,
                ResourceDownloadCache.Unit.BYTES, task);
    }
}
