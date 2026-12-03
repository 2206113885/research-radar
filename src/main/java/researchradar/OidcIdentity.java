/* OIDC 身份验证。签名的公钥只从固定 OpenAI JWKS 取得，令牌内的 URL 不参与取钥。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.time.Instant;
import java.util.*;

/** RSA 签名证明声明来自签发者，客户端、有效期与随机 nonce 将签名绑定到本次登录。 */
final class OidcIdentity {
    private OidcIdentity() {}
    /** 验证后才返回 sub；刷新发回的新 ID Token 也须归属同一注册。 */
    static String verify(String jwt, JsonNode jwks, String issuer, String client, String nonce) throws PlanHttp.Failure {
        try {
            var decoder = Base64.getUrlDecoder();
            var parts = jwt.split("\\.",-1);
            if (parts.length != 3 || jwt.length()>65536) throw new GeneralSecurityException();
            var header = PlanHttp.JSON.readTree(decoder.decode(parts[0]));
            var kid = PlanHttp.field(header,"kid");
            if (!"RS256".equals(header.path("alg").textValue()) || header.has("crit")) throw new GeneralSecurityException();
            if (!jwks.path("keys").isArray()) throw new GeneralSecurityException();
            var matches = jwks.path("keys").valueStream().filter(k -> kid.equals(k.path("kid").textValue())).toList();
            if(matches.size()!=1) throw new GeneralSecurityException();
            var key = matches.getFirst();
            if (!"RSA".equals(key.path("kty").asText()) || !"sig".equals(key.path("use").asText("sig"))
                    || !"RS256".equals(key.path("alg").asText("RS256"))
                    || key.has("key_ops") && !has(key.path("key_ops"),"verify")) throw new GeneralSecurityException();
            var n = new BigInteger(1,decoder.decode(PlanHttp.field(key,"n")));
            if(n.bitLength()<2048) throw new GeneralSecurityException();
            var e = new BigInteger(1,decoder.decode(PlanHttp.field(key,"e")));
            var verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n,e)));
            verifier.update((parts[0]+"."+parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(decoder.decode(parts[2]))) throw new GeneralSecurityException();
            var claims = PlanHttp.JSON.readTree(decoder.decode(parts[1]));
            long now = Instant.now().getEpochSecond();
            var aud = claims.path("aud");
            if (!issuer.equals(claims.path("iss").textValue()) || !(client.equals(aud.textValue()) || has(aud,client))
                    || (claims.has("azp") || aud.size()>1) && !client.equals(claims.path("azp").textValue())
                    || !claims.path("exp").isIntegralNumber() || claims.path("exp").asLong()<=now
                    || !claims.path("iat").isIntegralNumber() || claims.path("iat").asLong()>now+5
                    || claims.has("nbf") && claims.path("nbf").asLong(Long.MAX_VALUE)>now+5
                    || nonce!=null && !nonce.equals(claims.path("nonce").textValue())) throw new GeneralSecurityException();
            return PlanHttp.field(claims,"sub");
        } catch (Exception failure) { throw new PlanHttp.Failure("身份签名或声明校验失败"); }
    }
    private static boolean has(JsonNode values,String expected) {
        return values.isArray() && values.valueStream().anyMatch(v -> expected.equals(v.textValue()));
    }
}
