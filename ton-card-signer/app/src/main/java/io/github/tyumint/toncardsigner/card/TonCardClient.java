package io.github.tyumint.toncardsigner.card;

import android.nfc.Tag;
import android.nfc.tech.IsoDep;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

import io.github.tyumint.toncardsigner.ton.Hex;

/**
 * J3R180 TonWalletApplet (AID F0544F4E57414C01) 的 NFC IsoDep 客户端。
 * 遵循单次贴卡原则：不缓存 Tag，写操作断卡不自动重试，APDU 日志自动脱敏。
 */
public final class TonCardClient implements Closeable {

    public static final byte[] APPLET_AID = Hex.decode("F0544F4E57414C01");

    public static final int INS_GET_INFO = 0x01;
    public static final int INS_SET_PIN = 0x02;
    public static final int INS_VERIFY_PIN = 0x03;
    public static final int INS_CHANGE_PIN = 0x04;
    public static final int INS_GENERATE_KEY = 0x10;
    public static final int INS_IMPORT_KEY = 0x11;
    public static final int INS_GET_PUBLIC_KEY = 0x12;
    public static final int INS_SIGN = 0x20;
    public static final int INS_RESET = 0x30;

    public static final int STATE_NO_PIN = 0;
    public static final int STATE_NO_KEY = 1;
    public static final int STATE_READY = 2;

    private static final int TIMEOUT_MS = 15_000;

    public interface Logger {
        void log(String line);
    }

    public static final class CardInfo {
        public final int version;
        public final int state;
        public final int pinTriesLeft;

        public CardInfo(int version, int state, int pinTriesLeft) {
            this.version = version;
            this.state = state;
            this.pinTriesLeft = pinTriesLeft;
        }

        public String stateLabel() {
            switch (state) {
                case STATE_NO_PIN: return "未设置 PIN";
                case STATE_NO_KEY: return "已设 PIN，暂无密钥";
                case STATE_READY: return "就绪（已有密钥）";
                default: return "未知状态 (" + state + ")";
            }
        }
    }

    public static final class ApduException extends IOException {
        public final int sw;
        public final String command;

        public ApduException(String command, int sw) {
            super(command + " 失败 (SW=" + swHex(sw) + ")：" + explainSw(sw));
            this.command = command;
            this.sw = sw;
        }

        public boolean isWrongPin() {
            return (sw & 0xFFF0) == 0x63C0;
        }

        public int pinTriesRemaining() {
            return isWrongPin() ? (sw & 0x0F) : -1;
        }
    }

    private final IsoDep iso;
    private final Logger logger;

    private TonCardClient(IsoDep iso, Logger logger) {
        this.iso = iso;
        this.logger = logger;
    }

    public static TonCardClient connectAndSelect(Tag tag, Logger logger) throws IOException {
        IsoDep iso = IsoDep.get(tag);
        if (iso == null) {
            throw new IOException("该卡片不支持 IsoDep，不是 JavaCard 智能卡");
        }
        iso.setTimeout(TIMEOUT_MS);
        iso.connect();
        TonCardClient client = new TonCardClient(iso, logger);
        try {
            Resp sel = client.send("SELECT", buildSelectApdu(), false);
            if (sel.sw != 0x9000) {
                throw new ApduException("SELECT", sel.sw);
            }
            return client;
        } catch (IOException e) {
            client.close();
            throw e;
        }
    }

    public CardInfo getInfo() throws IOException {
        Resp r = send("GET_INFO", buildCmd(INS_GET_INFO, null), false);
        if (r.sw != 0x9000 || r.data.length < 3) {
            throw new ApduException("GET_INFO", r.sw);
        }
        return new CardInfo(r.data[0] & 0xFF, r.data[1] & 0xFF, r.data[2] & 0xFF);
    }

    public void setPin(byte[] pin) throws IOException {
        checkPinBytes(pin);
        Resp r = send("SET_PIN", buildCmd(INS_SET_PIN, pin), true);
        if (r.sw != 0x9000) throw new ApduException("SET_PIN", r.sw);
    }

    public void verifyPin(byte[] pin) throws IOException {
        checkPinBytes(pin);
        Resp r = send("VERIFY_PIN", buildCmd(INS_VERIFY_PIN, pin), true);
        if (r.sw != 0x9000) throw new ApduException("VERIFY_PIN", r.sw);
    }

    public void changePin(byte[] oldPin, byte[] newPin) throws IOException {
        checkPinBytes(oldPin);
        checkPinBytes(newPin);
        byte[] payload = new byte[1 + oldPin.length + newPin.length];
        payload[0] = (byte) oldPin.length;
        System.arraycopy(oldPin, 0, payload, 1, oldPin.length);
        System.arraycopy(newPin, 0, payload, 1 + oldPin.length, newPin.length);
        try {
            Resp r = send("CHANGE_PIN", buildCmd(INS_CHANGE_PIN, payload), true);
            if (r.sw != 0x9000) throw new ApduException("CHANGE_PIN", r.sw);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    public byte[] getPublicKey() throws IOException {
        Resp r = send("GET_PUBLIC_KEY", buildCmd(INS_GET_PUBLIC_KEY, null), false);
        if (r.sw != 0x9000 || r.data.length != 32) {
            throw new ApduException("GET_PUBLIC_KEY", r.sw);
        }
        return r.data;
    }

    public byte[] generateKey() throws IOException {
        Resp r = send("GENERATE_KEY", buildCmd(INS_GENERATE_KEY, null), false);
        if (r.sw != 0x9000 || r.data.length != 32) {
            throw new ApduException("GENERATE_KEY", r.sw);
        }
        return r.data;
    }

    public byte[] importKey(byte[] seed32) throws IOException {
        if (seed32 == null || seed32.length != 32) {
            throw new IllegalArgumentException("seed 必须是 32 字节");
        }
        byte[] apdu = buildCmd(INS_IMPORT_KEY, seed32);
        try {
            Resp r = send("IMPORT_KEY", apdu, true);
            if (r.sw != 0x9000 || r.data.length != 32) {
                throw new ApduException("IMPORT_KEY", r.sw);
            }
            return r.data;
        } finally {
            Arrays.fill(apdu, (byte) 0);
        }
    }

    public byte[] sign(byte[] hash32) throws IOException {
        if (hash32 == null || hash32.length != 32) {
            throw new IllegalArgumentException("待签 hash 必须是 32 字节");
        }
        Resp r = send("SIGN", buildCmd(INS_SIGN, hash32), false);
        if (r.sw != 0x9000 || r.data.length != 64) {
            throw new ApduException("SIGN", r.sw);
        }
        return r.data;
    }

    public void reset() throws IOException {
        Resp r = send("RESET", buildCmd(INS_RESET, null), false);
        if (r.sw != 0x9000) throw new ApduException("RESET", r.sw);
    }

    @Override
    public void close() {
        try {
            iso.close();
        } catch (IOException ignored) {
        }
    }

    private static void checkPinBytes(byte[] pin) {
        if (pin == null || pin.length < 4 || pin.length > 8) {
            throw new IllegalArgumentException("PIN 长度必须是 4-8 字节");
        }
    }

    private static final class Resp {
        final byte[] data;
        final int sw;

        Resp(byte[] data, int sw) {
            this.data = data;
            this.sw = sw;
        }
    }

    private Resp send(String name, byte[] apdu, boolean secret) throws IOException {
        log("→ " + name + (secret
                ? " [已脱敏, dataLen=" + Math.max(0, apdu.length - 6) + "]"
                : " " + Hex.encode(apdu)));
        long t0 = System.nanoTime();
        byte[] raw = iso.transceive(apdu);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        int sw;
        byte[] data;
        if (raw != null && raw.length >= 2) {
            sw = ((raw[raw.length - 2] & 0xFF) << 8) | (raw[raw.length - 1] & 0xFF);
            data = Arrays.copyOf(raw, raw.length - 2);
        } else {
            sw = -1;
            data = new byte[0];
        }
        log("← SW=" + swHex(sw) + " len=" + data.length + " (" + ms + " ms)");
        return new Resp(data, sw);
    }

    private void log(String s) {
        if (logger != null) logger.log(s);
    }

    private static byte[] buildSelectApdu() {
        byte[] apdu = new byte[6 + APPLET_AID.length];
        apdu[0] = 0x00;
        apdu[1] = (byte) 0xA4;
        apdu[2] = 0x04;
        apdu[3] = 0x00;
        apdu[4] = (byte) APPLET_AID.length;
        System.arraycopy(APPLET_AID, 0, apdu, 5, APPLET_AID.length);
        apdu[apdu.length - 1] = 0x00;
        return apdu;
    }

    private static byte[] buildCmd(int ins, byte[] data) {
        if (data == null || data.length == 0) {
            return new byte[]{(byte) 0x80, (byte) ins, 0x00, 0x00, 0x00};
        }
        byte[] apdu = new byte[6 + data.length];
        apdu[0] = (byte) 0x80;
        apdu[1] = (byte) ins;
        apdu[2] = 0x00;
        apdu[3] = 0x00;
        apdu[4] = (byte) data.length;
        System.arraycopy(data, 0, apdu, 5, data.length);
        apdu[apdu.length - 1] = 0x00;
        return apdu;
    }

    public static String swHex(int sw) {
        return sw < 0 ? "????" : String.format(Locale.US, "%04X", sw);
    }

    public static String explainSw(int sw) {
        if ((sw & 0xFFF0) == 0x63C0) {
            int left = sw & 0x0F;
            return left == 0
                    ? "PIN 已错误 5 次并永久锁定，只能重装 Applet"
                    : "PIN 错误，还剩 " + left + " 次机会";
        }
        switch (sw) {
            case 0x9000: return "成功";
            case 0x6982: return "未验证 PIN（安全状态不满足）";
            case 0x6985: return "当前卡片状态不允许该操作";
            case 0x6700: return "数据长度不正确";
            case 0x6A82: return "未找到 TonWalletApplet（卡片上未安装）";
            case 0x6D00: return "不支持的指令";
            case 0x6E00: return "不支持的 CLA";
            case 0x6F00: return "卡片内部错误";
            default: return "未知状态字";
        }
    }
}
