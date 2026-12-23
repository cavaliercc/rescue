package com.rescue.util;

import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.math.ec.ECPoint;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.asn1.gm.GMNamedCurves;

import java.security.SecureRandom;

/**
 * SM2 国密加密工具。
 *
 * <p>外部 SOS v3 登录前端使用 sm-crypto 的 {@code sm2.doEncrypt(msg, publicKey, 1)}，
 * cipherMode=1 即 C1C3C2，输出为 16 进制字符串且 C1 部分 <b>不含 04 前缀</b>。
 * BouncyCastle 的 {@code SM2Engine} 在 C1C3C2 模式下输出的 C1 含 04（非压缩点）前缀，
 * 因此这里需去掉开头的 "04" 以与前端 sm-crypto 完全一致。</p>
 *
 * <p>C1 是随机数，去掉前缀后约 1/256 的密文仍以 "04" 开头，平台会当成带前缀的来解，回「解密异常」、登录失败
 * （2026-12-23 实测：故意造的 3 次全失败）。遇到就换个随机数重新加密。</p>
 */
public final class Sm2Util {

    private static final X9ECParameters X9 = GMNamedCurves.getByName("sm2p256v1");
    private static final ECDomainParameters DOMAIN =
            new ECDomainParameters(X9.getCurve(), X9.getG(), X9.getN(), X9.getH());

    private Sm2Util() {
    }

    /**
     * 使用 SM2 公钥加密明文，输出 C1C3C2 16 进制字符串（无 04 前缀），对齐前端 sm-crypto。
     *
     * @param plain     明文（如密码）
     * @param publicKey 公钥 16 进制（130 位含 04 前缀，或 128 位不含前缀）
     */
    public static String encryptC1C3C2(String plain, String publicKey) {
        try {
            String pubHex = normalizePublicKey(publicKey);
            ECPoint point = X9.getCurve().decodePoint(hexToBytes(pubHex));
            ECPublicKeyParameters pubKeyParams = new ECPublicKeyParameters(point, DOMAIN);

            SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
            engine.init(true, new ParametersWithRandom(pubKeyParams, new SecureRandom()));

            byte[] in = plain.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String hex;
            do {
                // BouncyCastle 输出 C1 含 04 前缀，sm-crypto 不含，去掉以对齐
                hex = bytesToHex(engine.processBlock(in, 0, in.length)).substring(2);
            } while (hex.startsWith("04"));
            return hex;
        } catch (Exception e) {
            throw new IllegalStateException("SM2 加密失败: " + e.getMessage(), e);
        }
    }

    /** 公钥归一化为含 04 前缀的非压缩点 16 进制串，供 BouncyCastle 解析。 */
    private static String normalizePublicKey(String publicKey) {
        String hex = publicKey.trim();
        if (hex.length() == 128) {
            return "04" + hex;
        }
        return hex;
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
