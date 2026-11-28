package com.example.sync.tools;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

import com.example.sync.config.PasswordResolver;

/**
 * 生成数据库密码密文的小工具。
 *
 * <pre>
 * java -cp target/gauss-oracle-sync-1.0.0.jar \
 *      -Dloader.main=com.example.sync.tools.PasswordTool \
 *      org.springframework.boot.loader.PropertiesLauncher '你的明文密码'
 * </pre>
 *
 * 原理是 Druid 的"私钥加密、公钥解密"：
 * <ul>
 *   <li><b>公钥</b> → 填该库的 {@code password-public-key}（可以入库）</li>
 *   <li><b>密文</b> → 填该库的 {@code password}（可以入库）</li>
 *   <li><b>私钥</b> → <b>不要入库</b>，仅用于以后加密新密码；丢了重新生成一对即可</li>
 * </ul>
 *
 * <p>注意：RSA 密钥长度限制了明文长度（1024 位约 117 字节），密码足够用；
 * 若密码超长请把 KEY_SIZE 调到 2048。
 */
public final class PasswordTool {

    /** 密钥长度：1024 位足够加密几十字节的密码 */
    private static final int KEY_SIZE = 1024;

    private PasswordTool() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("用法: PasswordTool <明文密码>");
            System.out.println("示例: PasswordTool 'MySecret123'");
            return;
        }
        String plain = args[0];

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(KEY_SIZE);
        KeyPair pair = generator.generateKeyPair();
        String publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String cipher = PasswordResolver.encrypt(privateKey, plain);

        System.out.println("明文  : " + plain);
        System.out.println("公钥  : " + publicKey);
        System.out.println("密文  : " + cipher);
        System.out.println("私钥  : " + privateKey + "   (不要入库，只用来加密新密码)");
        System.out.println();
        System.out.println("配置方式（每个库跑一次，各自一对密钥，互不通用）：");
        System.out.println("  sync:");
        System.out.println("    sources:");
        System.out.println("      gauss:");
        System.out.println("        password-public-key: \"" + publicKey + "\"");
        System.out.println("        password: \"" + cipher + "\"");
        System.out.println();
        System.out.println("  （目标库同理，填在 sync.targets.oracle 下）");
        System.out.println("验证：启动应用，日志里不应出现 '解密失败'；否则说明公钥与私钥不配套。");
    }
}
