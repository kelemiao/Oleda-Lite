package cn.oleda.find;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiHttpResponseLimitTest {
    private static final class Subscription implements Flow.Subscription {
        boolean cancelled;
        public void request(long count) {}
        public void cancel() { cancelled = true; }
    }

    @Test void normalUtf8CanSpanNetworkChunks() {
        var subscriber = new ApiHttp.LimitedJsonSubscriber(6);
        var subscription = new Subscription();
        subscriber.onSubscribe(subscription);
        byte[] bytes = "\u4e2d\u6587".getBytes(StandardCharsets.UTF_8);
        subscriber.onNext(List.of(ByteBuffer.wrap(bytes, 0, 2)));
        subscriber.onNext(List.of(ByteBuffer.wrap(bytes, 2, 4)));
        subscriber.onComplete();
        assertEquals("\u4e2d\u6587", subscriber.getBody().toCompletableFuture().join());
        assertFalse(subscription.cancelled);
    }

    @Test void chunkedOversizedResponseCancelsBeforeBufferingTheBatch() {
        var subscriber = new ApiHttp.LimitedJsonSubscriber(6);
        var subscription = new Subscription();
        subscriber.onSubscribe(subscription);
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[4])));
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[2]), ByteBuffer.wrap(new byte[1])));
        subscriber.onComplete();
        assertTrue(subscription.cancelled);
        var failure = assertThrows(CompletionException.class,
                () -> subscriber.getBody().toCompletableFuture().join());
        assertInstanceOf(java.io.IOException.class, failure.getCause());
    }
}
