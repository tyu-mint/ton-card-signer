package io.github.tyumint.toncardsigner.ui;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 内存级卡片状态缓存与脱敏 APDU 日志（不落盘、不记录任何 PIN/seed/助记词）。
 */
public final class CardSessionStore {

    public static final String PUBLIC_TEST_SEED_PUBKEY =
            "8a88e3dd7409f195fd52db2d3cba5d72ca6709bf1d94121bf3748801b40f6f5c";

    private static boolean hasRead;
    private static int appletVersion = 1;
    private static int cardState = 0;
    private static int pinTriesLeft = 5;
    private static String publicKeyHex;
    private static String walletName = "J3R180 Card";
    private static final StringBuilder logBuf = new StringBuilder();

    private CardSessionStore() { }

    public static synchronized void update(int version, int state, int triesLeft, String pubkeyHex) {
        hasRead = true;
        appletVersion = version;
        cardState = state;
        pinTriesLeft = triesLeft;
        publicKeyHex = pubkeyHex;
    }

    public static synchronized void updatePubkeyOnly(String pubkeyHex) {
        hasRead = true;
        cardState = 2;
        publicKeyHex = pubkeyHex;
    }

    public static synchronized void markReset() {
        hasRead = true;
        cardState = 0;
        pinTriesLeft = 5;
        publicKeyHex = null;
    }

    public static synchronized boolean hasRead() { return hasRead; }
    public static synchronized int appletVersion() { return appletVersion; }
    public static synchronized int cardState() { return cardState; }
    public static synchronized int pinTriesLeft() { return pinTriesLeft; }
    public static synchronized String publicKeyHex() { return publicKeyHex; }
    public static synchronized String walletName() { return walletName; }
    public static synchronized void setWalletName(String name) {
        if (name != null && !name.trim().isEmpty()) walletName = name.trim();
    }

    public static synchronized boolean isPublicTestSeed() {
        return publicKeyHex != null && PUBLIC_TEST_SEED_PUBKEY.equalsIgnoreCase(publicKeyHex);
    }

    public static synchronized void appendLog(String line) {
        if (logBuf.length() > 6000) logBuf.setLength(0);
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logBuf.append('[').append(ts).append("] ").append(line).append('\n');
    }

    public static synchronized String getLog() {
        return logBuf.length() == 0 ? "暂无通信记录" : logBuf.toString();
    }
}
