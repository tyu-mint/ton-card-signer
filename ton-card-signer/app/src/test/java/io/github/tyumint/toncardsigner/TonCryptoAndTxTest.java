package io.github.tyumint.toncardsigner;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.Test;
import org.ton.ton4j.address.Address;
import org.ton.ton4j.cell.CellBuilder;
import org.ton.ton4j.mnemonic.Mnemonic;
import org.ton.ton4j.mnemonic.Pair;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

import io.github.tyumint.toncardsigner.ton.Boc;
import io.github.tyumint.toncardsigner.ton.Cell;
import io.github.tyumint.toncardsigner.ton.Hex;
import io.github.tyumint.toncardsigner.ton.TonAddress;
import io.github.tyumint.toncardsigner.ton.TonMnemonic;
import io.github.tyumint.toncardsigner.ton.TxParser;

/**
 * 与官方 ton4j 交叉校验：确保 BOC 解析、Cell 哈希、TON 24 词助记词派生、
 * Ed25519 公钥/验签、TON 地址编码、W5/V4R2 交易预览解析全部 100% 精确一致。
 */
public class TonCryptoAndTxTest {

    private List<String> loadWordlist() throws Exception {
        List<String> words = Files.readAllLines(
                Paths.get("src/main/assets/bip39_english.txt"), StandardCharsets.UTF_8);
        assertEquals(2048, words.size());
        return words;
    }

    @Test
    public void testPublicTestSeedMatchesJ3R180Card() {
        byte[] seed = new byte[32];
        Arrays.fill(seed, (byte) 0x01);
        byte[] pub = TonMnemonic.derivePublicKey(seed);
        assertEquals(
                "8a88e3dd7409f195fd52db2d3cba5d72ca6709bf1d94121bf3748801b40f6f5c",
                Hex.encode(pub));

        // 验签自检
        byte[] msg = new byte[32];
        Arrays.fill(msg, (byte) 0x42);
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, new Ed25519PrivateKeyParameters(seed, 0));
        signer.update(msg, 0, msg.length);
        byte[] sig = signer.generateSignature();

        assertTrue(TonMnemonic.verifyEd25519(pub, msg, sig));
        sig[0] ^= 0x01;
        assertFalse(TonMnemonic.verifyEd25519(pub, msg, sig));
    }

    @Test
    public void testMnemonicCrossCheckWithTon4j() throws Exception {
        List<String> wordlist = loadWordlist();
        // 1. 我们生成的 24 词 -> ton4j 必须认可，且派生的 seed 和公钥完全一致
        List<String> words = TonMnemonic.generate(wordlist);
        assertTrue(TonMnemonic.isValid(words, ""));
        assertTrue(Mnemonic.isValid(words, ""));

        byte[] ourSeed = TonMnemonic.toSeed32(words, "");
        byte[] ourPub = TonMnemonic.derivePublicKey(ourSeed);

        Pair ton4jPair = Mnemonic.toKeyPair(words);
        assertArrayEquals("32B seed 与 ton4j 一致", ton4jPair.getSecretKey(), ourSeed);
        assertArrayEquals("32B pubkey 与 ton4j 一致", ton4jPair.getPublicKey(), ourPub);

        // 2. ton4j 生成的 24 词 -> 我们的 parseAndValidate 与派生完全一致
        List<String> refWords = Mnemonic.generate(24);
        String joined = String.join(" ", refWords);
        List<String> parsed = TonMnemonic.parseAndValidate(joined, wordlist);
        assertEquals(refWords, parsed);
        Pair refPair = Mnemonic.toKeyPair(refWords);
        assertArrayEquals(refPair.getPublicKey(),
                TonMnemonic.derivePublicKey(TonMnemonic.toSeed32(parsed, "")));
    }

    @Test
    public void testBocHashCrossCheckWithTon4j() {
        // 构造含非字节对齐位数 + 多层嵌套 ref 的复杂 Cell
        org.ton.ton4j.cell.Cell leaf1 = CellBuilder.beginCell()
                .storeUint(0x12345, 17)
                .storeBit(true)
                .storeString("hello J3R180")
                .endCell();
        org.ton.ton4j.cell.Cell leaf2 = CellBuilder.beginCell()
                .storeUint(0xABCDEF, 25)
                .endCell();
        org.ton.ton4j.cell.Cell root = CellBuilder.beginCell()
                .storeUint(0x7369676eL, 32)
                .storeUint(5, 3)
                .storeRef(leaf1)
                .storeRef(leaf2)
                .endCell();

        // 测试带 CRC、不带 CRC、带 index 的多种 BOC 编码
        boolean[][] flagCombos = {
                {false, false}, {false, true}, {true, false}, {true, true}
        };
        for (boolean[] combo : flagCombos) {
            byte[] bocBytes = root.toBoc(combo[0], combo[1]);
            Cell parsed = Boc.parse(bocBytes);
            assertArrayEquals("Cell representation hash 必须与 ton4j 逐字节一致",
                    root.getHash(), parsed.hash());
        }
    }

    @Test
    public void testAddressEncodingCrossCheckWithTon4j() {
        byte[] hash = new byte[32];
        for (int i = 0; i < 32; i++) hash[i] = (byte) (i * 7 + 3);
        TonAddress our = new TonAddress(0, hash);
        Address ref = Address.of("0:" + Hex.encode(hash));

        assertEquals(ref.toBounceable(), our.toFriendly(true, false));
        assertEquals(ref.toNonBounceable(), our.toFriendly(false, false));
        assertEquals(ref.toBounceableTestnet(), our.toFriendly(true, true));
        assertEquals(ref.toNonBounceableTestnet(), our.toFriendly(false, true));
    }

    @Test
    public void testParseV4R2AndW5Transactions() {
        byte[] destHash = new byte[32];
        Arrays.fill(destHash, (byte) 0xAB);
        Address destAddr = Address.of("0:" + Hex.encode(destHash));

        // 构造内部消息（1.5 TON + 文本备注 "coffee"）
        org.ton.ton4j.cell.Cell commentCell = CellBuilder.beginCell()
                .storeUint(0, 32)
                .storeString("coffee")
                .endCell();

        org.ton.ton4j.cell.Cell intMsg = CellBuilder.beginCell()
                .storeBit(false) // int_msg_info$0
                .storeBit(true)  // ihr_disabled
                .storeBit(false) // bounce = false
                .storeBit(false) // bounced
                .storeAddress(null) // src = addr_none
                .storeAddress(destAddr)
                .storeCoins(BigInteger.valueOf(1_500_000_000L)) // 1.5 TON
                .storeBit(false) // no extra currencies
                .storeCoins(BigInteger.ZERO) // ihr_fee
                .storeCoins(BigInteger.ZERO) // fwd_fee
                .storeUint(0, 64) // created_lt
                .storeUint(0, 32) // created_at
                .storeBit(false) // no stateInit
                .storeBit(true)  // body in ref
                .storeRef(commentCell)
                .endCell();

        // 1) V4R2 未签名 body
        org.ton.ton4j.cell.Cell v4Body = CellBuilder.beginCell()
                .storeUint(698983191L, 32) // subwallet_id
                .storeUint(1800000000L, 32) // valid_until
                .storeUint(7, 32) // seqno
                .storeUint(0, 8) // op = send
                .storeUint(3, 8) // sendMode = 3
                .storeRef(intMsg)
                .endCell();

        Cell parsedV4Cell = Boc.parse(v4Body.toBoc(false));
        assertArrayEquals(v4Body.getHash(), parsedV4Cell.hash());
        TxParser.ParsedTx v4Tx = TxParser.parse(parsedV4Cell, "v4r2", false);
        assertEquals("V4R2", v4Tx.walletVersion);
        assertEquals(7L, v4Tx.seqno);
        assertFalse(v4Tx.hasDanger());
        assertEquals(1, v4Tx.actions.size());
        assertEquals("1.5 GRAM", v4Tx.actions.get(0).amountText);
        assertEquals(destAddr.toNonBounceable(), v4Tx.actions.get(0).destination);
        assertEquals("coffee", v4Tx.actions.get(0).comment);

        // 2) W5 (v5r1) 未签名 body，测试高危 sendMode=128（全额转出）
        org.ton.ton4j.cell.Cell emptyList = CellBuilder.beginCell().endCell();
        org.ton.ton4j.cell.Cell outList = CellBuilder.beginCell()
                .storeRef(emptyList)
                .storeUint(0x0ec3c86dL, 32) // action_send_msg
                .storeUint(128, 8) // carry all balance
                .storeRef(intMsg)
                .endCell();
        org.ton.ton4j.cell.Cell w5Body = CellBuilder.beginCell()
                .storeUint(0x7369676eL, 32) // signed_external
                .storeUint(2147483409L, 32) // wallet_id
                .storeUint(1800000000L, 32) // valid_until
                .storeUint(12, 32) // seqno
                .storeBit(true) // has outList
                .storeRef(outList)
                .storeBit(false) // no extended actions
                .endCell();

        Cell parsedW5Cell = Boc.parse(w5Body.toBoc(false));
        assertArrayEquals(w5Body.getHash(), parsedW5Cell.hash());
        TxParser.ParsedTx w5Tx = TxParser.parse(parsedW5Cell, "v5r1", false);
        assertEquals("W5 (v5r1)", w5Tx.walletVersion);
        assertEquals(12L, w5Tx.seqno);
        assertTrue(w5Tx.hasDanger());
        assertEquals(1, w5Tx.actions.size());
        assertEquals("全部余额", w5Tx.actions.get(0).amountText);
        assertNotNull(w5Tx.actions.get(0).dangerReason);
    }
}
