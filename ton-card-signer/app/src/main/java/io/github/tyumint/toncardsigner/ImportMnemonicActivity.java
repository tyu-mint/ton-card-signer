package io.github.tyumint.toncardsigner;

import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import io.github.tyumint.toncardsigner.card.TonCardClient;
import io.github.tyumint.toncardsigner.ton.Hex;
import io.github.tyumint.toncardsigner.ton.TonMnemonic;
import io.github.tyumint.toncardsigner.ton.WordlistLoader;
import io.github.tyumint.toncardsigner.ui.CardSessionStore;
import io.github.tyumint.toncardsigner.ui.EdgeToEdgeHelper;
import io.github.tyumint.toncardsigner.ui.NfcScanDialog;
import io.github.tyumint.toncardsigner.ui.PredictiveBackHelper;

/**
 * 导入已有 12 / 24 词 TON 助记词并写入 J3R180（启用 FLAG_SECURE 防截屏）。
 */
public class ImportMnemonicActivity extends AppCompatActivity implements NfcAdapter.ReaderCallback {

    private NfcAdapter nfc;
    private NfcScanDialog scanDialog;

    private TextView tab24Words, tab12Words, wordCountBadge, importErrorText;
    private EditText importMnemonicInput, importPinInput;

    private int targetWordCount = 24;
    private volatile byte[] pendingSeed32;
    private volatile byte[] expectedPub32;
    private volatile byte[] pendingPin;
    private volatile boolean armed;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.activity_import_mnemonic);
        EdgeToEdgeHelper.applyRootInsets(this);
        PredictiveBackHelper.attach(this, this::finish);

        nfc = NfcAdapter.getDefaultAdapter(this);
        scanDialog = new NfcScanDialog(this);

        tab24Words = findViewById(R.id.tab24Words);
        tab12Words = findViewById(R.id.tab12Words);
        wordCountBadge = findViewById(R.id.wordCountBadge);
        importErrorText = findViewById(R.id.importErrorText);
        importMnemonicInput = findViewById(R.id.importMnemonicInput);
        importPinInput = findViewById(R.id.importPinInput);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tab24Words.setOnClickListener(v -> setTargetCount(24));
        tab12Words.setOnClickListener(v -> setTargetCount(12));
        findViewById(R.id.btnImportScan).setOnClickListener(v -> startImportFlow());

        importMnemonicInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { updateWordCount(); }
        });

        setTargetCount(24);
    }

    private void setTargetCount(int count) {
        targetWordCount = count;
        boolean is24 = (count == 24);
        tab24Words.setBackgroundResource(is24 ? R.drawable.bg_nav_pill_active : 0);
        tab24Words.setTextColor(ContextCompat.getColor(this,
                is24 ? R.color.on_secondary_container : R.color.on_surface_variant));
        tab12Words.setBackgroundResource(is24 ? 0 : R.drawable.bg_nav_pill_active);
        tab12Words.setTextColor(ContextCompat.getColor(this,
                is24 ? R.color.on_surface_variant : R.color.on_secondary_container));
        importMnemonicInput.setHint("按顺序输入 " + count + " 个英文助记词，使用空格分隔…");
        importErrorText.setVisibility(View.GONE);
        updateWordCount();
    }

    private void updateWordCount() {
        String raw = importMnemonicInput.getText().toString().trim();
        int count = raw.isEmpty() ? 0 : raw.split("[\\s,，;；]+").length;
        wordCountBadge.setText(count + " / " + targetWordCount + " 词");
    }

    private void startImportFlow() {
        if (busy) return;
        importErrorText.setVisibility(View.GONE);
        String rawWords = importMnemonicInput.getText().toString().trim();
        String pinStr = importPinInput.getText().toString().trim();
        if (pinStr.length() < 4 || pinStr.length() > 8 || !pinStr.matches("\\d+")) {
            importErrorText.setText("请输入 4–8 位数字硬件 PIN 码");
            importErrorText.setVisibility(View.VISIBLE);
            return;
        }
        if (nfc == null || !nfc.isEnabled()) {
            Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
            return;
        }

        byte[] pinBytes = pinStr.getBytes(StandardCharsets.US_ASCII);
        int expected = targetWordCount;
        scanDialog.showWaiting("操作执行中", null, this::cancelArmed);

        new Thread(() -> {
            try {
                List<String> wordlist = WordlistLoader.load(this);
                List<String> parsed = TonMnemonic.parseAndValidate(rawWords, wordlist, expected);
                byte[] seed = TonMnemonic.toSeed32(parsed, "");
                byte[] pub = TonMnemonic.derivePublicKey(seed);

                clearSecrets();
                pendingSeed32 = seed;
                expectedPub32 = pub;
                pendingPin = pinBytes;
                armed = true;

                runOnUiThread(() -> importMnemonicInput.setText("")); // 立即清掉输入框里的助记词明文
            } catch (Exception e) {
                Arrays.fill(pinBytes, (byte) 0);
                runOnUiThread(() -> {
                    scanDialog.dismiss();
                    importErrorText.setText(e.getMessage());
                    importErrorText.setVisibility(View.VISIBLE);
                });
            }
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
                CardSessionStore.appendLog("— IMPORT_MNEMONIC (IMPORT_KEY) —");
                TonCardClient.CardInfo info = client.getInfo();
                scanDialog.updateProgress(45, "操作执行中", null);
                if (info.state == TonCardClient.STATE_NO_PIN) {
                    client.setPin(pin);
                }
                client.verifyPin(pin);

                scanDialog.updateProgress(75, "操作执行中", null);
                byte[] cardPub = client.importKey(seed);
                if (!Arrays.equals(cardPub, expectedPub)) {
                    scanDialog.showError("公钥校验失败", "卡片返回的公钥与助记词推导结果不一致，请勿向此钱包转币。");
                    return;
                }
                String pkHex = Hex.encode(cardPub);
                TonCardClient.CardInfo after = client.getInfo();
                CardSessionStore.update(after.version, after.state, after.pinTriesLeft, pkHex);

                scanDialog.showSuccess("操作执行中", null, () -> {
                    importPinInput.setText("");
                    Toast.makeText(this, "助记词已导入卡片，可在「状态」页一键绑定 Tonkeeper", Toast.LENGTH_LONG).show();
                    finish();
                });
            } catch (TagLostException e) {
                scanDialog.showError("卡片提前移开", "写入中断，不会自动重试。请返回「状态」页确认当前卡片状态。");
            } catch (TonCardClient.ApduException e) {
                scanDialog.showError("导入失败", e.getMessage());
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
}
