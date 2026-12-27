package io.github.tyumint.toncardsigner.ui;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * 统一处理 Android Edge-to-Edge 与 WindowInsets 安全区：
 * - 顶部预留 statusBars 高度，避免内容被状态栏/挖孔遮挡；
 * - 底部预留 navigationBars（以及弹出键盘时的 ime）高度，避免内容被底部小白条遮挡。
 */
public final class EdgeToEdgeHelper {

    private EdgeToEdgeHelper() { }

    /**
     * 适用于顶部与底部都在同一根容器内处理的页面（如子任务页与签名确认页）。
     */
    public static void applyRootInsets(Activity activity) {
        enableEdgeToEdge(activity);
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        View root = content.getChildAt(0);
        final int baseLeft = root.getPaddingLeft();
        final int baseTop = root.getPaddingTop();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets topInsets = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            Insets imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime());
            int bottom = Math.max(navInsets.bottom, imeInsets.bottom);
            v.setPadding(
                    baseLeft + Math.max(topInsets.left, navInsets.left),
                    baseTop + topInsets.top,
                    baseRight + Math.max(topInsets.right, navInsets.right),
                    baseBottom + bottom
            );
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    /**
     * 适用于带底部导航栏的主页面：顶部状态栏 inset 给 topContainer，底部导航栏 inset 给 bottomNav。
     * 这样底栏背景色会自然延伸到小白条下方，内容和按钮都不会被遮挡。
     */
    public static void applyMainInsets(Activity activity, View topContainer, View bottomNav) {
        enableEdgeToEdge(activity);
        final int topBaseLeft = topContainer.getPaddingLeft();
        final int topBaseTop = topContainer.getPaddingTop();
        final int topBaseRight = topContainer.getPaddingRight();
        final int topBaseBottom = topContainer.getPaddingBottom();

        final int navBaseLeft = bottomNav.getPaddingLeft();
        final int navBaseTop = bottomNav.getPaddingTop();
        final int navBaseRight = bottomNav.getPaddingRight();
        final int navBaseBottom = bottomNav.getPaddingBottom();

        ViewGroup content = activity.findViewById(android.R.id.content);
        View root = (content != null && content.getChildCount() > 0) ? content.getChildAt(0) : topContainer;

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets topInsets = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            int left = Math.max(topInsets.left, navInsets.left);
            int right = Math.max(topInsets.right, navInsets.right);
            topContainer.setPadding(
                    topBaseLeft + left,
                    topBaseTop + topInsets.top,
                    topBaseRight + right,
                    topBaseBottom
            );
            bottomNav.setPadding(
                    navBaseLeft + left,
                    navBaseTop,
                    navBaseRight + right,
                    navBaseBottom + navInsets.bottom
            );
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private static void enableEdgeToEdge(Activity activity) {
        Window window = activity.getWindow();
        if (window == null) return;
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);

        boolean isNight = (activity.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!isNight);
            controller.setAppearanceLightNavigationBars(!isNight);
        }
    }
}
