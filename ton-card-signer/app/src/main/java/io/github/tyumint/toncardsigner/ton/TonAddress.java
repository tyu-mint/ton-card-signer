package io.github.tyumint.toncardsigner.ton;

import java.util.Arrays;
import java.util.Base64;

/**
 * TON 标准地址（workchain + 32 字节 hash），支持 Raw 与 User-Friendly（CRC16-CCITT + Base64URL）格式。
 */
public final class TonAddress {

    public final int workchain;
    public final byte[] hash;

    public TonAddress(int workchain, byte[] hash) {
        if (hash == null || hash.length != 32) {
            throw new IllegalArgumentException("TON 地址 hash 必须是 32 字节");
        }
        this.workchain = workchain;
        this.hash = hash.clone();
    }

    public String toRaw() {
        return workchain + ":" + Hex.encode(hash);
    }

    /**
     * 编码为 User-Friendly 地址（如 EQ.../UQ.../kQ.../0Q...）。
     * @param bounceable true -> 0x11 (EQ/kQ), false -> 0x51 (UQ/0Q)
     * @param testOnly   true -> | 0x80
     */
    public String toFriendly(boolean bounceable, boolean testOnly) {
        byte[] raw = new byte[36];
        int tag = bounceable ? 0x11 : 0x51;
        if (testOnly) tag |= 0x80;
        raw[0] = (byte) tag;
        raw[1] = (byte) workchain;
        System.arraycopy(hash, 0, raw, 2, 32);
        int crc = crc16Ccitt(raw, 0, 34);
        raw[34] = (byte) ((crc >> 8) & 0xFF);
        raw[35] = (byte) (crc & 0xFF);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public String toShortFriendly(boolean bounceable, boolean testOnly) {
        String full = toFriendly(bounceable, testOnly);
        if (full.length() <= 14) return full;
        return full.substring(0, 6) + "…" + full.substring(full.length() - 6);
    }

    static int crc16Ccitt(byte[] data, int off, int len) {
        int crc = 0;
        for (int i = off; i < off + len; i++) {
            crc ^= (data[i] & 0xFF) << 8;
            for (int b = 0; b < 8; b++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return crc;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TonAddress)) return false;
        TonAddress that = (TonAddress) o;
        return workchain == that.workchain && Arrays.equals(hash, that.hash);
    }

    @Override
    public int hashCode() {
        return 31 * workchain + Arrays.hashCode(hash);
    }

    @Override
    public String toString() {
        return toRaw();
    }
}
