/* HTTP 正文边界。在交给 UTF-8 解码器和 XML 解析器前按接收的字节计数。 */
package researchradar;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** 论文页最多接收 4 MiB，超过预算立即取消订阅，包含分块传输的响应。 */
final class LimitedAtomBody implements HttpResponse.BodySubscriber<String> {
    /** 委托 JDK 解码完整正文并完成 future，适配器只管理尺寸。 */
    private final HttpResponse.BodySubscriber<String> text = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
    private long remaining = 4L * 1024 * 1024;
    /** 保存订阅句柄，以便超限时关闭网络读取。 */
    private Flow.Subscription subscription;

    /** 传输层等待的同一个完成信号包含正文或超限异常。 */
    @Override public CompletionStage<String> getBody() { return text.getBody(); }
    @Override public void onSubscribe(Flow.Subscription value) {
        subscription = value;
        text.onSubscribe(value);
    }
    /** 一个回调含多个缓冲区，只在整组都处于预算内时转交解码器。 */
    @Override public void onNext(List<ByteBuffer> buffers) {
        for (var buffer : buffers) remaining -= buffer.remaining();
        if (remaining < 0) {
            subscription.cancel();
            text.onError(new IOException("arXiv Atom 正文超过 4 MiB"));
        } else text.onNext(buffers);
    }
    @Override public void onError(Throwable failure) { text.onError(failure); }
    @Override public void onComplete() { text.onComplete(); }
}
