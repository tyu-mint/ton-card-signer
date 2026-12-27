package io.github.tyumint.toncardsigner;

import android.graphics.Typeface;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import io.github.tyumint.toncardsigner.card.TonCardClient;
import io.github.tyumint.toncardsigner.ton.Hex;
import io.github.tyumint.toncardsigner.ton.TonMnemonic;
import io.github.tyumint.toncardsigner.ton.WordlistLoader;
import io.github.tyumint.toncardsigner.ui.CardSessionStore;
import io.github.tyumint.toncardsigner.ui.EdgeToEdgeHelper;
import io.github.tyumint.toncardsigner.ui.NfcScanDialog;
import io.github.tyumint.toncardsigner.ui.PredictiveBackHelper;

/**
 * 生成 24 词标准 TON 助记词并写入 J3R180。
 */
public class CreateWalletActivity extends AppCompatActivity implements NfcAdapter.ReaderCallback {

    private NfcAdapter nfc;
    private NfcScanDialog scanDialog;

    private LinearLayout mnemonicGridContainer;
    private CheckBox backupConfirmCheck;
    private EditText createPinInput;

    private List<String> words;
    private volatile byte[] pendingSeed32;
    private volatile byte[] expectedPub32;
    private volatile byte[] pendingPin;
    private volatile boolean armed;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_create_wallet);
        EdgeToEdgeHelper.applyRootInsets(this);
        PredictiveBackHelper.attach(this, this::finish);

        nfc = NfcAdapter.getDefaultAdapter(this);
        scanDialog = new NfcScanDialog(this);

        mnemonicGridContainer = findViewById(R.id.mnemonicGridContainer);
        backupConfirmCheck = findViewById(R.id.backupConfirmCheck);
        createPinInput = findViewById(R.id.createPinInput);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnRegenerate).setOnClickListener(v -> generateMnemonic());
        findViewById(R.id.btnCreateScan).setOnClickListener(v -> startWriteFlow());

        generateMnemonic();
    }

    private void generateMnemonic() {
        mnemonicGridContainer.removeAllViews();
        TextView loading = new TextView(this);
        loading.setText("正在生成标准 24 词 TON 助记词…");
        loading.setTextColor(ContextCompat.getColor(this, R.color.on_surface_variant));
        loading.setPadding(0, dp(16), 0, dp(16));
        mnemonicGridContainer.addView(loading);
        backupConfirmCheck.setChecked(false);

        new Thread(() -> {
            List<String> wordlist = WordlistLoader.load(this);
            List<String> generated = TonMnemonic.generate(wordlist);
            runOnUiThread(() -> {
                words = new ArrayList<>(generated);
                renderWordGrid(generated);
            });
        }).start();
    }

    private void renderWordGrid(List<String> list) {
        mnemonicGridContainer.removeAllViews();
        int gap = dp(8);
        for (int row = 0; row < 12; row++) {
            LinearLayout tr = new LinearLayout(this);
            tr.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (row > 0) rlp.topMargin = gap;
            tr.setLayoutParams(rlp);

            int leftIdx = row * 2;
            int rightIdx = leftIdx + 1;
            tr.addView(createWordChip(leftIdx + 1, list.get(leftIdx), 0, gap / 2));
            tr.addView(createWordChip(rightIdx + 1, list.get(rightIdx), gap / 2, 0));
            mnemonicGridContainer.addView(tr);
        }
    }

    private LinearLayout createWordChip(int index, String word, int leftMargin, int rightMargin) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.HORIZONTAL);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setBackgroundResource(R.drawable.bg_code_block);
        cell.setPadding(dp(12), dp(9), dp(12), dp(9));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = leftMargin;
        lp.rightMargin = rightMargin;
        cell.setLayoutParams(lp);

        TextView num = new TextView(this);
        num.setText(String.format(Locale.US, "%02d", index));
        num.setTypeface(Typeface.MONOSPACE);
        num.setTextSize(12);
        num.setTextColor(ContextCompat.getColor(this, R.color.on_surface_variant));
        cell.addView(num);

        TextView w = new TextView(this);
        w.setText(word);
        w.setTypeface(Typeface.MONOSPACE);
        w.setTextSize(14);
        w.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
        w.setPadding(dp(8), 0, 0, 0);
        cell.addView(w);
        return cell;
    }

    private void startWriteFlow() {
        if (busy || words == null || words.size() != 24) return;
        if (!backupConfirmCheck.isChecked()) {
            Toast.makeText(this, "请先手写备份 24 个助记词并勾选确认", Toast.LENGTH_SHORT).show();
            return;
        }
        String pinStr = createPinInput.getText().toString().trim();
        if (pinStr.length() < 4 || pinStr.length() > 8 || !pinStr.matches("\\d+")) {
            Toast.makeText(this, "请输入 4–8 位数字硬件 PIN 码", Toast.LENGTH_SHORT).show();
            return;
        }
        if (nfc == null || !nfc.isEnabled()) {
            Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
            return;
        }

        List<String> snapshot = new ArrayList<>(words);
        byte[] pinBytes = pinStr.getBytes(StandardCharsets.US_ASCII);
        scanDialog.showWaiting("操作执行中", null, this::cancelArmed);

        new Thread(() -> {
            byte[] seed = TonMnemonic.toSeed32(snapshot, "");
            byte[] pub = TonMnemonic.derivePublicKey(seed);
            clearSecrets();
            pendingSeed32 = seed;
            expectedPub32 = pub;
            pendingPin = pinBytes;
            armed = true;
        }).start();
    }

    private void cancelArmed() {
        armed = false;
        clearSecrets();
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
        clearSecrets();
        words = null;
        super.onDestroy();
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        if (!armed || busy) return;
        armed = false;
        busy = true;
        final byte[] seed = pendingSeed32;
        final byte[] expectedPub = expectedPub32;
        final byte[] pin = pendingPin;
        pendingSeed32 = null;
        expectedPub32 = null;
        pendingPin = null;

        scanDialog.updateProgress(25, "操作执行中", null);

        new Thread(() -> {
            try (TonCardClient client = TonCardClient.connectAndSelect(tag, CardSessionStore::appendLog)) {
                CardSessionStore.appendLog("— CREATE_WALLET (IMPORT_KEY) —");
                TonCardClient.CardInfo info = client.getInfo();
                scanDialog.updateProgress(45, "操作执行中", null);
                if (info.state == TonCardClient.STATE_NO_PIN) {
                    client.setPin(pin);
                }
                client.verifyPin(pin);

                scanDialog.updateProgress(75, "操作执行中", null);
                byte[] cardPub = client.importKey(seed);
                if (!Arrays.equals(cardPub, expectedPub)) {
                    scanDialog.showError("公钥校验失败", "卡片返回的公钥与助记词推导结果不一致，请勿使用该地址。");
                    return;
                }
                String pkHex = Hex.encode(cardPub);
                TonCardClient.CardInfo after = client.getInfo();
                CardSessionStore.update(after.version, after.state, after.pinTriesLeft, pkHex);
                words = null;

                scanDialog.showSuccess("操作执行中", null, () -> {
                    createPinInput.setText("");
                    Toast.makeText(this, "新钱包已写入卡片，可在「状态」页一键绑定 Tonkeeper", Toast.LENGTH_LONG).show();
                    finish();
                });
            } catch (TagLostException e) {
                scanDialog.showError("卡片提前移开", "写入中断，不会自动重试。请返回「状态」页扫描确认卡片状态。");
            } catch (TonCardClient.ApduException e) {
                scanDialog.showError("写入失败", e.getMessage());
            } catch (IOException e) {
                scanDialog.showError("NFC 通信失败", e.getMessage());
            } catch (Exception e) {
                scanDialog.showError("操作异常", e.getMessage());
            } finally {
                if (seed != null) Arrays.fill(seed, (byte) 0);
                if (pin != null) Arrays.fill(pin, (byte) 0);
                busy = false;
            }
        }).start();
    }

    private void clearSecrets() {
        if (pendingSeed32 != null) { Arrays.fill(pendingSeed32, (byte) 0); pendingSeed32 = null; }
        if (pendingPin != null) { Arrays.fill(pendingPin, (byte) 0); pendingPin = null; }
        expectedPub32 = null;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
