package io.github.tyumint.toncardsigner;

import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import io.github.tyumint.toncardsigner.card.TonCardClient;
import io.github.tyumint.toncardsigner.ui.CardSessionStore;
import io.github.tyumint.toncardsigner.ui.EdgeToEdgeHelper;
import io.github.tyumint.toncardsigner.ui.NfcScanDialog;
import io.github.tyumint.toncardsigner.ui.PredictiveBackHelper;

/**
 * 修改 J3R180 卡片 PIN 码页面（4–8 位数字）。
 */
public class ChangePinActivity extends AppCompatActivity implements NfcAdapter.ReaderCallback {

    private NfcAdapter nfc;
    private NfcScanDialog scanDialog;

    private TextView currentPinTriesText, changePinErrorText;
    private EditText currentPinInput, newPinInput, confirmPinInput;

    private volatile byte[] pendingOldPin;
    private volatile byte[] pendingNewPin;
    private volatile boolean armed;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_change_pin);
        EdgeToEdgeHelper.applyRootInsets(this);
        PredictiveBackHelper.attach(this, this::finish);

        nfc = NfcAdapter.getDefaultAdapter(this);
        scanDialog = new NfcScanDialog(this);

        currentPinTriesText = findViewById(R.id.currentPinTriesText);
        changePinErrorText = findViewById(R.id.changePinErrorText);
        currentPinInput = findViewById(R.id.currentPinInput);
        newPinInput = findViewById(R.id.newPinInput);
        confirmPinInput = findViewById(R.id.confirmPinInput);

        if (CardSessionStore.hasRead()) {
            currentPinTriesText.setText("剩余 " + CardSessionStore.pinTriesLeft() + " 次");
        }

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnChangePinScan).setOnClickListener(v -> startChangePinFlow());
    }

    private void startChangePinFlow() {
        if (busy) return;
        changePinErrorText.setVisibility(View.GONE);
        String oldStr = currentPinInput.getText().toString().trim();
        String newStr = newPinInput.getText().toString().trim();
        String cfmStr = confirmPinInput.getText().toString().trim();

        if (!isValidPin(oldStr) || !isValidPin(newStr)) {
            showFormError("PIN 码必须是 4–8 位纯数字");
            return;
        }
        if (!newStr.equals(cfmStr)) {
            showFormError("两次输入的新 PIN 码不一致");
            return;
        }
        if (nfc == null || !nfc.isEnabled()) {
            Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
            return;
        }

        clearPins();
        pendingOldPin = oldStr.getBytes(StandardCharsets.US_ASCII);
        pendingNewPin = newStr.getBytes(StandardCharsets.US_ASCII);
        armed = true;
        scanDialog.showWaiting("操作执行中", null, () -> {
                    armed = false;
                    clearPins();
                });
    }

    private void showFormError(String msg) {
        changePinErrorText.setText(msg);
        changePinErrorText.setVisibility(View.VISIBLE);
    }

    private static boolean isValidPin(String s) {
        return s.length() >= 4 && s.length() <= 8 && s.matches("\\d+");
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
        clearPins();
        super.onDestroy();
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        if (!armed || busy) return;
        armed = false;
        busy = true;
        final byte[] oldPin = pendingOldPin;
        final byte[] newPin = pendingNewPin;
        pendingOldPin = null;
        pendingNewPin = null;

        scanDialog.updateProgress(30, "操作执行中", null);

        new Thread(() -> {
            try (TonCardClient client = TonCardClient.connectAndSelect(tag, CardSessionStore::appendLog)) {
                CardSessionStore.appendLog("— CHANGE_PIN —");
                TonCardClient.CardInfo info = client.getInfo();
                if (info.state == TonCardClient.STATE_NO_PIN) {
                    scanDialog.showError("尚未设置 PIN", "该卡片尚未初始化 PIN，请先前往「密钥」页写入钱包时设置初始 PIN。");
                    return;
                }
                scanDialog.updateProgress(60, "操作执行中", null);
                client.verifyPin(oldPin);
                client.changePin(oldPin, newPin);

                TonCardClient.CardInfo after = client.getInfo();
                CardSessionStore.update(after.version, after.state, after.pinTriesLeft, CardSessionStore.publicKeyHex());

                scanDialog.showSuccess("操作执行中", null, () -> {
                    currentPinInput.setText("");
                    newPinInput.setText("");
                    confirmPinInput.setText("");
                    finish();
                });
            } catch (TagLostException e) {
                scanDialog.showError("卡片提前移开", "通信中断，不会自动重试。请确认原 PIN 或新 PIN 状态。");
            } catch (TonCardClient.ApduException e) {
                scanDialog.showError("修改 PIN 失败", e.getMessage());
            } catch (IOException e) {
                scanDialog.showError("NFC 通信失败", e.getMessage());
            } catch (Exception e) {
                scanDialog.showError("操作异常", e.getMessage());
            } finally {
                if (oldPin != null) Arrays.fill(oldPin, (byte) 0);
                if (newPin != null) Arrays.fill(newPin, (byte) 0);
                busy = false;
            }
        }).start();
    }

    private void clearPins() {
        if (pendingOldPin != null) { Arrays.fill(pendingOldPin, (byte) 0); pendingOldPin = null; }
        if (pendingNewPin != null) { Arrays.fill(pendingNewPin, (byte) 0); pendingNewPin = null; }
    }
}
