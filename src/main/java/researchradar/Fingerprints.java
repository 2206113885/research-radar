/* 会员授权与科研证据共用 SHA-256，输入先明确选择字节编码。 */
package researchradar;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 每次调用使用独立摘要实例，多个后台任务可安全并发。 */
final class Fingerprints {
    private Fingerprints() {}
    /** PKCE 和连接标识使用原始摘要，再根据协议选择 Base64URL 或十六进制。 */
    static byte[] digest(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    /** 对实际传输或落库的文本逐字节计算可打印的指纹。 */
    static String hex(String text) {
        return HexFormat.of().formatHex(digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
