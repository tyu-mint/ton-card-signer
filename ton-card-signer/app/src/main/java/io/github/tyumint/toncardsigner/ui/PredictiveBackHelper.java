package io.github.tyumint.toncardsigner.ui;

import android.graphics.Color;
import android.graphics.Outline;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.activity.BackEventCompat;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

/**
 * 基于 AndroidX BackEventCompat 的应用内实时预测性返回（Predictive Back）跟手动画。
 * 在系统侧滑手势期间实时响应 progress (0..1) 与滑动边缘，驱动页面跟手缩放、侧向/纵向微移与动态圆角裁剪，
 * 避免部分定制 ROM 隐藏默认跨 Activity 预测性返回导致看不到动画的问题。
 */
public final class PredictiveBackHelper {

    private static final Interpolator M3_EASING = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final float MIN_SCALE = 0.88f;
    private static final float MAX_SHIFT_X_DP = 28f;
    private static final float MAX_SHIFT_Y_DP = 16f;
    private static final float MAX_CORNER_DP = 28f;

    private PredictiveBackHelper() { }

    /**
     * 为子页面挂载实时预测性返回动画。
     * @param onCommit 返回确认时执行的回调（例如 setResult + finish）。
     */
    public static void attach(AppCompatActivity activity, Runnable onCommit) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        final View root = content.getChildAt(0);
        // 透明窗口底层，侧滑缩小时直接透出真实的上一页（配合极轻的渐隐暗幕增强层次感）
        content.setBackgroundColor(Color.TRANSPARENT);

        final float density = activity.getResources().getDisplayMetrics().density;
        final float maxShiftX = MAX_SHIFT_X_DP * density;
        final float maxShiftY = MAX_SHIFT_Y_DP * density;
        final float maxCorner = MAX_CORNER_DP * density;

        final float[] currentRadius = {0f};
        root.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), currentRadius[0]);
            }
        });

        activity.getOnBackPressedDispatcher().addCallback(activity, new OnBackPressedCallback(true) {
            private float startTouchY = -1f;

            @Override
            public void handleOnBackStarted(@NonNull BackEventCompat backEvent) {
                root.animate().cancel();
                startTouchY = backEvent.getTouchY();
                root.setClipToOutline(true);
                boolean fromLeft = backEvent.getSwipeEdge() == BackEventCompat.EDGE_LEFT;
                root.setPivotX(fromLeft ? root.getWidth() * 0.85f : root.getWidth() * 0.15f);
                root.setPivotY(root.getHeight() * 0.5f);
            }

            @Override
            public void handleOnBackProgressed(@NonNull BackEventCompat backEvent) {
                float raw = backEvent.getProgress();
                float p = M3_EASING.getInterpolation(Math.max(0f, Math.min(1f, raw)));
                boolean fromLeft = backEvent.getSwipeEdge() == BackEventCompat.EDGE_LEFT;

                float scale = 1f - (1f - MIN_SCALE) * p;
                float tx = (fromLeft ? 1f : -1f) * maxShiftX * p;
                float ty = 0f;
                if (startTouchY >= 0f && root.getHeight() > 0) {
                    float dyRatio = (backEvent.getTouchY() - startTouchY) / (root.getHeight() * 0.5f);
                    dyRatio = Math.max(-1f, Math.min(1f, dyRatio));
                    ty = dyRatio * maxShiftY * p;
                }

                root.setScaleX(scale);
                root.setScaleY(scale);
                root.setTranslationX(tx);
                root.setTranslationY(ty);
                root.setAlpha(1f - 0.08f * p);
                int scrimAlpha = Math.round((1f - p) * 0x33);
                content.setBackgroundColor(Color.argb(scrimAlpha, 0, 0, 0));
                currentRadius[0] = maxCorner * p;
                root.invalidateOutline();
            }

            @Override
            public void handleOnBackCancelled() {
                startTouchY = -1f;
                content.setBackgroundColor(Color.TRANSPARENT);
                root.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationX(0f)
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(180L)
                        .setInterpolator(M3_EASING)
                        .withEndAction(() -> {
                            currentRadius[0] = 0f;
                            root.setClipToOutline(false);
                            root.invalidateOutline();
                        })
                        .start();
            }

            @Override
            public void handleOnBackPressed() {
                startTouchY = -1f;
                content.setBackgroundColor(Color.TRANSPARENT);
                if (root.getScaleX() < 0.99f) {
                    // 从手势缩放位置丝滑淡出关闭
                    root.animate()
                            .scaleX(0.84f)
                            .scaleY(0.84f)
                            .alpha(0f)
                            .setDuration(130L)
                            .setInterpolator(M3_EASING)
                            .withEndAction(() -> {
                                onCommit.run();
                                activity.overridePendingTransition(0, 0);
                            })
                            .start();
                } else {
                    onCommit.run();
                }
            }
        });
    }
}
