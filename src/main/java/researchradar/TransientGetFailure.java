/* 传输层与重试层的契约：显式携带暂时故障及服务端的最短等待要求。 */
package researchradar;

import java.io.IOException;

/** 仅由 GET 客户端对指定状态码或超时构造。其他 IOException 沿用原失败路径。 */
final class TransientGetFailure extends IOException {
    /** 异常的序列化版本。 */
    private static final long serialVersionUID = 1L;
    /** HTTP 响应的 Retry-After 原值，连接或响应超时可缺失。 */
    final String retryAfter;

    /** @param message 可定位服务及故障的诊断
     * @param retryAfter 响应头原文或空字符串
     * @param cause 底层异常，单纯 HTTP 状态错误可以为空 */
    TransientGetFailure(String message, String retryAfter, Throwable cause) {
        super(message, cause);
        this.retryAfter = retryAfter;
    }
}
