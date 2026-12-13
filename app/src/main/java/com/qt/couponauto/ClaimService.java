package com.qt.couponauto;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * v3.5：两条点击通道
 *   通道一 clickByText —— 读节点树 performAction，不需要「模拟点击」权限
 *   通道二 tapAt       —— 注入手势，需要系统「USB调试(安全设置)/允许模拟点击」
 */
public class ClaimService extends AccessibilityService {

    private static volatile ClaimService INSTANCE = null;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        LogBus.add("无障碍服务已就绪（文本点击 + 手势点击）");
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

    /** 通道一：遍历所有窗口找文本节点，向上找可点击祖先执行 ACTION_CLICK */
    public static boolean clickByText(String text) {
        ClaimService s = INSTANCE;
        if (s == null) {
            return false;
        }
        return s.doClickByText(text);
    }

    private boolean doClickByText(String text) {
        List<AccessibilityWindowInfo> wins = null;
        try {
            wins = getWindows();
        } catch (Throwable t) {
        }
        if (wins == null) {
            wins = new ArrayList<AccessibilityWindowInfo>();
        }

        for (int i = 0; i < wins.size(); i++) {
            AccessibilityNodeInfo root = null;
            try {
                root = wins.get(i).getRoot();
            } catch (Throwable t) {
            }
            if (root == null) {
                continue;
            }
            List<AccessibilityNodeInfo> hits = null;
            try {
                hits = root.findAccessibilityNodeInfosByText(text);
            } catch (Throwable t) {
            }
            if (hits == null || hits.isEmpty()) {
                continue;
            }
            for (int k = hits.size() - 1; k >= 0; k--) {
                if (performClick(hits.get(k))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean performClick(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 8 && cur != null; i++) {
            try {
                if (cur.isClickable()
                        && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
            } catch (Throwable t) {
            }
            try {
                cur = cur.getParent();
            } catch (Throwable t) {
                cur = null;
            }
        }
        return false;
    }

    /** 通道二：注入手势 */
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
            p.lineTo(x + 1, y + 1);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(p, 0L, 120L);
            GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
            return dispatchGesture(gd, null, null);
        } catch (Throwable t) {
            return false;
        }
    }
}
