package io.github.tyumint.toncardsigner.ton;

import java.util.Locale;

public final class Hex {
    private Hex() { }

    public static String encode(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) sb.append(String.format(Locale.US, "%02x", v));
        return sb.toString();
    }

    public static byte[] decode(String s) {
        if (s == null) throw new IllegalArgumentException("hex 为空");
        s = s.trim();
        if ((s.length() & 1) != 0) throw new IllegalArgumentException("hex 长度为奇数");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16);
            int lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("hex 含非法字符");
            b[i] = (byte) ((hi << 4) | lo);
        }
        return b;
    }
}
