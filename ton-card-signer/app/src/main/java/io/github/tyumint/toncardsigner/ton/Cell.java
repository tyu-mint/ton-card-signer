package io.github.tyumint.toncardsigner.ton;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 只读的 TON 普通 cell（level 0）。exotic cell 一律拒绝：钱包的未签名 body
 * 不应包含 exotic cell，拒绝它能避免哈希实现不完整带来的风险。
 */
public final class Cell {

    public static final int MAX_BITS = 1023;
    public static final int MAX_REFS = 4;

    final byte[] data;   // 按位打包，长度 ceil(bitLen/8)，末尾多余位为 0
    final int bitLen;
    final Cell[] refs;

    private byte[] hash;
    private int depth = -1;

    public Cell(byte[] data, int bitLen, Cell[] refs) {
        if (bitLen < 0 || bitLen > MAX_BITS) throw new IllegalArgumentException("cell bits " + bitLen);
        if (refs.length > MAX_REFS) throw new IllegalArgumentException("cell refs " + refs.length);
        if (data.length != (bitLen + 7) / 8) throw new IllegalArgumentException("cell data length");
        this.data = data.clone();
        this.bitLen = bitLen;
        this.refs = refs.clone();
        // 规范化：清掉末尾多余位
        int rem = bitLen % 8;
        if (rem != 0) this.data[this.data.length - 1] &= (byte) (0xFF << (8 - rem));
    }

    public int bitLength() { return bitLen; }

    public int refCount() { return refs.length; }

    public Cell ref(int i) { return refs[i]; }

    public CellSlice beginParse() { return new CellSlice(this); }

    boolean bit(int i) {
        return ((data[i >> 3] >> (7 - (i & 7))) & 1) != 0;
    }

    public int depth() {
        if (depth < 0) {
            int d = 0;
            for (Cell r : refs) d = Math.max(d, r.depth() + 1);
            depth = d;
        }
        return depth;
    }

    /** 标准 representation hash（普通 cell，level 0）。 */
    public byte[] hash() {
        if (hash == null) {
            int dataBytes = (bitLen + 7) / 8;
            byte[] repr = new byte[2 + dataBytes + refs.length * (2 + 32)];
            int p = 0;
            repr[p++] = (byte) refs.length;                       // d1：refs + 8*exotic + 32*level
            repr[p++] = (byte) ((bitLen / 8) + dataBytes);        // d2
            System.arraycopy(data, 0, repr, p, dataBytes);
            if (bitLen % 8 != 0) {
                repr[p + dataBytes - 1] |= (byte) (0x80 >> (bitLen % 8)); // completion tag
            }
            p += dataBytes;
            for (Cell r : refs) {
                int d = r.depth();
                repr[p++] = (byte) (d >> 8);
                repr[p++] = (byte) d;
            }
            for (Cell r : refs) {
                System.arraycopy(r.hash(), 0, repr, p, 32);
                p += 32;
            }
            hash = sha256(repr);
        }
        return hash.clone();
    }

    static byte[] sha256(byte[] in) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(in);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
