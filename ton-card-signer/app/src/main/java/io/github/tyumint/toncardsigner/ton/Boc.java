package io.github.tyumint.toncardsigner.ton;

/**
 * BOC（bag of cells）反序列化，只支持标准 magic b5ee9c72、单根、普通 cell。
 * 输入来自外部（deeplink），所有长度/索引都做边界检查。
 */
public final class Boc {

    private static final int MAGIC = 0xb5ee9c72;
    private static final int MAX_CELLS = 8192;

    private Boc() { }

    public static Cell parseHex(String hex) {
        return parse(Hex.decode(hex));
    }

    public static Cell parse(byte[] b) {
        Reader r = new Reader(b);
        if ((int) r.uint(4) != MAGIC) throw new BocException("不支持的 BOC 格式（magic 不对）");
        int flags = r.u8();
        boolean hasIdx = (flags & 0x80) != 0;
        boolean hasCrc = (flags & 0x40) != 0;
        int size = flags & 0x07;
        if (size < 1 || size > 4) throw new BocException("BOC ref size " + size);
        int offBytes = r.u8();
        if (offBytes < 1 || offBytes > 8) throw new BocException("BOC offset size " + offBytes);
        long cellsL = r.uint(size);
        long rootsL = r.uint(size);
        r.uint(size); // absent
        long totSize = r.uint(offBytes);
        if (cellsL < 1 || cellsL > MAX_CELLS) throw new BocException("BOC cell 数量异常 " + cellsL);
        if (rootsL != 1) throw new BocException("BOC 必须只有一个根");
        int cells = (int) cellsL;
        long rootIdx = r.uint(size);
        if (rootIdx >= cells) throw new BocException("BOC 根索引越界");
        if (hasIdx) r.skip((long) cells * offBytes);
        if (totSize > b.length) throw new BocException("BOC 长度异常");
        int dataStart = r.pos;
        int dataEnd = dataStart + (int) totSize;
        if (dataEnd > b.length) throw new BocException("BOC 数据被截断");
        if (hasCrc) {
            if (dataEnd + 4 != b.length) throw new BocException("BOC 尾部长度异常");
            int crc = Crc32c.compute(b, 0, dataEnd);
            int stored = (b[dataEnd] & 0xFF) | (b[dataEnd + 1] & 0xFF) << 8
                    | (b[dataEnd + 2] & 0xFF) << 16 | (b[dataEnd + 3] & 0xFF) << 24;
            if (crc != stored) throw new BocException("BOC CRC 校验失败");
        } else if (dataEnd != b.length) {
            throw new BocException("BOC 尾部有多余数据");
        }

        byte[][] cellData = new byte[cells][];
        int[] cellBits = new int[cells];
        int[][] cellRefs = new int[cells][];
        for (int i = 0; i < cells; i++) {
            int d1 = r.u8();
            int d2 = r.u8();
            int refCount = d1 & 7;
            boolean exotic = (d1 & 8) != 0;
            boolean withHashes = (d1 & 16) != 0;
            int level = d1 >> 5;
            if (exotic) throw new BocException("包含 exotic cell，不支持");
            if (level != 0) throw new BocException("cell level 不为 0，不支持");
            if (refCount > 4) throw new BocException("cell 引用数异常");
            if (withHashes) r.skip(32 + 2);
            int dataLen = (d2 + 1) / 2;
            byte[] data = r.bytes(dataLen);
            int bits;
            if ((d2 & 1) != 0) {
                if (dataLen == 0) throw new BocException("cell 数据异常");
                int last = data[dataLen - 1] & 0xFF;
                if (last == 0) throw new BocException("cell 缺少 completion tag");
                int tz = Integer.numberOfTrailingZeros(last);
                bits = dataLen * 8 - tz - 1;
                data[dataLen - 1] = (byte) (last & ~(1 << tz));
            } else {
                bits = dataLen * 8;
            }
            if (bits > Cell.MAX_BITS) throw new BocException("cell 位数超限");
            int[] refs = new int[refCount];
            for (int k = 0; k < refCount; k++) {
                long idx = r.uint(size);
                if (idx <= i || idx >= cells) throw new BocException("cell 引用顺序非法");
                refs[k] = (int) idx;
            }
            cellData[i] = data;
            cellBits[i] = bits;
            cellRefs[i] = refs;
        }
        if (r.pos != dataEnd) throw new BocException("BOC cell 数据长度不符");

        Cell[] built = new Cell[cells];
        for (int i = cells - 1; i >= 0; i--) {
            Cell[] refs = new Cell[cellRefs[i].length];
            for (int k = 0; k < refs.length; k++) refs[k] = built[cellRefs[i][k]];
            built[i] = new Cell(cellData[i], cellBits[i], refs);
        }
        return built[(int) rootIdx];
    }

    public static final class BocException extends IllegalArgumentException {
        public BocException(String m) { super(m); }
    }

    private static final class Reader {
        final byte[] b;
        int pos;

        Reader(byte[] b) { this.b = b; }

        int u8() {
            if (pos >= b.length) throw new BocException("BOC 数据被截断");
            return b[pos++] & 0xFF;
        }

        long uint(int n) {
            long v = 0;
            for (int i = 0; i < n; i++) v = (v << 8) | u8();
            return v;
        }

        byte[] bytes(int n) {
            if (n < 0 || pos + n > b.length) throw new BocException("BOC 数据被截断");
            byte[] out = new byte[n];
            System.arraycopy(b, pos, out, 0, n);
            pos += n;
            return out;
        }

        void skip(long n) {
            if (n < 0 || pos + n > b.length) throw new BocException("BOC 数据被截断");
            pos += (int) n;
        }
    }
}
