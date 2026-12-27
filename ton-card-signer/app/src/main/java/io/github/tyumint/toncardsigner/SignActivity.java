package io.github.tyumint.toncardsigner;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

import io.github.tyumint.toncardsigner.card.TonCardClient;
import io.github.tyumint.toncardsigner.signer.QrUtil;
import io.github.tyumint.toncardsigner.signer.SignerProtocol;
import io.github.tyumint.toncardsigner.ton.Hex;
import io.github.tyumint.toncardsigner.ton.TonMnemonic;
import io.github.tyumint.toncardsigner.ton.TxParser;
import io.github.tyumint.toncardsigner.ui.CardSessionStore;
import io.github.tyumint.toncardsigner.ui.EdgeToEdgeHelper;
import io.github.tyumint.toncardsigner.ui.NfcScanDialog;
import io.github.tyumint.toncardsigner.ui.PredictiveBackHelper;

/**
 * 接收 Tonkeeper tonsign://v1/ 请求的签名确认页（Stitch Design System）。
 * 1. 明文解析交易详情，完整展示目标地址与高危提示；
 * 2. 贴卡前严格比对卡公钥与请求 pk；
 * 3. 卡内 Ed25519 签名 + 手机端 BouncyCastle 本地验签；
 * 4. 完美兼容 ACTION_SEND (setResult)、ACTION_VIEW (return URI) 和二维码回退。
 */
public class SignActivity extends AppCompatActivity implements NfcAdapter.ReaderCallback {

    private NfcAdapter nfc;
    private NfcScanDialog scanDialog;
    private SignerProtocol.SignRequest request;
    private boolean fromActionSend;

    private EditText signPinInput;
    private View signPinSection;
    private View signFooterBar;
    private View qrResultCard;
    private ImageView qrResultImage;

    private volatile boolean armed;
    private volatile boolean busy;
    private volatile byte[] pendingPin;
    private Uri lastPublishUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_sign);
        EdgeToEdgeHelper.applyRootInsets(this);
        PredictiveBackHelper.attach(this, () -> {
            clearPin();
            setResult(RESULT_CANCELED);
            finish();
        });

        nfc = NfcAdapter.getDefaultAdapter(this);
        scanDialog = new NfcScanDialog(this);

        signPinInput = findViewById(R.id.signPinInput);
        signPinSection = findViewById(R.id.signPinSection);
        signFooterBar = findViewById(R.id.signFooterBar);
        qrResultCard = findViewById(R.id.qrResultCard);
        qrResultImage = findViewById(R.id.qrResultImage);

        TextView triesTv = findViewById(R.id.signPinTriesText);
        if (CardSessionStore.hasRead()) {
            triesTv.setText("剩余 " + CardSessionStore.pinTriesLeft() + " 次");
        }

        Intent intent = getIntent();
        fromActionSend = Intent.ACTION_SEND.equals(intent.getAction());
        Uri uri = intent.getData();

        if (uri != null && (uri.getQuery() == null || uri.getQuery().isEmpty())) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        try {
            request = SignerProtocol.parseSignUri(uri);
        } catch (Exception e) {
            Toast.makeText(this, "签名请求无效：" + e.getMessage(), Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
            return;
        }

        renderTransaction();

        findViewById(R.id.btnBackSign).setOnClickListener(v -> {
            clearPin();
            setResult(RESULT_CANCELED);
            finish();
        });
        findViewById(R.id.btnConfirmSignScan).setOnClickListener(v -> startSignFlow());
        findViewById(R.id.btnOpenTonkeeperPublish).setOnClickListener(v -> {
            if (lastPublishUri != null && !SignerProtocol.openInTonkeeper(this, lastPublishUri)) {
                Toast.makeText(this, "未检测到本机 Tonkeeper，请扫码发布", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.btnCloseAfterQr).setOnClickListener(v -> finish());
    }

    private void renderTransaction() {
        TextView networkBadge = findViewById(R.id.networkBadge);
        TextView txMetaText = findViewById(R.id.txMetaText);
        View dangerBannerCard = findViewById(R.id.dangerBannerCard);
        TextView dangerBannerText = findViewById(R.id.dangerBannerText);
        LinearLayout actionsContainer = findViewById(R.id.actionsContainer);
        TextView toggleCryptoDetails = findViewById(R.id.toggleCryptoDetails);
        TextView cryptoDetailsText = findViewById(R.id.cryptoDetailsText);

        if (request.testnet) {
            networkBadge.setText("TON Testnet");
            networkBadge.setBackgroundResource(R.drawable.bg_pill_warning);
            networkBadge.setTextColor(ContextCompat.getColor(this, R.color.on_warning));
            networkBadge.setPadding(dp(10), dp(3), dp(10), dp(3));
        } else {
            networkBadge.setText("TON Mainnet");
        }

        TxParser.ParsedTx parsed = TxParser.parse(request.bodyCell, request.walletVersion, request.testnet);

        StringBuilder meta = new StringBuilder();
        meta.append(parsed.walletVersion);
        long seq = parsed.seqno > 0 ? parsed.seqno : request.seqno;
        if (seq >= 0) meta.append(" · seqno ").append(seq);
        if (parsed.validUntil > 0) {
            String time = new SimpleDateFormat("MM-dd HH:mm", Locale.US)
                    .format(new Date(parsed.validUntil * 1000L));
            meta.append(" · 有效至 ").append(time);
        }
        txMetaText.setText(meta.toString());

        if (parsed.parseWarning != null) {
            dangerBannerCard.setVisibility(View.VISIBLE);
            dangerBannerText.setText(parsed.parseWarning);
        } else if (parsed.hasDanger()) {
            dangerBannerCard.setVisibility(View.VISIBLE);
            dangerBannerText.setText("本交易包含高风险操作，请仔细核对下方每一项详情后再贴卡签名。");
        }

        actionsContainer.removeAllViews();
        int idx = 0;
        for (TxParser.Action action : parsed.actions) {
            if (idx > 0) actionsContainer.addView(createDivider());
            actionsContainer.addView(buildActionBlock(idx + 1, parsed.actions.size(), action));
            idx++;
        }

        cryptoDetailsText.setText("请求公钥：\n" + request.publicKeyHex
                + "\n\n待签 Hash (32B)：\n" + Hex.encode(request.bodyHash));
        toggleCryptoDetails.setOnClickListener(v -> {
            boolean show = cryptoDetailsText.getVisibility() != View.VISIBLE;
            cryptoDetailsText.setVisibility(show ? View.VISIBLE : View.GONE);
            toggleCryptoDetails.setText(show ? "收起签名哈希与公钥 ▴" : "展开签名哈希与公钥核对 ▾");
        });
    }

    private View buildActionBlock(int index, int total, TxParser.Action action) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, index > 1 ? dp(12) : 0, 0, dp(4));

        // 类型 + 金额行
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView title = new TextView(this);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        title.setText((total > 1 ? "#" + index + " " : "") + action.title);
        title.setTextColor(ContextCompat.getColor(this,
                action.dangerous ? R.color.error : R.color.on_surface_variant));
        title.setTextSize(14);
        topRow.addView(title);

        if (action.amountText != null && !"-".equals(action.amountText)) {
            TextView amt = new TextView(this);
            amt.setText(action.amountText);
            amt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            amt.setTextColor(ContextCompat.getColor(this,
                    action.dangerous ? R.color.error : R.color.on_surface));
            amt.setTextSize(15);
            topRow.addView(amt);
        }
        box.addView(topRow);

        // 完整接收地址
        if (action.destination != null && !"-".equals(action.destination)) {
            box.addView(createDividerWithMargin());
            TextView lbl = new TextView(this);
            lbl.setText("接收地址");
            lbl.setTextColor(ContextCompat.getColor(this, R.color.on_surface_variant));
            lbl.setTextSize(13);
            box.addView(lbl);

            TextView dest = new TextView(this);
            dest.setText(action.destination);
            dest.setTypeface(Typeface.MONOSPACE);
            dest.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            dest.setTextSize(12);
            dest.setPadding(0, dp(4), 0, 0);
            dest.setTextIsSelectable(true);
            box.addView(dest);
        }

        // 备注
        if (action.comment != null && !action.comment.isEmpty()) {
            box.addView(createDividerWithMargin());
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView lbl = new TextView(this);
            lbl.setText("备注");
            lbl.setTextColor(ContextCompat.getColor(this, R.color.on_surface_variant));
            lbl.setTextSize(13);
            row.addView(lbl);

            TextView val = new TextView(this);
            val.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            val.setGravity(android.view.Gravity.END);
            val.setText(action.comment);
            val.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            val.setTextSize(13);
            val.setPadding(dp(12), 0, 0, 0);
            row.addView(val);
            box.addView(row);
        }

        // 扩展详情（Jetton/NFT/StateInit）
        if (action.extraDetail != null && !action.extraDetail.isEmpty()) {
            TextView ext = new TextView(this);
            ext.setText(action.extraDetail);
            ext.setTypeface(Typeface.MONOSPACE);
            ext.setTextColor(ContextCompat.getColor(this, R.color.on_surface_variant));
            ext.setTextSize(11);
            ext.setBackgroundResource(R.drawable.bg_code_block);
            ext.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            box.addView(ext, lp);
        }

        // 单条高危警示
        if (action.dangerReason != null) {
            TextView warn = new TextView(this);
            warn.setText(action.dangerReason);
            warn.setTextColor(ContextCompat.getColor(this, R.color.on_error_container));
            warn.setBackgroundResource(R.drawable.bg_pill_error_container);
            warn.setTextSize(12);
            warn.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            box.addView(warn, lp);
        }
        return box;
    }

    private View createDivider() {
        View v = new View(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(10);
        v.setLayoutParams(lp);
        v.setBackgroundColor(ContextCompat.getColor(this, R.color.outline_variant));
        return v;
    }

    private View createDividerWithMargin() {
        View v = new View(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        v.setLayoutParams(lp);
        v.setBackgroundColor(ContextCompat.getColor(this, R.color.outline_variant));
        return v;
    }

    private void startSignFlow() {
        if (busy) return;
        if (nfc == null || !nfc.isEnabled()) {
            Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
            return;
        }
        String pinStr = signPinInput.getText().toString().trim();
        if (pinStr.length() < 4 || pinStr.length() > 8 || !pinStr.matches("\\d+")) {
            Toast.makeText(this, "请输入 4–8 位数字硬件 PIN 码", Toast.LENGTH_SHORT).show();
            return;
        }
        clearPin();
        pendingPin = pinStr.getBytes(StandardCharsets.US_ASCII);
        armed = true;
        scanDialog.showWaiting("操作执行中", null, () -> {
                    armed = false;
                    clearPin();
                });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (nfc != null) {
            nfc.enableReaderMode(this, this,
                    NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null);
        }
    }

    @Override
    protected void onPause() {
        if (nfc != null) nfc.disableReaderMode(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        scanDialog.dismiss();
        clearPin();
        super.onDestroy();
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        if (!armed || busy) return;
        armed = false;
        busy = true;
        final byte[] pin = pendingPin;
        pendingPin = null;

        scanDialog.updateProgress(20, "操作执行中", null);

        new Thread(() -> {
            try (TonCardClient client = TonCardClient.connectAndSelect(tag, CardSessionStore::appendLog)) {
                CardSessionStore.appendLog("— SIGN —");
                TonCardClient.CardInfo info = client.getInfo();
                if (info.state != TonCardClient.STATE_READY) {
                    scanDialog.showError("卡片未就绪", "当前状态：" + info.stateLabel() + "，无可用密钥。");
                    return;
                }
                byte[] cardPub = client.getPublicKey();
                if (!Arrays.equals(cardPub, request.publicKey)) {
                    String cardHex = Hex.encode(cardPub);
                    scanDialog.showError("公钥不匹配",
                            "当前卡片公钥（" + cardHex.substring(0, 10) + "…）与 Tonkeeper 请求公钥（"
                                    + request.publicKeyHex.substring(0, 10) + "…）不一致，已中止且未扣 PIN 次数。");
                    return;
                }

                scanDialog.updateProgress(40, "操作执行中", null);
                client.verifyPin(pin);

                scanDialog.updateProgress(65, "操作执行中", null);
                long t0 = System.nanoTime();
                byte[] sig = client.sign(request.bodyHash);
                long ms = (System.nanoTime() - t0) / 1_000_000;

                scanDialog.updateProgress(90, "操作执行中", null);
                if (!TonMnemonic.verifyEd25519(cardPub, request.bodyHash, sig)) {
                    scanDialog.showError("本地验签失败", "卡片返回的签名未通过 Ed25519 校验，已拒绝回传。");
                    return;
                }

                CardSessionStore.update(info.version, info.state, info.pinTriesLeft, Hex.encode(cardPub));

                scanDialog.showSuccess("操作执行中", null, () -> {
                    signPinInput.setText("");
                    deliverSignature(sig);
                });
            } catch (TagLostException e) {
                scanDialog.showError("卡片提前移开", "签名中断，请重新点击「卡片扫描」并保持贴合约 3 秒。");
            } catch (TonCardClient.ApduException e) {
                scanDialog.showError("签名被卡片拒绝", e.getMessage());
            } catch (IOException e) {
                scanDialog.showError("NFC 通信失败", e.getMessage());
            } catch (Exception e) {
                scanDialog.showError("签名异常", e.getMessage());
            } finally {
                if (pin != null) Arrays.fill(pin, (byte) 0);
                busy = false;
            }
        }).start();
    }

    private void deliverSignature(byte[] signature64) {
        String sigHex = Hex.encode(signature64);

        if (fromActionSend) {
            Intent res = new Intent();
            res.putExtra(SignerProtocol.KEY_SIGN, sigHex);
            setResult(RESULT_OK, res);
            finish();
            return;
        }

        if (request.returnUri != null) {
            Uri cb = SignerProtocol.buildReturnUri(request.returnUri, signature64);
            Intent i = new Intent(Intent.ACTION_VIEW, cb);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(i);
                finish();
                return;
            } catch (RuntimeException ignored) {
            }
        }

        lastPublishUri = SignerProtocol.buildPublishUri(signature64);
        Bitmap bmp = QrUtil.generate(lastPublishUri.toString(), 680);
        qrResultImage.setImageBitmap(bmp);
        signPinSection.setVisibility(View.GONE);
        signFooterBar.setVisibility(View.GONE);
        qrResultCard.setVisibility(View.VISIBLE);
    }

    private void clearPin() {
        if (pendingPin != null) {
            Arrays.fill(pendingPin, (byte) 0);
            pendingPin = null;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
