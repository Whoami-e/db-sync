package com.example.sync.config;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

import javax.crypto.Cipher;

import com.alibaba.druid.filter.config.ConfigTools;

/**
 * 数据库密码加解密（Druid 的 RSA 方案）。
 *
 * <h3>原理</h3>
 * Druid 用的是"<b>私钥加密、公钥解密</b>"：加密在生成密码时做（离线），
 * 应用启动时只需要<b>公钥</b>把密文解出来。所以公钥可以放配置文件/入库，私钥只留在本地。
 *
 * <h3>为什么不用 ConfigTools.encrypt(String, String)</h3>
 * 该版本（druid 1.2.23）两参数 {@code encrypt} 的参数语义不可靠，实测无法用 JDK 生成的密钥。
 * 因此加密用标准 {@link Cipher} 自己实现（{@link #encrypt}），解密继续用
 * {@link ConfigTools#decrypt(String, String)}——后者已验证可用。
 *
 * <h3>配置</h3>
 * <pre>
 * sync:
 *   sources:
 *     gauss:
 *       password-public-key: "MFwwDQYJKoZIhvcNAQEB..."   # 该库自己的公钥
 *       password: "lzbTExdvGlMro5KicfLJ..."              # 该库自己的密文
 *   targets:
 *     oracle:
 *       password-public-key: "..."                        # 另一对密钥
 *       password: "..."
 * </pre>
 * 公钥为空时按明文处理（本地 H2 常用空密码）。
 */
public final class PasswordResolver {

    /** RSA 默认填充，与 Druid 解密端一致 */
    private static final String TRANSFORMATION = "RSA";

    private PasswordResolver() {
    }

    /**
     * 配置了公钥就解密，没配置就按明文处理。
     *
     * @param key       配置项名称，仅用于报错定位
     * @param publicKey Druid 公钥（Base64）；空表示未启用加密
     * @param value     密文或明文
     */
    public static String decryptIfNeeded(String key, String publicKey, String value) {
        if (publicKey == null || publicKey.trim().isEmpty()) {
            return value;
        }
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("配置项 " + key
                    + " 为空，但该库配置了 password-public-key（表示密码应为密文）");
        }
        try {
            return ConfigTools.decrypt(publicKey.trim(), value.trim());
        } catch (Exception e) {
            throw new IllegalStateException("配置项 " + key + " 解密失败："
                    + "请确认密文由配套私钥加密，且公钥没有被换过", e);
        }
    }

    /**
     * 用私钥加密明文（生成配置用，不在启动流程里调用）。
     *
     * @param privateKeyBase64 PKCS#8 私钥的 Base64（{@code genKeyPair} 输出的第二段）
     * @param plain            明文密码
     * @return Base64 密文
     */
    public static String encrypt(String privateKeyBase64, String plain) throws Exception {
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        PrivateKey privateKey = keyFactory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKeyBase64)));
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(encrypted);
    }

    /** 从公钥 Base64 解析出 PublicKey（排查问题用） */
    public static PublicKey publicKeyOf(String publicKeyBase64) throws Exception {
        return ConfigTools.getPublicKey(publicKeyBase64);
    }
}
