package io.github.tyumint.toncardsigner;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.BackEventCompat;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import io.github.tyumint.toncardsigner.card.TonCardClient;
import io.github.tyumint.toncardsigner.signer.QrUtil;
import io.github.tyumint.toncardsigner.signer.SignerProtocol;
import io.github.tyumint.toncardsigner.ton.Hex;
import io.github.tyumint.toncardsigner.ui.CardSessionStore;
import io.github.tyumint.toncardsigner.ui.EdgeToEdgeHelper;
import io.github.tyumint.toncardsigner.ui.NfcScanDialog;

/**
 * 3-Tab Material 3 主控台（状态 / 密钥 / 安全），100% 还原 Stitch Design System。
 */
public class MainActivity extends AppCompatActivity implements NfcAdapter.ReaderCallback {

    private enum PendingOp { READ_CARD, RESET_CARD }

    private static final Interpolator M3_STANDARD_EASING = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final long TAB_ANIM_MS = 220L;

    private NfcAdapter nfc;
    private NfcScanDialog scanDialog;

    private View[] tabViews;
    private int currentTabIndex = -1;
    private OnBackPressedCallback tabBackCallback;
    private View navPillStatus, navPillKeys, navPillSecurity;
    private ImageView navIconStatus, navIconKeys, navIconSecurity;
    private TextView navLabelStatus, navLabelKeys, navLabelSecurity;

    private View statusUnreadGroup, statusReadGroup;
    private TextView nfcModuleStatusText;
    private View testSeedWarningCard;
    private TextView overviewVersionText, overviewKeyStateText, overviewPinTriesText, overviewPubkeyText;
    private MaterialButton btnBindTonkeeper, btnBindQr, btnCopyPubkey;

    private volatile PendingOp pendingOp;
    private volatile byte[] pendingPin;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        EdgeToEdgeHelper.applyMainInsets(
                this,
                findViewById(R.id.tabContentContainer),
                findViewById(R.id.bottomNavBar));

        nfc = NfcAdapter.getDefaultAdapter(this);
        scanDialog = new NfcScanDialog(this);

        tabViews = new View[]{
                findViewById(R.id.tabStatusScroll),
                findViewById(R.id.tabKeysScroll),
                findViewById(R.id.tabSecurityScroll)
        };

        navPillStatus = findViewById(R.id.navPillStatus);
        navPillKeys = findViewById(R.id.navPillKeys);
        navPillSecurity = findViewById(R.id.navPillSecurity);
        navIconStatus = findViewById(R.id.navIconStatus);
        navIconKeys = findViewById(R.id.navIconKeys);
        navIconSecurity = findViewById(R.id.navIconSecurity);
        navLabelStatus = findViewById(R.id.navLabelStatus);
        navLabelKeys = findViewById(R.id.navLabelKeys);
        navLabelSecurity = findViewById(R.id.navLabelSecurity);

        statusUnreadGroup = findViewById(R.id.statusUnreadGroup);
        statusReadGroup = findViewById(R.id.statusReadGroup);
        nfcModuleStatusText = findViewById(R.id.nfcModuleStatusText);
        testSeedWarningCard = findViewById(R.id.testSeedWarningCard);
        overviewVersionText = findViewById(R.id.overviewVersionText);
        overviewKeyStateText = findViewById(R.id.overviewKeyStateText);
        overviewPinTriesText = findViewById(R.id.overviewPinTriesText);
        overviewPubkeyText = findViewById(R.id.overviewPubkeyText);
        btnBindTonkeeper = findViewById(R.id.btnBindTonkeeper);
        btnBindQr = findViewById(R.id.btnBindQr);
        btnCopyPubkey = findViewById(R.id.btnCopyPubkey);

        // 底部导航切换
        findViewById(R.id.navTabStatus).setOnClickListener(v -> selectTab(0, true));
        findViewById(R.id.navTabKeys).setOnClickListener(v -> selectTab(1, true));
        findViewById(R.id.navTabSecurity).setOnClickListener(v -> selectTab(2, true));

        // Tab 1: 状态操作
        View.OnClickListener triggerRead = v -> startReadCardFlow();
        findViewById(R.id.unreadTapCard).setOnClickListener(triggerRead);
        findViewById(R.id.btnScanUnread).setOnClickListener(triggerRead);
        findViewById(R.id.rescanStatusCard).setOnClickListener(triggerRead);
        btnBindTonkeeper.setOnClickListener(v -> bindToLocalTonkeeper());
        btnBindQr.setOnClickListener(v -> showQrBindDialog(true));
        btnCopyPubkey.setOnClickListener(v -> copyPublicKey());

        // Tab 2: 密钥管理跳转
        findViewById(R.id.btnGoCreateWallet).setOnClickListener(v ->
                startActivity(new Intent(this, CreateWalletActivity.class)));
        findViewById(R.id.btnGoImportMnemonic).setOnClickListener(v ->
                startActivity(new Intent(this, ImportMnemonicActivity.class)));
        findViewById(R.id.btnGoOnCardKeygen).setOnClickListener(v ->
                startActivity(new Intent(this, OnCardKeygenActivity.class)));

        // Tab 3: 安全管理操作
        findViewById(R.id.btnGoChangePin).setOnClickListener(v ->
                startActivity(new Intent(this, ChangePinActivity.class)));
        findViewById(R.id.btnViewApduLog).setOnClickListener(v -> showApduLogDialog());
        findViewById(R.id.btnDeleteWallet).setOnClickListener(v -> showDeleteWalletDialog());

        // 预测性返回：Tab 1「状态」交还系统；Tab 2/3 实时跟手缩放淡出并预览底层 Tab 1「状态」
        tabBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackStarted(@NonNull BackEventCompat backEvent) {
                if (currentTabIndex <= 0) return;
                View cur = tabViews[currentTabIndex];
                View home = tabViews[0];
                cur.animate().cancel();
                home.animate().cancel();
                home.setVisibility(View.VISIBLE);
                home.setAlpha(0f);
                home.setScaleX(0.95f);
                home.setScaleY(0.95f);
                home.setTranslationX(0f);
                cur.bringToFront();
            }

            @Override
            public void handleOnBackProgressed(@NonNull BackEventCompat backEvent) {
                if (currentTabIndex <= 0) return;
                float p = M3_STANDARD_EASING.getInterpolation(Math.max(0f, Math.min(1f, backEvent.getProgress())));
                boolean fromLeft = backEvent.getSwipeEdge() == BackEventCompat.EDGE_LEFT;
                float shift = 32f * getResources().getDisplayMetrics().density * p;

                View cur = tabViews[currentTabIndex];
                View home = tabViews[0];
                cur.setScaleX(1f - 0.08f * p);
                cur.setScaleY(1f - 0.08f * p);
                cur.setTranslationX(fromLeft ? shift : -shift);
                cur.setAlpha(1f - 0.55f * p);

                home.setAlpha(0.35f + 0.65f * p);
                home.setScaleX(0.95f + 0.05f * p);
                home.setScaleY(0.95f + 0.05f * p);
            }

            @Override
            public void handleOnBackCancelled() {
                if (currentTabIndex <= 0) return;
                View cur = tabViews[currentTabIndex];
                View home = tabViews[0];
                cur.animate()
                        .scaleX(1f).scaleY(1f).translationX(0f).alpha(1f)
                        .setDuration(180L).setInterpolator(M3_STANDARD_EASING).start();
                home.animate()
                        .alpha(0f).scaleX(0.95f).scaleY(0.95f)
                        .setDuration(160L).setInterpolator(M3_STANDARD_EASING)
                        .withEndAction(() -> {
                            home.setVisibility(View.GONE);
                            home.setAlpha(1f);
                            home.setScaleX(1f);
                            home.setScaleY(1f);
                        }).start();
            }

            @Override
            public void handleOnBackPressed() {
                if (currentTabIndex <= 0) return;
                View cur = tabViews[currentTabIndex];
                View home = tabViews[0];
                if (cur.getScaleX() < 0.99f) {
                    int prev = currentTabIndex;
                    currentTabIndex = 0;
                    tabBackCallback.setEnabled(false);
                    styleNavItem(navPillStatus, navIconStatus, navLabelStatus, true, true);
                    styleNavItem(navPillKeys, navIconKeys, navLabelKeys, false, false);
                    styleNavItem(navPillSecurity, navIconSecurity, navLabelSecurity, false, false);
                    home.setVisibility(View.VISIBLE);
                    home.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f)
                            .setDuration(160L).setInterpolator(M3_STANDARD_EASING).start();
                    final View outgoing = tabViews[prev];
                    outgoing.animate().alpha(0f).scaleX(0.90f).scaleY(0.90f)
                            .setDuration(140L).setInterpolator(M3_STANDARD_EASING)
                            .withEndAction(() -> {
                                outgoing.setVisibility(View.GONE);
                                outgoing.setAlpha(1f);
                                outgoing.setScaleX(1f);
                                outgoing.setScaleY(1f);
                                outgoing.setTranslationX(0f);
                            }).start();
                } else {
                    selectTab(0, true);
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, tabBackCallback);

        selectTab(0, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshNfcModuleState();
        refreshStatusUi();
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

    private void selectTab(int index, boolean animate) {
        if (index == currentTabIndex) return;
        int prevIndex = currentTabIndex;
        currentTabIndex = index;
        if (tabBackCallback != null) {
            tabBackCallback.setEnabled(index != 0);
        }

        styleNavItem(navPillStatus, navIconStatus, navLabelStatus, index == 0, animate && prevIndex != 0);
        styleNavItem(navPillKeys, navIconKeys, navLabelKeys, index == 1, animate && prevIndex != 1);
        styleNavItem(navPillSecurity, navIconSecurity, navLabelSecurity, index == 2, animate && prevIndex != 2);

        if (!animate || prevIndex < 0) {
            for (int i = 0; i < tabViews.length; i++) {
                View v = tabViews[i];
                v.animate().cancel();
                v.setAlpha(1f);
                v.setTranslationX(0f);
                v.setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
            return;
        }

        float slideDist = 28f * getResources().getDisplayMetrics().density;
        boolean forward = index > prevIndex;

        for (int i = 0; i < tabViews.length; i++) {
            View v = tabViews[i];
            v.animate().cancel();
            if (i == index) {
                v.setVisibility(View.VISIBLE);
                v.setAlpha(0f);
                v.setTranslationX(forward ? slideDist : -slideDist);
                v.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(TAB_ANIM_MS)
                        .setInterpolator(M3_STANDARD_EASING)
                        .withEndAction(null)
                        .start();
            } else if (i == prevIndex && v.getVisibility() == View.VISIBLE) {
                final View outgoing = v;
                outgoing.animate()
                        .alpha(0f)
                        .translationX(forward ? -slideDist * 0.65f : slideDist * 0.65f)
                        .setDuration(150L)
                        .setInterpolator(M3_STANDARD_EASING)
                        .withEndAction(() -> {
                            outgoing.setVisibility(View.GONE);
                            outgoing.setAlpha(1f);
                            outgoing.setTranslationX(0f);
                        })
                        .start();
            } else {
                v.setVisibility(View.GONE);
                v.setAlpha(1f);
                v.setTranslationX(0f);
            }
        }
    }

    private void styleNavItem(View pill, ImageView icon, TextView label, boolean active, boolean animatePill) {
        pill.animate().cancel();
        pill.setBackgroundResource(active ? R.drawable.bg_nav_pill_active : 0);
        if (active && animatePill) {
            pill.setScaleX(0.84f);
            pill.setAlpha(0.7f);
            pill.animate()
                    .scaleX(1f)
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(M3_STANDARD_EASING)
                    .start();
        } else {
            pill.setScaleX(1f);
            pill.setAlpha(1f);
        }
        int iconColor = ContextCompat.getColor(this,
                active ? R.color.on_secondary_container : R.color.on_surface_variant);
        int textColor = ContextCompat.getColor(this,
                active ? R.color.on_surface : R.color.on_surface_variant);
        icon.setImageTintList(ColorStateList.valueOf(iconColor));
        label.setTextColor(textColor);
        label.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    private void refreshNfcModuleState() {
        if (nfc == null) {
            nfcModuleStatusText.setText("设备不支持 NFC");
            nfcModuleStatusText.setTextColor(ContextCompat.getColor(this, R.color.error));
        } else if (!nfc.isEnabled()) {
            nfcModuleStatusText.setText("未开启 · 请前往系统设置");
            nfcModuleStatusText.setTextColor(ContextCompat.getColor(this, R.color.warning));
        } else {
            nfcModuleStatusText.setText("已开启 · 就绪");
            nfcModuleStatusText.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
        }
    }

    private void refreshStatusUi() {
        if (!CardSessionStore.hasRead()) {
            statusUnreadGroup.setVisibility(View.VISIBLE);
            statusReadGroup.setVisibility(View.GONE);
            return;
        }
        statusUnreadGroup.setVisibility(View.GONE);
        statusReadGroup.setVisibility(View.VISIBLE);

        overviewVersionText.setText("v" + CardSessionStore.appletVersion() + "-ton");
        int state = CardSessionStore.cardState();
        String stateText;
        if (state == TonCardClient.STATE_NO_PIN) {
            stateText = "未初始化（无 PIN）";
        } else if (state == TonCardClient.STATE_NO_KEY) {
            stateText = "已设 PIN · 暂无密钥";
        } else {
            stateText = "已激活 · Ed25519";
        }
        overviewKeyStateText.setText(stateText);
        overviewPinTriesText.setText(CardSessionStore.pinTriesLeft() + " / 5");

        String pk = CardSessionStore.publicKeyHex();
        boolean hasKey = pk != null && !pk.isEmpty();
        overviewPubkeyText.setText(hasKey ? pk : "卡内暂无密钥，请切换到「密钥」页生成或导入助记词");
        testSeedWarningCard.setVisibility(CardSessionStore.isPublicTestSeed() ? View.VISIBLE : View.GONE);

        btnBindTonkeeper.setEnabled(hasKey);
        btnBindQr.setEnabled(hasKey);
        btnCopyPubkey.setEnabled(hasKey);
        btnBindTonkeeper.setAlpha(hasKey ? 1.0f : 0.4f);
        btnBindQr.setAlpha(hasKey ? 1.0f : 0.4f);
        btnCopyPubkey.setAlpha(hasKey ? 1.0f : 0.4f);
    }

    private void startReadCardFlow() {
        if (nfc == null || !nfc.isEnabled()) {
            Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
            return;
        }
        if (busy) return;
        clearPin();
        pendingOp = PendingOp.READ_CARD;
        scanDialog.showWaiting("操作执行中", null, () -> {
            pendingOp = null;
            clearPin();
        });
    }

    private void bindToLocalTonkeeper() {
        String pk = CardSessionStore.publicKeyHex();
        if (pk == null) return;
        Uri link = SignerProtocol.buildLinkUri(pk, CardSessionStore.walletName(), true);
        if (!SignerProtocol.openInTonkeeper(this, link)) {
            Toast.makeText(this, "未检测到本机 Tonkeeper，已显示绑定二维码", Toast.LENGTH_SHORT).show();
            showQrBindDialog(false);
        }
    }

    private void showQrBindDialog(boolean initialLocalMode) {
        String pk = CardSessionStore.publicKeyHex();
        if (pk == null) return;

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_qr_bind, null);
        TextView titleTv = view.findViewById(R.id.qrModalTitle);
        TextView subTv = view.findViewById(R.id.qrModalSubtitle);
        ImageView qrImg = view.findViewById(R.id.qrModalImage);
        TextView uriTv = view.findViewById(R.id.qrModalUri);
        MaterialButton modeBtn = view.findViewById(R.id.qrModalModeBtn);
        MaterialButton closeBtn = view.findViewById(R.id.qrModalCloseBtn);

        final boolean[] localMode = {initialLocalMode};
        Runnable render = () -> {
            Uri link = SignerProtocol.buildLinkUri(pk, CardSessionStore.walletName(), localMode[0]);
            Bitmap bmp = QrUtil.generate(link.toString(), 600);
            qrImg.setImageBitmap(bmp);
            titleTv.setText(localMode[0] ? "Tonkeeper 绑定二维码（本机）" : "Tonkeeper 绑定二维码（跨设备）");
            subTv.setText(localMode[0]
                    ? "扫入本机 Tonkeeper 后发交易会自动唤起本 App 贴卡签名"
                    : "用另一台设备的 Tonkeeper 扫描添加，通过二维码交互签名");
            String shortPk = pk.substring(0, 8) + "…" + pk.substring(pk.length() - 6);
            uriTv.setText("tonkeeper://signer/link?pk=" + shortPk + (localMode[0] ? "&local=true" : ""));
            modeBtn.setText(localMode[0] ? "切换为跨设备二维码模式" : "切换为本机同设备模式");
        };
        render.run();

        Dialog dlg = createStyledDialog(view);
        modeBtn.setOnClickListener(v -> {
            localMode[0] = !localMode[0];
            render.run();
        });
        closeBtn.setOnClickListener(v -> dlg.dismiss());
        dlg.show();
    }

    private void copyPublicKey() {
        String pk = CardSessionStore.publicKeyHex();
        if (pk == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("TON PublicKey", pk));
            btnCopyPubkey.setText("已复制");
            btnCopyPubkey.postDelayed(() -> btnCopyPubkey.setText("复制公钥"), 1600);
        }
    }

    private void showDeleteWalletDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_delete_wallet, null);
        TextView triesTv = view.findViewById(R.id.deletePinTriesText);
        EditText pinInput = view.findViewById(R.id.deletePinInput);
        MaterialButton cancelBtn = view.findViewById(R.id.deleteCancelBtn);
        MaterialButton confirmBtn = view.findViewById(R.id.deleteConfirmBtn);

        if (CardSessionStore.hasRead()) {
            triesTv.setText("剩余 " + CardSessionStore.pinTriesLeft() + " 次");
        }
        confirmBtn.setEnabled(false);
        confirmBtn.setAlpha(0.4f);

        pinInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                int len = s.toString().trim().length();
                boolean ok = len >= 4 && len <= 8;
                confirmBtn.setEnabled(ok);
                confirmBtn.setAlpha(ok ? 1.0f : 0.4f);
            }
        });

        Dialog dlg = createStyledDialog(view);
        cancelBtn.setOnClickListener(v -> dlg.dismiss());
        confirmBtn.setOnClickListener(v -> {
            String p = pinInput.getText().toString().trim();
            if (p.length() < 4 || p.length() > 8 || !p.matches("\\d+")) return;
            dlg.dismiss();
            if (nfc == null || !nfc.isEnabled()) {
                Toast.makeText(this, "请先开启手机 NFC", Toast.LENGTH_SHORT).show();
                return;
            }
            clearPin();
            pendingPin = p.getBytes(StandardCharsets.US_ASCII);
            pendingOp = PendingOp.RESET_CARD;
            scanDialog.showWaiting("操作执行中", null, () -> {
                pendingOp = null;
                clearPin();
            });
        });
        dlg.show();
    }

    private void showApduLogDialog() {
        new AlertDialog.Builder(this)
                .setTitle("APDU 通信日志（已脱敏）")
                .setMessage(CardSessionStore.getLog())
                .setPositiveButton("关闭", null)
                .show();
    }

    private Dialog createStyledDialog(View content) {
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(content);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            int maxW = Math.round(350 * getResources().getDisplayMetrics().density);
            int screenW = getResources().getDisplayMetrics().widthPixels
                    - Math.round(40 * getResources().getDisplayMetrics().density);
            lp.width = Math.min(maxW, screenW);
            lp.dimAmount = 0.70f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        return dlg;
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        PendingOp op = pendingOp;
        if (op == null || busy) return;
        pendingOp = null;
        busy = true;
        final byte[] pin = pendingPin;
        pendingPin = null;

        scanDialog.updateProgress(30, "操作执行中", null);

        new Thread(() -> {
            try (TonCardClient client = TonCardClient.connectAndSelect(tag, CardSessionStore::appendLog)) {
                CardSessionStore.appendLog("— " + op + " —");
                TonCardClient.CardInfo info = client.getInfo();
                if (op == PendingOp.READ_CARD) {
                    scanDialog.updateProgress(70, "操作执行中", null);
                    String pkHex = null;
                    if (info.state == TonCardClient.STATE_READY) {
                        pkHex = Hex.encode(client.getPublicKey());
                    }
                    CardSessionStore.update(info.version, info.state, info.pinTriesLeft, pkHex);
                    scanDialog.showSuccess("操作执行中", null, () -> {
                        refreshStatusUi();
                        selectTab(0, true);
                    });
                } else if (op == PendingOp.RESET_CARD) {
                    if (info.state == TonCardClient.STATE_NO_PIN) {
                        CardSessionStore.markReset();
                        scanDialog.showSuccess("操作执行中", null, this::refreshStatusUi);
                        return;
                    }
                    scanDialog.updateProgress(55, "操作执行中", null);
                    client.verifyPin(pin);
                    scanDialog.updateProgress(85, "操作执行中", null);
                    client.reset();
                    CardSessionStore.markReset();
                    scanDialog.showSuccess("操作执行中", null, () -> {
                        refreshStatusUi();
                        selectTab(0, true);
                    });
                }
            } catch (TagLostException e) {
                scanDialog.showError("卡片提前移开", "NFC 通信中断。写操作不会自动重试，请重新扫描确认卡片状态。");
            } catch (TonCardClient.ApduException e) {
                scanDialog.showError("卡片拒绝操作", e.getMessage());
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
        if (pendingPin != null) {
            Arrays.fill(pendingPin, (byte) 0);
            pendingPin = null;
        }
    }
}
