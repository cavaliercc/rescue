package com.rescue.util;

import org.bouncycastle.asn1.gm.GMNamedCurves;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.util.encoders.Hex;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class Sm2UtilTest {

    /** 平台把 04 开头的密文当成带前缀的，解不开；随机撞上的概率 1/256，3000 次里没有才算避开了 */
    @Test
    void neverStartsWith04AndStillDecrypts() throws Exception {
        var x9 = GMNamedCurves.getByName("sm2p256v1");
        var domain = new ECDomainParameters(x9.getCurve(), x9.getG(), x9.getN(), x9.getH());
        BigInteger d = new BigInteger("123456789abcdef123456789abcdef", 16);
        String publicKey = Hex.toHexString(x9.getG().multiply(d).normalize().getEncoded(false));
        SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
        engine.init(false, new ECPrivateKeyParameters(d, domain));

        for (int i = 0; i < 3000; i++) {
            // 公钥带不带 04 前缀都认
            String hex = Sm2Util.encryptC1C3C2("测试pass", i % 2 == 0 ? publicKey : publicKey.substring(2));
            assertFalse(hex.startsWith("04"), "第 " + i + " 次");
            if (i % 50 != 0) continue; // 解密慢，抽查
            byte[] in = Hex.decode("04" + hex);
            assertEquals("测试pass", new String(engine.processBlock(in, 0, in.length), StandardCharsets.UTF_8));
        }
    }
}
