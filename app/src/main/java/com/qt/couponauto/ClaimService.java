package com.qt.couponauto;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * 核心服务：监听窗口变化 → 找「立即领取」→ 点击 → 1.5 秒后校验 → 同一张券最多点 N 次
 *
 * 三级点击策略：可点击祖先 ACTION_CLICK → 手势点击节点中心 → 记录失败
 * 全部在无障碍线程外做延时校验，避免 ANR
 */
public class ClaimService extends AccessibilityService {

    private static final long SCAN_THROTTLE_MS = 300L;
    private static final long VERIFY_DELAY_MS = 1500L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<String, Integer> tapTimes = new HashMap<String, Integer>();
    private long lastScanAt = 0L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        LogBus.add("无障碍服务已启动");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return;
        }

        long now = SystemClock.uptimeMillis();
        if (now - lastScanAt < SCAN_THROTTLE_MS) {
            return;
        }
        lastScanAt = now;

        try {
            scan();
        } catch (Throwable t) {
            LogBus.add("扫描异常: " + t.getClass().getSimpleName());
        }
    }

    @Override
    public void onInterrupt() {
    }

    private void scan() {
        Config cfg = Config.load(this);
        if (!cfg.enabled) {
            return;
        }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }

        String pkg = root.getPackageName() == null ? "" : root.getPackageName().toString();
        if (pkg.length() == 0) {
            return;
        }
        if (pkg.equals(getPackageName())) {
            return;
        }
        if (cfg.targetPkg != null && cfg.targetPkg.length() > 0 && !pkg.contains(cfg.targetPkg)) {
            return;
        }

        List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText(cfg.buttonText);
        if (hits == null || hits.isEmpty()) {
            return;
        }

        AccessibilityNodeInfo btn = hits.get(hits.size() - 1);
        if (btn == null) {
            return;
        }

        String key = couponKey(root, cfg.couponHint);
        Integer usedObj = tapTimes.get(key);
        int used = usedObj == null ? 0 : usedObj.intValue();
        if (used >= cfg.maxTapPerCoupon) {
            return;
        }

        if (!clickNode(btn)) {
            LogBus.add("点不动: " + key);
            return;
        }

        tapTimes.put(key, Integer.valueOf(used + 1));
        LogBus.add("点击领取 | " + key + " | 第" + (used + 1) + "次");

        final Config fcfg = cfg;
        final String fkey = key;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                verify(fcfg, fkey);
            }
        }, VERIFY_DELAY_MS);
    }

    private void verify(Config cfg, String key) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            LogBus.add("结果未知(界面已离开) | " + key);
            return;
        }

        List<AccessibilityNodeInfo> left = root.findAccessibilityNodeInfosByText(cfg.buttonText);
        boolean still = left != null && !left.isEmpty();

        String[] words = new String[]{"领取成功", "已领取", "领取完成", "已放入", "已抢完", "已被领完", "领取失败", "活动结束"};
        String hint = "";
        for (int i = 0; i < words.length; i++) {
            List<AccessibilityNodeInfo> r = root.findAccessibilityNodeInfosByText(words[i]);
            if (r != null && !r.isEmpty()) {
                hint = words[i];
                break;
            }
        }

        if (hint.length() > 0) {
            LogBus.add("结果: " + hint + " | " + key);
        } else if (!still) {
            LogBus.add("结果: 弹窗已消失(视为成功) | " + key);
        } else {
            LogBus.add("结果: 未确认，等下次事件重试 | " + key);
        }
    }

    /** 优先点可点击祖先，实在不行按坐标手势点击（带 ±5px 抖动） */
    private boolean clickNode(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur.isClickable()) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
            }
            cur = cur.getParent();
        }

        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.width() <= 0 || r.height() <= 0) {
            return false;
        }
        int x = r.centerX() + (int) ((Math.random() - 0.5) * 10);
        int y = r.centerY() + (int) ((Math.random() - 0.5) * 10);
        return tap(x, y);
    }

    private boolean tap(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0L, 60L);
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(gd, null, null);
    }

    /** 券标题当作幂等键，抠不到就按 30 秒时间桶兜底 */
    private String couponKey(AccessibilityNodeInfo root, String hint) {
        List<String> found = new ArrayList<String>();
        collect(root, hint, found, 0);
        if (!found.isEmpty()) {
            String s = found.get(0).replaceAll("\\s+", "");
            if (s.length() > 40) {
                s = s.substring(0, 40);
            }
            return s;
        }
        return "T" + (System.currentTimeMillis() / 30000L);
    }

    private void collect(AccessibilityNodeInfo n, String hint, List<String> out, int depth) {
        if (n == null || depth > 25 || out.size() > 0) {
            return;
        }
        CharSequence t = n.getText();
        if (t != null && t.toString().contains(hint)) {
            out.add(t.toString());
            return;
        }
        int c = n.getChildCount();
        for (int i = 0; i < c; i++) {
            collect(n.getChild(i), hint, out, depth + 1);
            if (out.size() > 0) {
                return;
            }
        }
    }
}
