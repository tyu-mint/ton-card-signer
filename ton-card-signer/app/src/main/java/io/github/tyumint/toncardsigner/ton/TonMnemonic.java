package io.github.tyumint.toncardsigner.ton;

import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.signers.Ed25519Signer;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 标准 TON 24 词助记词（与 Tonkeeper / ton4j 完全一致）及 BouncyCastle Ed25519 工具。
 * 规范：
 *   entropy = HMAC-SHA512(key = words.join(" "), data = password)
 *   basic seed 检查：PBKDF2-HMAC-SHA512(entropy, "TON seed version", 390, 64)[0] == 0x00
 *   password seed 检查：PBKDF2-HMAC-SHA512(entropy, "TON fast seed version", 1, 64)[0] == 0x01
 *   seed = PBKDF2-HMAC-SHA512(entropy, "TON default seed", 100000, 64)[0..31]
 *   Ed25519 32 字节私钥 seed 即上述 32 字节，直接匹配 J3R180 TonWalletApplet 的 IMPORT_KEY。
 */
public final class TonMnemonic {

    private static final int PBKDF2_ITERATIONS = 100_000;
    private static final int BASIC_SEED_ITERATIONS = Math.max(1, PBKDF2_ITERATIONS / 256); // 390
    private static final byte[] SALT_DEFAULT = "TON default seed".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SALT_BASIC = "TON seed version".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SALT_FAST = "TON fast seed version".getBytes(StandardCharsets.UTF_8);

    private TonMnemonic() { }

    /**
     * 生成 24 个符合 TON 规范（basic seed 且非 password seed）的助记词。
     */
    public static List<String> generate(List<String> wordlist) {
        if (wordlist == null || wordlist.size() != 2048) {
            throw new IllegalArgumentException("词表必须包含 2048 个词");
        }
        SecureRandom rng = new SecureRandom();
        List<String> words = new ArrayList<>(24);
        while (true) {
            words.clear();
            for (int i = 0; i < 24; i++) {
                words.add(wordlist.get(rng.nextInt(2048)));
            }
            byte[] entropy = toEntropy(words, "");
            try {
                if (isBasicSeed(entropy) && !isPasswordSeed(entropy)) {
                    return Collections.unmodifiableList(words);
                }
            } finally {
                Arrays.fill(entropy, (byte) 0);
            }
        }
    }

    /**
     * 解析并校验用户输入的一段助记词文本（空格/换行/逗号分隔）。
     * 返回规范化后的 24 词列表；若词数不对、含未知词或未通过 TON 校验，抛出 IllegalArgumentException。
     */
    public static List<String> parseAndValidate(String input, List<String> wordlist) {
        return parseAndValidate(input, wordlist, 24);
    }

    public static List<String> parseAndValidate(String input, List<String> wordlist, int expectedCount) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("请输入 " + expectedCount + " 个英文助记词");
        }
        String[] parts = input.trim().toLowerCase(Locale.US).split("[\\s,，;；]+");
        if (parts.length != expectedCount) {
            throw new IllegalArgumentException("助记词必须是 " + expectedCount + " 个词，当前输入了 " + parts.length + " 个");
        }
        Set<String> dict = new HashSet<>(wordlist);
        List<String> words = new ArrayList<>(expectedCount);
        for (int i = 0; i < parts.length; i++) {
            String w = parts[i];
            if (!dict.contains(w)) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 个词 \"" + w + "\" 不在标准词表中");
            }
            words.add(w);
        }
        if (!isValid(words, "")) {
            throw new IllegalArgumentException("助记词未通过 TON 校验，请检查拼写或顺序");
        }
        return words;
    }

    public static boolean isValid(List<String> words, String password) {
        if (words == null || (words.size() != 24 && words.size() != 12)) return false;
        if (password == null) password = "";
        byte[] entropy = toEntropy(words, password);
        try {
            if (!isBasicSeed(entropy)) return false;
            if (!password.isEmpty()) {
                byte[] noPwdEntropy = toEntropy(words, "");
                try {
                    if (!isPasswordSeed(noPwdEntropy)) return false;
                } finally {
                    Arrays.fill(noPwdEntropy, (byte) 0);
                }
            }
            return true;
        } finally {
            Arrays.fill(entropy, (byte) 0);
        }
    }

    /** 派生 32 字节 Ed25519 私钥 seed（可直接传给卡上 IMPORT_KEY）。调用方用完应立即清零。 */
    public static byte[] toSeed32(List<String> words, String password) {
        byte[] entropy = toEntropy(words, password == null ? "" : password);
        byte[] full = null;
        try {
            full = pbkdf2Sha512(entropy, SALT_DEFAULT, PBKDF2_ITERATIONS, 64);
            return Arrays.copyOf(full, 32);
        } finally {
            Arrays.fill(entropy, (byte) 0);
            if (full != null) Arrays.fill(full, (byte) 0);
        }
    }

    public static byte[] derivePublicKey(byte[] seed32) {
        if (seed32 == null || seed32.length != 32) {
            throw new IllegalArgumentException("seed 必须是 32 字节");
        }
        Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed32, 0);
        return priv.generatePublicKey().getEncoded();
    }

    /** 使用 BouncyCastle 纯 Java 实现验签（不依赖手机系统 AndroidKeyStore/Conscrypt 的 Ed25519）。 */
    public static boolean verifyEd25519(byte[] pubkey32, byte[] message, byte[] signature64) {
        if (pubkey32 == null || pubkey32.length != 32 || signature64 == null || signature64.length != 64) {
            return false;
        }
        try {
            Ed25519Signer verifier = new Ed25519Signer();
            verifier.init(false, new Ed25519PublicKeyParameters(pubkey32, 0));
            verifier.update(message, 0, message.length);
            return verifier.verifySignature(signature64);
        } catch (Exception e) {
            return false;
        }
    }

    static byte[] toEntropy(List<String> words, String password) {
        String joined = String.join(" ", words);
        return hmacSha512(joined.getBytes(StandardCharsets.UTF_8),
                password.getBytes(StandardCharsets.UTF_8));
    }

    static boolean isBasicSeed(byte[] entropy) {
        byte[] hash = pbkdf2Sha512(entropy, SALT_BASIC, BASIC_SEED_ITERATIONS, 64);
        try {
            return hash[0] == 0;
        } finally {
            Arrays.fill(hash, (byte) 0);
        }
    }

    static boolean isPasswordSeed(byte[] entropy) {
        byte[] hash = pbkdf2Sha512(entropy, SALT_FAST, 1, 64);
        try {
            return hash[0] == 1;
        } finally {
            Arrays.fill(hash, (byte) 0);
        }
    }

    private static byte[] hmacSha512(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(key, "HmacSHA512"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA512 不可用", e);
        }
    }

    private static byte[] pbkdf2Sha512(byte[] password, byte[] salt, int iterations, int keyBytes) {
        PKCS5S2ParametersGenerator gen = new PKCS5S2ParametersGenerator(new SHA512Digest());
        gen.init(password, salt, iterations);
        return ((KeyParameter) gen.generateDerivedMacParameters(keyBytes * 8)).getKey();
    }
}
