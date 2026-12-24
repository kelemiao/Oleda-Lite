package cn.oleda.find.resources;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 阻塞式下载、校验这类一跑就是几秒到几分钟的活,专用的后台线程。
 *
 * <p>原来它们用 {@code CompletableFuture.supplyAsync/runAsync} 不带线程池的写法,跑在
 * {@code ForkJoinPool.commonPool()} 上。公共池只有「核数 - 1」条线程,是并行流和别的短任务共用的
 * (内嵌 Baritone 的区块扫描也靠它):一条线程被下载占住,别的并行任务就少一条,核少的机器上等于全没。
 * 这里是按需新建、空闲自动退出的守护线程,不设线程数上限(同时进行的下载本来也就两三个)。
 */
public final class BlockingIo {
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final ExecutorService POOL = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "Oleda-blocking-io-" + SEQUENCE.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });

    private BlockingIo() {}

    /** 给 {@code CompletableFuture} 的 {@code *Async} 用,代替「不传线程池」的写法。 */
    public static Executor pool() {
        return POOL;
    }
}
