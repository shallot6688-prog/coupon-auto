package com.qt.couponauto;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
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

    /**
     * 通道一：所有窗口里找该文本，对每个命中取「面积最小的可点击祖先」（= 最内层按钮，
     * 避免点到外层卡片/遮罩把弹窗关掉），选全屏面积最小的一个执行 ACTION_CLICK。
     */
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

        AccessibilityNodeInfo best = null;
        int bestArea = Integer.MAX_VALUE;
        Rect bestRect = null;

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
            for (int k = 0; k < hits.size(); k++) {
                AccessibilityNodeInfo target = findClickable(hits.get(k), 4);
                if (target == null) {
                    continue;
                }
                Rect r = new Rect();
                try {
                    target.getBoundsInScreen(r);
                } catch (Throwable t) {
                    continue;
                }
                int area = r.width() * r.height();
                if (area > 0 && area < bestArea) {
                    bestArea = area;
                    best = target;
                    bestRect = r;
                }
            }
        }

        if (best == null) {
            return false;
        }

        String cls = "";
        try {
            cls = best.getClassName() == null ? "" : best.getClassName().toString();
        } catch (Throwable t) {
        }
        try {
            if (!best.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        if (bestRect != null) {
            LogBus.add("文本点击目标 " + cls + " " + bestRect.width() + "x" + bestRect.height()
                    + " @" + bestRect.centerX() + "," + bestRect.centerY());
        }
        return true;
    }

    /** 自身或最多 steps 层内的可点击祖先 */
    private AccessibilityNodeInfo findClickable(AccessibilityNodeInfo node, int steps) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i <= steps && cur != null; i++) {
            try {
                if (cur.isClickable()) {
                    return cur;
                }
            } catch (Throwable t) {
            }
            try {
                cur = cur.getParent();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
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
