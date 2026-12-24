package cn.oleda.find;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * 本 mod 所有对外 HTTP 的统一入口（2026-09-25 故障后加固）。
 *
 * <h2>为什么要单独抽一层</h2>
 * 现场：进服后一直 {@code 取参未成功(网络异常)}，点位包因此没下发、点位选择界面的机器列表是空的。
 * 排查到的硬事实：**服务端一个包都没收到**；同一台机器 curl 通、独立 Java 探针（同款 HttpClient）也通。
 * 也就是说「请求根本没离开 JVM」，而原来的代码把异常整个吞掉、只回一个 status=-1，
 * 连失败在 DNS 还是连接还是代理都看不出来。
 *
 * <h2>这一层做三件事</h2>
 * <ol>
 *   <li><b>显式禁用系统代理</b>：接口都是公网直连，走系统代理只会多一个故障面
 *       （Windows 上某些 VPN/加速器会改系统代理，Java 的默认 {@link ProxySelector} 会读它，
 *        而 curl 不读 —— 这正好能解释「curl 通、Java 不通」）。</li>
 *   <li><b>失败自动回退重试一次</b>：换一条**全新**的连接路径（新客户端 + HTTP/1.1），
 *       覆盖「共享连接池/HTTP2 协商被污染」这一类。</li>
 *   <li><b>把真实异常打出来</b>：URL、异常类、消息、cause 全打，下次复现不用再猜。</li>
 * </ol>
 */
public final class ApiHttp {

    static final int MAX_JSON_RESPONSE_BYTES = 4 * 1024 * 1024;

    /** 一律不走代理（见类注释第 1 条）。 */
    private static final ProxySelector NO_PROXY = new ProxySelector() {
        @Override
        public List<Proxy> select(URI uri) {
            return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException e) {
            // 不重试代理：我们根本没配代理
        }
    };

	/** 主用客户端。
	 *  ⚠ 2026-10-16 实测根因:**必须强制 HTTP/1.1**。JDK HttpClient 默认优先 HTTP/2,对
	 *  {@code http://} 会尝试 h2c 明文升级(带 {@code Upgrade} / {@code HTTP2-Settings} 头);
	 *  本服务端(或前一层转发)对这种连接直接 reset,客户端表现为
	 *  {@code java.io.IOException: HTTP/1.1 header parser received no bytes}。
	 *  curl 默认不带升级头,所以一直通 —— 这正是「curl 通、游戏不通」的原因。
	 *  对照实验(tools 里复现过):HTTP/2 优先必失败,强制 HTTP/1.1 必成功。
	 *  另:直接调 {@code HTTP.sendAsync} 的调用方(如 TownApi / FastArrivalClient)不走
	 *  postJson 的回落重试;新增接口一律走 postJson。 */
	private static final HttpClient PRIMARY = build(true);

    /** 回退客户端只为一次重试而建,用完就关。关闭会等在途请求结束,
     *  所以不放在 HttpClient 自己的回调线程里做,交给这个小线程池。 */
    private static final java.util.concurrent.ExecutorService CLOSER =
            java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "Oleda-http-close");
                thread.setDaemon(true);
                return thread;
            });

    private ApiHttp() {}

    private static HttpClient build(boolean forceHttp11) {
        HttpClient.Builder b = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .proxy(NO_PROXY);
        if (forceHttp11) {
            b.version(HttpClient.Version.HTTP_1_1);
        }
        return b.build();
    }

    /** 给各调用方复用同一个主客户端（别再各建一个）。 */
    public static HttpClient primary() {
        return PRIMARY;
    }

    /** Bound metadata responses while streaming, including responses without Content-Length. */
    public static HttpResponse.BodyHandler<String> jsonBodyHandler() {
        return response -> new LimitedJsonSubscriber(MAX_JSON_RESPONSE_BYTES);
    }

    static final class LimitedJsonSubscriber implements HttpResponse.BodySubscriber<String> {
        private final HttpResponse.BodySubscriber<String> delegate =
                HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        private final int limit;
        private Flow.Subscription subscription;
        private long received;
        private boolean complete;

        LimitedJsonSubscriber(int limit) { this.limit = limit; }

        @Override public CompletionStage<String> getBody() { return delegate.getBody(); }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            delegate.onSubscribe(value);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            if (complete) return;
            for (ByteBuffer buffer : buffers) {
                received += buffer.remaining();
                if (received > limit) {
                    complete = true;
                    subscription.cancel();
                    delegate.onError(new IOException("API metadata response exceeds byte limit"));
                    return;
                }
            }
            delegate.onNext(buffers);
        }
        @Override public void onError(Throwable error) {
            if (!complete) { complete = true; delegate.onError(error); }
        }
        @Override public void onComplete() {
            if (!complete) { complete = true; delegate.onComplete(); }
        }
    }

    /** 响应回调：status &lt; 0 表示这次尝试压根没拿到响应（异常已打过日志）。 */
    public interface RespHandler {
        void accept(int status, String body);
    }

    /** 带 URL 的便捷 POST（Content-Type: application/json）。 */
    public static void postJson(String url, String jsonBody, String what, RespHandler handler) {
        postJson(url, jsonBody, what, Duration.ofSeconds(15), handler);
    }

    /**
     * POST with an endpoint-specific response timeout. Some authenticated
     * package endpoints assemble a large archive before sending headers, so
     * they must not inherit the short session timeout.
     */
    public static void postJson(String url, String jsonBody, String what, Duration timeout,
            RespHandler handler) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            System.out.println("[Oleda][http] URL 非法(" + what + "): \"" + url + "\" → " + e.getMessage());
            handler.accept(-1, "");
            return;
        }
        send(PRIMARY, uri, jsonBody, what, timeout, (status, err, resp) -> {
            if (status >= 0) {
                handler.accept(status, resp);
                return;
            }
            System.out.println("[Oleda][http] 首次失败(" + what + " " + url + "): " + err
                    + " → 换 HTTP/1.1 新连接重试一次");
            HttpClient fallback = build(true);
            send(fallback, uri, jsonBody, what, timeout, (status2, err2, resp2) -> {
                if (status2 < 0) {
                    System.out.println("[Oleda][http] 回退也失败(" + what + " " + url + "): " + err2);
                }
                try {
                    handler.accept(status2, resp2);
                } finally {
                    CLOSER.execute(fallback::close);
                }
            });
        });
    }

    private interface RawHandler {
        void accept(int status, String err, String body);
    }

    private static void send(HttpClient client, URI uri, String jsonBody, String what, Duration timeout,
            RawHandler handler) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(uri)
                    .timeout(timeout == null ? Duration.ofSeconds(15) : timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();
        } catch (IllegalArgumentException e) {
            handler.accept(-1, e.getClass().getSimpleName() + ": " + e.getMessage(), "");
            return;
        }
        client.sendAsync(request, jsonBodyHandler()).whenComplete((response, error) -> {
            if (error != null || response == null) {
                handler.accept(-1, describe(error), "");
                return;
            }
            handler.accept(response.statusCode(), null, response.body());
        });
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "response=null";
        }
        StringBuilder sb = new StringBuilder(t.getClass().getName()).append(": ").append(t.getMessage());
        for (Throwable c = t.getCause(); c != null; c = c.getCause()) {
            sb.append("  ← ").append(c.getClass().getName()).append(": ").append(c.getMessage());
        }
        return sb.toString();
    }

}
