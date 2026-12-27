package io.github.tyumint.toncardsigner.ton;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

/**
 * Cell 位流读取器，用于解析 TON TL-B 结构（钱包 body、内部消息、转账备注等）。
 */
public final class CellSlice {

    private final Cell cell;
    private int bitPos;
    private int refPos;

    public CellSlice(Cell cell) {
        this.cell = cell;
    }

    public int remainingBits() {
        return cell.bitLen - bitPos;
    }

    public int remainingRefs() {
        return cell.refs.length - refPos;
    }

    public boolean loadBit() {
        if (bitPos >= cell.bitLen) throw new IllegalStateException("CellSlice 位数据不足");
        return cell.bit(bitPos++);
    }

    public void skipBits(int n) {
        if (n < 0 || bitPos + n > cell.bitLen) throw new IllegalStateException("CellSlice 跳过位越界: " + n);
        bitPos += n;
    }

    public long loadUInt(int bits) {
        if (bits < 0 || bits > 63) throw new IllegalArgumentException("loadUInt bits=" + bits);
        if (bitPos + bits > cell.bitLen) throw new IllegalStateException("CellSlice 位数据不足: 需要 " + bits);
        long v = 0;
        for (int i = 0; i < bits; i++) {
            v = (v << 1) | (cell.bit(bitPos++) ? 1L : 0L);
        }
        return v;
    }

    public int loadInt(int bits) {
        if (bits < 1 || bits > 32) throw new IllegalArgumentException("loadInt bits=" + bits);
        long u = loadUInt(bits);
        int shift = 64 - bits;
        return (int) ((u << shift) >> shift);
    }

    public BigInteger loadBigUInt(int bits) {
        if (bits == 0) return BigInteger.ZERO;
        if (bits < 0 || bitPos + bits > cell.bitLen) {
            throw new IllegalStateException("CellSlice 位数据不足: 需要 " + bits);
        }
        BigInteger v = BigInteger.ZERO;
        for (int i = 0; i < bits; i++) {
            v = v.shiftLeft(1);
            if (cell.bit(bitPos++)) v = v.setBit(0);
        }
        return v;
    }

    public byte[] loadBytes(int byteCount) {
        if (byteCount < 0 || bitPos + byteCount * 8 > cell.bitLen) {
            throw new IllegalStateException("CellSlice 字节数据不足: 需要 " + byteCount);
        }
        byte[] out = new byte[byteCount];
        for (int i = 0; i < byteCount; i++) {
            out[i] = (byte) loadUInt(8);
        }
        return out;
    }

    public Cell loadRef() {
        if (refPos >= cell.refs.length) throw new IllegalStateException("CellSlice 引用不足");
        return cell.refs[refPos++];
    }

    public Cell loadMaybeRef() {
        return loadBit() ? loadRef() : null;
    }

    /** TL-B Grams / Coins: VarUInteger 16 (4 bit len + len*8 bits). */
    public BigInteger loadCoins() {
        int len = (int) loadUInt(4);
        if (len == 0) return BigInteger.ZERO;
        return loadBigUInt(len * 8);
    }

    /** 跳过 VarUInteger 32 / ExtraCurrencyCollection 等结构中的 HashmapE。 */
    public void skipDict() {
        if (loadBit()) {
            loadRef();
        }
    }

    /**
     * 读取 MsgAddress（addr_none / addr_extern / addr_std / addr_var）。
     * addr_none 返回 null；addr_std 返回 TonAddress；其他格式抛出异常或返回 null。
     */
    public TonAddress loadAddress() {
        int tag = (int) loadUInt(2);
        if (tag == 0) {
            // addr_none$00
            return null;
        }
        if (tag == 1) {
            // addr_extern$01 len:(## 9) external_address:(bits len)
            int len = (int) loadUInt(9);
            skipBits(len);
            return null;
        }
        if (tag == 2) {
            // addr_std$10 anycast:(Maybe Anycast) workchain_id:int8 address:bits256
            if (loadBit()) {
                int depth = (int) loadUInt(5);
                skipBits(depth);
            }
            int workchain = loadInt(8);
            byte[] hash = loadBytes(32);
            return new TonAddress(workchain, hash);
        }
        // addr_var$11
        if (loadBit()) {
            int depth = (int) loadUInt(5);
            skipBits(depth);
        }
        int addrLen = (int) loadUInt(9);
        loadInt(32); // workchain
        skipBits(addrLen);
        return null;
    }

    /** 读取链式蛇形字符串（snake string，常用于文本备注）。最多追踪 32 层避免死循环。 */
    public String loadSnakeString() {
        StringBuilder sb = new StringBuilder();
        CellSlice cur = this;
        int hops = 0;
        while (cur != null && hops < 32) {
            int fullBytes = cur.remainingBits() / 8;
            if (fullBytes > 0) {
                byte[] chunk = cur.loadBytes(fullBytes);
                sb.append(new String(chunk, StandardCharsets.UTF_8));
            }
            if (cur.remainingRefs() > 0) {
                cur = cur.loadRef().beginParse();
                hops++;
            } else {
                break;
            }
        }
        return sb.toString();
    }

    public void requireEnd() {
        if (remainingBits() != 0 || remainingRefs() != 0) {
            throw new IllegalStateException("Cell 存在未解析尾部: bits=" + remainingBits() + " refs=" + remainingRefs());
        }
    }
}
