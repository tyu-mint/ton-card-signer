package io.github.tyumint.toncardsigner;

import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.os.Bundle;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import io.github.tyumint.toncardsigner.card.TonCardClient;
import io.github.tyumint.toncardsigner.ton.Hex;
import io.github.tyumint.toncardsigner.ui.CardSessionStore;
import io.github.tyumint.toncardsigner.ui.EdgeToEdgeHelper;
import io.github.tyumint.toncardsigner.ui.NfcScanDialog;
import io.github.tyumint.toncardsigner.ui.PredictiveBackHelper;

/**
 * 卡内 TRNG 直接生成 Ed25519 密钥（无助记词备份）。
 */
public class OnCardKeygenActivity extends AppCompatActivity implements NfcAdapter.ReaderCallback {

    private NfcAdapter nfc;
    private NfcScanDialog scanDialog;

    private CheckBox noBackupConfirmCheck;
    private EditText keygenPinInput;

    private volatile byte[] pendingPin;
    private volatile boolean armed;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_oncard_keygen);
        EdgeToEdgeHelper.applyRootInsets(this);
        PredictiveBackHelper.attach(this, this::finish);

        nfc = NfcAdapter.getDefaultAdapter(this);
        scanDialog = new NfcScanDialog(this);

        noBackupConfirmCheck = findViewById(R.id.noBackupConfirmCheck);
        keygenPinInput = findViewById(R.id.keygenPinInput);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnKeygenScan).setOnClickListener(v -> startKeygenFlow());
    }

    private void startKeygenFlow() {
        if (busy) return;
        if (!noBackupConfirmCheck.isChecked()) {
            Toast.makeText(this, "请先勾选确认知晓无助记词风险", Toast.LENGTH_SHORT).show();
            return;
        }
        String pinStr = keygenPinInput.getText().toString().trim();
        if (pinStr.length() < 4 || pinStr.length() > 8 || !pinStr.matches("\\d+")) {
            Toast.makeText(this, "请输入 4–8 位数字硬件 PIN 码", Toast.LENGTH_SHORT).show();
            return;
        }
        if (nfc == null || !nfc.isEnabled()) {
            Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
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

        scanDialog.updateProgress(25, "操作执行中", null);

        new Thread(() -> {
            try (TonCardClient client = TonCardClient.connectAndSelect(tag, CardSessionStore::appendLog)) {
                CardSessionStore.appendLog("— GENERATE_KEY —");
                TonCardClient.CardInfo info = client.getInfo();
                scanDialog.updateProgress(50, "操作执行中", null);
                if (info.state == TonCardClient.STATE_NO_PIN) {
                    client.setPin(pin);
                }
                client.verifyPin(pin);

                scanDialog.updateProgress(80, "操作执行中", null);
                byte[] pk = client.generateKey();
                TonCardClient.CardInfo after = client.getInfo();
                CardSessionStore.update(after.version, after.state, after.pinTriesLeft, Hex.encode(pk));

                scanDialog.showSuccess("操作执行中", null, () -> {
                    keygenPinInput.setText("");
                    finish();
                });
            } catch (TagLostException e) {
                scanDialog.showError("卡片提前移开", "生成中断，不会自动重试。请返回「状态」页确认卡片状态。");
            } catch (TonCardClient.ApduException e) {
                scanDialog.showError("生成失败", e.getMessage());
            } catch (IOException e) {
                scanDialog.showError("NFC 通信失败", e.getMessage());
            } catch (Exception e) {
                scanDialog.showError("操作异常", e.getMessage());
            } finally {
                if (pin != null) Arrays.fill(pin, (byte) 0);
                busy = false;
            }
        }).start();
    }

    private void clearPin() {
        if (pendingPin != null) { Arrays.fill(pendingPin, (byte) 0); pendingPin = null; }
    }
}
