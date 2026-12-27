package io.github.tyumint.toncardsigner.signer;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.Locale;

import io.github.tyumint.toncardsigner.ton.Boc;
import io.github.tyumint.toncardsigner.ton.Cell;
import io.github.tyumint.toncardsigner.ton.Hex;

/**
 * Tonkeeper 官方 Signer 协议编解码：
 * - 绑定到 Tonkeeper：tonkeeper://signer/link?pk=<hex>&name=<name>&local=true
 * - 接收签名请求：tonsign://v1/?network=ton&pk=<hex>&body=<boc_hex>&tn=-239&v=v5r1&seqno=...&return=...
 * - 回传签名：
 *     1) 若由 ACTION_SEND (startActivityForResult) 唤起 -> Intent extra "sign" = hex(64B)
 *     2) 若带 return 参数 -> 拉起 return?sign=<hex>
 *     3) 回退 -> 展示 tonkeeper://publish?sign=<hex> 二维码
 */
public final class SignerProtocol {

    public static final String SCHEME_TONSIGN = "tonsign";
    public static final String KEY_PK = "pk";
    public static final String KEY_BODY = "body";
    public static final String KEY_V = "v";
    public static final String KEY_SEQNO = "seqno";
    public static final String KEY_RETURN = "return";
    public static final String KEY_SIGN = "sign";
    public static final String KEY_NAME = "name";
    public static final String KEY_LOCAL = "local";

    public static final class SignRequest {
        public final Uri rawUri;
        public final byte[] publicKey;
        public final String publicKeyHex;
        public final Cell bodyCell;
        public final byte[] bodyHash;
        public final String walletVersion;
        public final int seqno;
        public final boolean testnet;
        public final Uri returnUri;

        public SignRequest(Uri rawUri, byte[] publicKey, Cell bodyCell,
                           String walletVersion, int seqno, boolean testnet, Uri returnUri) {
            this.rawUri = rawUri;
            this.publicKey = publicKey;
            this.publicKeyHex = Hex.encode(publicKey);
            this.bodyCell = bodyCell;
            this.bodyHash = bodyCell.hash();
            this.walletVersion = walletVersion;
            this.seqno = seqno;
            this.testnet = testnet;
            this.returnUri = returnUri;
        }
    }

    private SignerProtocol() { }

    public static SignRequest parseSignUri(Uri uri) {
        if (uri == null || !SCHEME_TONSIGN.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("不是有效的 tonsign:// 链接");
        }
        String auth = uri.getAuthority();
        if (auth != null && !auth.isEmpty() && !"v1".equalsIgnoreCase(auth)) {
            throw new IllegalArgumentException("不支持的 Signer 协议版本: " + auth);
        }
        String pkHex = uri.getQueryParameter(KEY_PK);
        String bodyHex = uri.getQueryParameter(KEY_BODY);
        if (pkHex == null || pkHex.trim().isEmpty()) {
            throw new IllegalArgumentException("签名请求缺少 pk 参数");
        }
        if (bodyHex == null || bodyHex.trim().isEmpty()) {
            throw new IllegalArgumentException("签名请求缺少 body 参数");
        }
        byte[] pk = Hex.decode(pkHex);
        if (pk.length != 32) {
            throw new IllegalArgumentException("公钥长度必须是 32 字节");
        }
        Cell body = Boc.parseHex(bodyHex);

        // Tonkeeper 发出的参数：tn=-239 (主网) / -3 (测试网)；旧版可能用 network=mainnet/testnet
        String tn = uri.getQueryParameter("tn");
        String netParam = uri.getQueryParameter("network");
        boolean testnet = false;
        if (tn != null && !tn.isEmpty()) {
            testnet = !("-239".equals(tn) || "mainnet".equalsIgnoreCase(tn));
        } else if (netParam != null && !netParam.isEmpty()) {
            String lower = netParam.toLowerCase(Locale.US);
            testnet = "testnet".equals(lower) || "-3".equals(lower);
        }

        String v = uri.getQueryParameter(KEY_V);
        if (v == null) v = "";
        int seqno = -1;
        String seqStr = uri.getQueryParameter(KEY_SEQNO);
        if (seqStr != null && !seqStr.isEmpty()) {
            try {
                seqno = Integer.parseInt(seqStr);
            } catch (NumberFormatException ignored) {
            }
        }

        String ret = uri.getQueryParameter(KEY_RETURN);
        Uri returnUri = (ret != null && !ret.trim().isEmpty()) ? Uri.parse(ret.trim()) : null;
        return new SignRequest(uri, pk, body, v, seqno, testnet, returnUri);
    }

    public static Uri buildLinkUri(String publicKeyHex, String name, boolean localDevice) {
        String safeName = (name == null || name.trim().isEmpty()) ? "J3R180 Card" : name.trim();
        Uri.Builder b = Uri.parse("tonkeeper://signer/link").buildUpon()
                .appendQueryParameter(KEY_PK, publicKeyHex.toLowerCase(Locale.US))
                .appendQueryParameter(KEY_NAME, safeName);
        if (localDevice) {
            b.appendQueryParameter(KEY_LOCAL, "true");
        }
        return b.build();
    }

    public static Uri buildPublishUri(byte[] signature64) {
        return Uri.parse("tonkeeper://publish").buildUpon()
                .appendQueryParameter(KEY_SIGN, Hex.encode(signature64))
                .build();
    }

    public static Uri buildReturnUri(Uri returnUri, byte[] signature64) {
        return returnUri.buildUpon()
                .appendQueryParameter(KEY_SIGN, Hex.encode(signature64))
                .build();
    }

    /** 尝试拉起本机 Tonkeeper（先尝试官方包名 com.ton_keeper，再尝试任意处理 tonkeeper:// 的 App）。 */
    public static boolean openInTonkeeper(Context context, Uri uri) {
        Intent targeted = new Intent(Intent.ACTION_VIEW, uri);
        targeted.setPackage("com.ton_keeper");
        targeted.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(targeted);
            return true;
        } catch (RuntimeException ignored) {
        }
        Intent generic = new Intent(Intent.ACTION_VIEW, uri);
        generic.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(generic);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
