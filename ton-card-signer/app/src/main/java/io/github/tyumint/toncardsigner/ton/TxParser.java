package io.github.tyumint.toncardsigner.ton;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 解析 Tonkeeper Signer 传入的未签名钱包 body（支持 W5/V5R1、V5Beta、V4R1/V4R2、V3R1/V3R2）。
 * 作为硬件卡片无屏幕时的唯一“所见即所签”防线。
 */
public final class TxParser {

    private static final long OP_SIGNED_EXTERNAL = 0x7369676eL;
    private static final long OP_SIGNED_INTERNAL = 0x73696e74L;
    private static final long OP_OUT_ACTION_SEND_MSG = 0x0ec3c86dL;
    private static final long OP_JETTON_TRANSFER = 0x0f8a7ea5L;
    private static final long OP_NFT_TRANSFER = 0x5fcc3d14L;
    private static final long OP_TEXT_COMMENT = 0L;

    private static final int V4_OP_SEND = 0;
    private static final int V4_OP_DEPLOY_AND_INSTALL_PLUGIN = 1;
    private static final int V4_OP_INSTALL_PLUGIN = 2;
    private static final int V4_OP_REMOVE_PLUGIN = 3;

    private static final int EXT_ADD_EXTENSION = 2;
    private static final int EXT_DELETE_EXTENSION = 3;
    private static final int EXT_SET_SIGNATURE_AUTH = 4;

    public static final int SEND_MODE_CARRY_ALL_BALANCE = 128;
    public static final int SEND_MODE_DESTROY_IF_ZERO = 32;

    public static final class ParsedTx {
        public final String walletVersion;
        public final long validUntil;
        public final long seqno;
        public final List<Action> actions;
        public final String parseWarning; // 若解析失败但仍允许展示原始哈希，给用户明确高危警告

        public ParsedTx(String walletVersion, long validUntil, long seqno, List<Action> actions, String parseWarning) {
            this.walletVersion = walletVersion;
            this.validUntil = validUntil;
            this.seqno = seqno;
            this.actions = actions;
            this.parseWarning = parseWarning;
        }

        public boolean hasDanger() {
            if (parseWarning != null) return true;
            for (Action a : actions) {
                if (a.dangerous) return true;
            }
            return false;
        }
    }

    public static final class Action {
        public final String title;
        public final String destination;
        public final String amountText;
        public final String comment;
        public final String extraDetail;
        public final boolean dangerous;
        public final String dangerReason;

        public Action(String title, String destination, String amountText, String comment,
                      String extraDetail, boolean dangerous, String dangerReason) {
            this.title = title;
            this.destination = destination;
            this.amountText = amountText;
            this.comment = comment;
            this.extraDetail = extraDetail;
            this.dangerous = dangerous;
            this.dangerReason = dangerReason;
        }
    }

    private TxParser() { }

    public static ParsedTx parse(Cell body, String versionHint, boolean testnet) {
        String normalized = normalizeVersion(versionHint);
        if (normalized != null) {
            try {
                return parseForVersion(body, normalized, testnet);
            } catch (Exception e) {
                return new ParsedTx(normalized, 0, 0, Collections.emptyList(),
                        "未能按 " + normalized + " 解析交易内容（" + e.getMessage() + "）。"
                                + "请核对下方交易哈希，如非预期请取消签名！");
            }
        }
        String[] order = {"v5r1", "v5beta", "v4r2", "v3r2"};
        for (String v : order) {
            try {
                return parseForVersion(body, v, testnet);
            } catch (Exception ignored) {
            }
        }
        return new ParsedTx(versionHint == null || versionHint.isEmpty() ? "未知" : versionHint,
                0, 0, Collections.emptyList(),
                "未能识别钱包版本或解析交易内容，继续操作将构成盲签！请谨慎核对。");
    }

    private static String normalizeVersion(String v) {
        if (v == null) return null;
        switch (v.trim().toLowerCase(Locale.US)) {
            case "v3r1": return "v3r1";
            case "v3r2": return "v3r2";
            case "v4r1": return "v4r1";
            case "v4r2": return "v4r2";
            case "v5beta":
            case "w5 beta":
            case "w5beta": return "v5beta";
            case "v5r1":
            case "w5": return "v5r1";
            default: return null;
        }
    }

    private static ParsedTx parseForVersion(Cell body, String v, boolean testnet) {
        switch (v) {
            case "v5r1": return parseV5R1(body, testnet);
            case "v5beta": return parseV5Beta(body, testnet);
            case "v4r1":
            case "v4r2": return parseV4(body, v, testnet);
            case "v3r1":
            case "v3r2": return parseV3(body, v, testnet);
            default: throw new IllegalArgumentException("不支持的钱包版本 " + v);
        }
    }

    private static ParsedTx parseV5R1(Cell body, boolean testnet) {
        CellSlice s = body.beginParse();
        long op = s.loadUInt(32);
        if (op != OP_SIGNED_EXTERNAL && op != OP_SIGNED_INTERNAL) {
            throw new IllegalArgumentException("W5 opcode 不匹配: 0x" + Long.toHexString(op));
        }
        s.skipBits(32); // wallet_id
        long validUntil = s.loadUInt(32);
        long seqno = s.loadUInt(32);
        List<Action> actions = new ArrayList<>();
        if (s.loadBit()) {
            actions.addAll(parseOutList(s.loadRef(), testnet));
        }
        if (s.loadBit()) {
            actions.addAll(parseExtendedActions(s, testnet));
        }
        s.requireEnd();
        if (actions.isEmpty()) throw new IllegalArgumentException("交易不包含任何操作");
        return new ParsedTx("W5 (v5r1)", validUntil, seqno, actions, null);
    }

    private static ParsedTx parseV5Beta(Cell body, boolean testnet) {
        CellSlice s = body.beginParse();
        long op = s.loadUInt(32);
        if (op != OP_SIGNED_EXTERNAL && op != OP_SIGNED_INTERNAL) {
            throw new IllegalArgumentException("W5 Beta opcode 不匹配");
        }
        s.skipBits(80); // wallet_id
        long validUntil = s.loadUInt(32);
        long seqno = s.loadUInt(32);
        if (s.loadBit()) throw new IllegalArgumentException("不支持 W5 Beta 扩展操作");
        List<Action> actions = parseOutList(s.loadRef(), testnet);
        s.requireEnd();
        if (actions.isEmpty()) throw new IllegalArgumentException("交易不包含任何操作");
        return new ParsedTx("W5 Beta", validUntil, seqno, actions, null);
    }

    private static ParsedTx parseV4(Cell body, String v, boolean testnet) {
        CellSlice s = body.beginParse();
        s.skipBits(32); // subwallet_id
        long validUntil = s.loadUInt(32);
        long seqno = s.loadUInt(32);
        int op = (int) s.loadUInt(8);
        List<Action> actions = new ArrayList<>();
        if (op == V4_OP_SEND) {
            actions.addAll(parseLegacyMessages(s, testnet));
        } else if (op == V4_OP_DEPLOY_AND_INSTALL_PLUGIN) {
            int wc = s.loadInt(8);
            BigInteger balance = s.loadCoins();
            Cell stateInit = s.loadRef();
            s.loadRef(); // body
            s.requireEnd();
            TonAddress addr = new TonAddress(wc, stateInit.hash());
            actions.add(new Action("安装钱包插件", addr.toFriendly(true, testnet),
                    formatTon(balance), null, "部署并授权插件", true,
                    "警告：该交易会给钱包安装插件，插件可支配钱包资产"));
        } else if (op == V4_OP_INSTALL_PLUGIN || op == V4_OP_REMOVE_PLUGIN) {
            int wc = s.loadInt(8);
            byte[] h = s.loadBytes(32);
            BigInteger amount = s.loadCoins();
            if (s.remainingBits() == 64) s.skipBits(64);
            s.requireEnd();
            TonAddress addr = new TonAddress(wc, h);
            boolean install = (op == V4_OP_INSTALL_PLUGIN);
            actions.add(new Action(install ? "安装钱包插件" : "移除钱包插件",
                    addr.toFriendly(true, testnet), formatTon(amount), null, null,
                    install, install ? "警告：该交易会授权钱包插件" : null));
        } else {
            throw new IllegalArgumentException("未知 v4 op=" + op);
        }
        if (actions.isEmpty()) throw new IllegalArgumentException("交易不包含任何操作");
        return new ParsedTx(v.toUpperCase(Locale.US), validUntil, seqno, actions, null);
    }

    private static ParsedTx parseV3(Cell body, String v, boolean testnet) {
        CellSlice s = body.beginParse();
        s.skipBits(32); // subwallet_id
        long validUntil = s.loadUInt(32);
        long seqno = s.loadUInt(32);
        List<Action> actions = parseLegacyMessages(s, testnet);
        if (actions.isEmpty()) throw new IllegalArgumentException("交易不包含任何操作");
        return new ParsedTx(v.toUpperCase(Locale.US), validUntil, seqno, actions, null);
    }

    private static List<Action> parseLegacyMessages(CellSlice s, boolean testnet) {
        List<Action> actions = new ArrayList<>();
        while (s.remainingRefs() > 0) {
            int sendMode = (int) s.loadUInt(8);
            actions.add(parseInternalMessage(s.loadRef(), sendMode, testnet));
        }
        s.requireEnd();
        return actions;
    }

    private static List<Action> parseOutList(Cell listCell, boolean testnet) {
        List<Action> actions = new ArrayList<>();
        CellSlice node = listCell.beginParse();
        int guard = 0;
        while (node.remainingBits() > 0 || node.remainingRefs() > 0) {
            if (++guard > 256) throw new IllegalArgumentException("OutList 过长");
            Cell prev = node.loadRef();
            long tag = node.loadUInt(32);
            if (tag != OP_OUT_ACTION_SEND_MSG) {
                throw new IllegalArgumentException("未知 OutAction tag=0x" + Long.toHexString(tag));
            }
            int sendMode = (int) node.loadUInt(8);
            Cell msg = node.loadRef();
            node.requireEnd();
            actions.add(parseInternalMessage(msg, sendMode, testnet));
            node = prev.beginParse();
        }
        Collections.reverse(actions);
        return actions;
    }

    private static List<Action> parseExtendedActions(CellSlice root, boolean testnet) {
        List<Action> actions = new ArrayList<>();
        CellSlice node = root;
        int guard = 0;
        while (true) {
            if (++guard > 32) throw new IllegalArgumentException("扩展操作过多");
            int tag = (int) node.loadUInt(8);
            if (tag == EXT_ADD_EXTENSION) {
                TonAddress addr = node.loadAddress();
                actions.add(new Action("添加钱包扩展（高危）",
                        addr == null ? "未知" : addr.toFriendly(true, testnet),
                        "-", null, null, true,
                        "高危：添加扩展后该合约可不经你的签名操作钱包！"));
            } else if (tag == EXT_DELETE_EXTENSION) {
                TonAddress addr = node.loadAddress();
                actions.add(new Action("删除钱包扩展",
                        addr == null ? "未知" : addr.toFriendly(true, testnet),
                        "-", null, null, false, null));
            } else if (tag == EXT_SET_SIGNATURE_AUTH) {
                boolean allowed = node.loadBit();
                actions.add(new Action(allowed ? "启用签名授权" : "禁用签名授权（极危）",
                        "-", "-", null, null, !allowed,
                        allowed ? null : "极危：禁用后你将无法再用卡片签名控制钱包！"));
            } else {
                throw new IllegalArgumentException("未知扩展操作 tag=" + tag);
            }
            if (node.remainingRefs() == 0) break;
            Cell next = node.loadRef();
            node.requireEnd();
            node = next.beginParse();
        }
        node.requireEnd();
        return actions;
    }

    private static Action parseInternalMessage(Cell msgCell, int sendMode, boolean testnet) {
        CellSlice s = msgCell.beginParse();
        // int_msg_info$0 ihr_disabled:Bool bounce:Bool bounced:Bool
        if (s.loadBit()) {
            throw new IllegalArgumentException("只支持内部消息 (int_msg_info)");
        }
        s.loadBit(); // ihr_disabled
        boolean bounce = s.loadBit();
        s.loadBit(); // bounced
        s.loadAddress(); // src
        TonAddress dest = s.loadAddress(); // dest
        if (dest == null) throw new IllegalArgumentException("缺少目标地址");
        BigInteger value = s.loadCoins();
        boolean hasExtra = s.loadBit(); // ExtraCurrencyCollection
        if (hasExtra) {
            throw new IllegalArgumentException("包含 ExtraCurrency，暂无法预览");
        }
        s.loadCoins(); // ihr_fee
        s.loadCoins(); // fwd_fee
        s.skipBits(64); // created_lt
        s.skipBits(32); // created_at

        // init:(Maybe (Either StateInit ^StateInit))
        boolean hasStateInit = s.loadBit();
        if (hasStateInit) {
            if (s.loadBit()) {
                s.loadRef();
            } else {
                throw new IllegalArgumentException("内联 StateInit 暂不支持解析");
            }
        }

        // body:(Either X ^X)
        Cell bodyCell = null;
        boolean bodyInRef = s.loadBit();
        if (bodyInRef) {
            bodyCell = s.loadRef();
            s.requireEnd();
        } else if (s.remainingBits() > 0 || s.remainingRefs() > 0) {
            bodyCell = sliceRemainderToCell(s);
        }

        boolean sendAll = (sendMode & SEND_MODE_CARRY_ALL_BALANCE) != 0;
        boolean destroy = (sendMode & SEND_MODE_DESTROY_IF_ZERO) != 0;
        StringBuilder danger = new StringBuilder();
        if (sendAll) danger.append("警告：sendMode 包含 128（将转出钱包全部余额）");
        if (destroy) {
            if (danger.length() > 0) danger.append("；");
            danger.append("包含 32（余额归零时销毁钱包合约）");
        }

        String destStr = dest.toFriendly(bounce, testnet);
        String amountStr = sendAll ? "全部余额" : formatTon(value);
        String title = "GRAM 转账";
        String comment = null;
        String extra = hasStateInit ? "含 StateInit（部署合约）" : null;

        if (bodyCell != null) {
            CellSlice bs = bodyCell.beginParse();
            if (bs.remainingBits() >= 32) {
                long op = bs.loadUInt(32);
                if (op == OP_TEXT_COMMENT) {
                    comment = sanitizeComment(bs.loadSnakeString());
                } else if (op == OP_JETTON_TRANSFER) {
                    title = "代币 (Jetton) 转账";
                    try {
                        bs.skipBits(64); // query_id
                        BigInteger jAmount = bs.loadCoins();
                        TonAddress recipient = bs.loadAddress();
                        TonAddress excess = bs.loadAddress();
                        bs.loadMaybeRef(); // custom_payload
                        bs.loadCoins(); // forward_ton_amount
                        Cell fwd = bs.loadBit() ? bs.loadRef()
                                : (bs.remainingBits() > 0 ? sliceRemainderToCell(bs) : null);
                        if (fwd != null) {
                            CellSlice fs = fwd.beginParse();
                            if (fs.remainingBits() >= 32 && fs.loadUInt(32) == OP_TEXT_COMMENT) {
                                comment = sanitizeComment(fs.loadSnakeString());
                            }
                        }
                        if (recipient != null) {
                            extra = "Jetton 钱包：" + dest.toShortFriendly(true, testnet)
                                    + "\n实际收款人：" + recipient.toFriendly(false, testnet)
                                    + "\n原始代币数：" + jAmount.toString() + "（未按精度换算）"
                                    + (excess != null ? "\n退费地址：" + excess.toShortFriendly(false, testnet) : "");
                            destStr = recipient.toFriendly(false, testnet);
                        }
                        amountStr = "附带 Gas " + formatTon(value);
                    } catch (Exception ignored) {
                        extra = "Jetton 转账（解析详情失败，请核对合约地址）";
                    }
                } else if (op == OP_NFT_TRANSFER) {
                    title = "NFT 转移";
                    try {
                        bs.skipBits(64); // query_id
                        TonAddress newOwner = bs.loadAddress();
                        if (newOwner != null) {
                            extra = "NFT 地址：" + dest.toShortFriendly(true, testnet)
                                    + "\n新所有者：" + newOwner.toFriendly(false, testnet);
                            destStr = newOwner.toFriendly(false, testnet);
                        }
                        amountStr = "附带 Gas " + formatTon(value);
                    } catch (Exception ignored) {
                        extra = "NFT 转移（解析详情失败）";
                    }
                } else {
                    title = String.format(Locale.US, "合约调用 (op=0x%08x)", op);
                    extra = "自定义智能合约交互" + (hasStateInit ? " + StateInit" : "");
                }
            }
        }

        return new Action(title, destStr, amountStr, comment, extra,
                danger.length() > 0, danger.length() > 0 ? danger.toString() : null);
    }

    private static Cell sliceRemainderToCell(CellSlice s) {
        int bits = s.remainingBits();
        int refsCount = s.remainingRefs();
        byte[] data = new byte[(bits + 7) / 8];
        for (int i = 0; i < bits; i++) {
            if (s.loadBit()) {
                data[i >> 3] |= (byte) (1 << (7 - (i & 7)));
            }
        }
        Cell[] refs = new Cell[refsCount];
        for (int i = 0; i < refsCount; i++) refs[i] = s.loadRef();
        return new Cell(data, bits, refs);
    }

    private static String sanitizeComment(String raw) {
        if (raw == null) return null;
        String t = raw.replace("\u0000", "").trim();
        return t.isEmpty() ? null : t;
    }

    public static String formatTon(BigInteger nanotons) {
        if (nanotons == null) return "0 GRAM";
        BigDecimal bd = new BigDecimal(nanotons).movePointLeft(9).stripTrailingZeros();
        return bd.toPlainString() + " GRAM";
    }
}
