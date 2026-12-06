package com.qt.couponauto;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

/**
 * v3.0：只负责「点」。截图与识别交给 ProjectionService（录屏授权）。
 * 之所以这样拆：Android 11+ 的 takeScreenshot 在部分国产 ROM 上被禁（SecurityException），
 * 录屏授权走的是系统弹窗，不受该限制。
 */
public class ClaimService extends AccessibilityService {

    private static volatile ClaimService INSTANCE = null;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        LogBus.add("无障碍服务已就绪（负责点击）");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        if (INSTANCE == this) {
            INSTANCE = null;
        }
        super.onDestroy();
    }

    public static boolean ready() {
        return INSTANCE != null;
    }

    public static boolean tapAt(int x, int y) {
        ClaimService s = INSTANCE;
        if (s == null) {
            return false;
        }
        return s.doTap(x, y);
    }

    private boolean doTap(int x, int y) {
        try {
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(p, 0L, 60L);
            GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
            return dispatchGesture(gd, null, null);
        } catch (Throwable t) {
            return false;
        }
    }
}
