package io.github.tyumint.toncardsigner.ui;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import io.github.tyumint.toncardsigner.R;

/**
 * 统一 NFC 卡片扫描底部弹窗（Material 3 BottomSheetDialog）。
 * 严格遵循 Stitch 原稿极简单行文案（无多余副标题），仅在出错时展示简短失败原因。
 */
public final class NfcScanDialog {

    private final Activity activity;
    private BottomSheetDialog dialog;
    private ImageView iconView;
    private TextView titleView;
    private TextView errorDetailView;
    private LinearProgressIndicator progressBar;
    private TextView pctView;
    private MaterialButton cancelBtn;
    private Runnable onCancel;

    public NfcScanDialog(Activity activity) {
        this.activity = activity;
    }

    public void showWaiting(String title, String ignoredSubtitle, Runnable onCancel) {
        this.onCancel = onCancel;
        dismiss();
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_nfc_scan, null);
        View sheetRoot = view.findViewById(R.id.nfcSheetRoot);
        iconView = view.findViewById(R.id.nfcModalIcon);
        titleView = view.findViewById(R.id.nfcModalTitle);
        errorDetailView = view.findViewById(R.id.nfcModalErrorDetail);
        progressBar = view.findViewById(R.id.nfcModalProgress);
        pctView = view.findViewById(R.id.nfcModalPct);
        cancelBtn = view.findViewById(R.id.nfcModalCancelBtn);

        final int baseBottom = sheetRoot.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(sheetRoot, (v, insets) -> {
            Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), baseBottom + nav.bottom);
            return insets;
        });

        titleView.setText(title == null || title.isEmpty() ? "操作执行中" : title);
        errorDetailView.setVisibility(View.GONE);
        iconView.setImageResource(R.drawable.ic_contactless);
        iconView.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.primary)));
        progressBar.setProgressCompat(0, false);
        progressBar.setIndicatorColor(ContextCompat.getColor(activity, R.color.primary));
        pctView.setText("0%");
        cancelBtn.setText("取消");
        cancelBtn.setEnabled(true);
        cancelBtn.setOnClickListener(v -> {
            Runnable cb = this.onCancel;
            dismiss();
            if (cb != null) cb.run();
        });

        dialog = new BottomSheetDialog(activity, R.style.Theme_TonCard_BottomSheetDialog);
        dialog.setContentView(view);
        // 等待贴卡态允许系统预测性返回手势下拉取消；开始通信后锁死防误触
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnCancelListener(d -> {
            Runnable cb = this.onCancel;
            this.onCancel = null;
            dialog = null;
            if (cb != null) cb.run();
        });
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.show();
    }

    public void updateProgress(int percent, String title, String ignoredSubtitle) {
        activity.runOnUiThread(() -> {
            if (dialog == null || !dialog.isShowing()) return;
            iconView.setImageResource(R.drawable.ic_sync);
            iconView.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.primary)));
            titleView.setText(title == null || title.isEmpty() ? "操作执行中" : title);
            errorDetailView.setVisibility(View.GONE);
            progressBar.setProgressCompat(percent, true);
            pctView.setText(percent + "%");
            cancelBtn.setEnabled(false);
            dialog.setCancelable(false);
            dialog.setCanceledOnTouchOutside(false);
        });
    }

    public void showSuccess(String title, String ignoredSubtitle, Runnable afterDelay) {
        activity.runOnUiThread(() -> {
            if (dialog == null || !dialog.isShowing()) {
                if (afterDelay != null) afterDelay.run();
                return;
            }
            iconView.setImageResource(R.drawable.ic_check_circle);
            iconView.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.success)));
            titleView.setText(title == null || title.isEmpty() ? "操作执行中" : title);
            errorDetailView.setVisibility(View.GONE);
            progressBar.setIndicatorColor(ContextCompat.getColor(activity, R.color.success));
            progressBar.setProgressCompat(100, true);
            pctView.setText("100%");
            cancelBtn.setEnabled(false);
            titleView.postDelayed(() -> {
                dismiss();
                if (afterDelay != null) afterDelay.run();
            }, 600);
        });
    }

    public void showError(String title, String detail) {
        activity.runOnUiThread(() -> {
            if (dialog == null || !dialog.isShowing()) return;
            iconView.setImageResource(R.drawable.ic_error);
            iconView.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.error)));
            titleView.setText(title);
            if (detail != null && !detail.isEmpty()) {
                errorDetailView.setText(detail);
                errorDetailView.setVisibility(View.VISIBLE);
            }
            progressBar.setIndicatorColor(ContextCompat.getColor(activity, R.color.error));
            cancelBtn.setText("关闭");
            cancelBtn.setEnabled(true);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(true);
        });
    }

    public boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    public void dismiss() {
        if (dialog != null) {
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Exception ignored) {
            }
            dialog = null;
        }
    }
}
