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

public class ClaimService extends AccessibilityService {

    private static final long SCAN_THROTTLE_MS = 300L;
    private static final long VERIFY_DELAY_MS = 1500L;
    private static final long DIAG_THROTTLE_MS = 8000L;
    private static final long POLL_INTERVAL_MS = 2000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<String, Integer> tapTimes = new HashMap<String, Integer>();
    private long lastScanAt = 0L;
    private long lastDiagAt = 0L;
    private String lastDiagPkg = "";
    private boolean warnedNotPkg = false;
    private int eventCount = 0;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            try {
                scan();
            } catch (Throwable t) {
                LogBus.add("轮询异常: " + t.getClass().getSimpleName());
            }
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        LogBus.add("无障碍服务已启动，开始轮询");
        handler.postDelayed(pollTask, 1000L);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        eventCount++;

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

    @Override
    public void onDestroy() {
        handler.removeCallbacks(pollTask);
        super.onDestroy();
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
        if (pkg.length() == 0 || pkg.equals(getPackageName())) {
            return;
        }

        String want = cfg.targetPkg == null ? "" : cfg.targetPkg.trim();
        boolean filterOn = want.length() > 0 && isPackageLike(want);
        if (filterOn && !pkg.contains(want)) {
            return;
        }
        if (!filterOn && want.length() > 0 && !warnedNotPkg) {
            warnedNotPkg = true;
            LogBus.add("提示: 「" + want + "」不是包名，已按不限应用处理");
        }

        List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText(cfg.buttonText);
        if (hits == null || hits.isEmpty()) {
            diagnose(pkg, "未找到「" + cfg.buttonText + "」");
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

    /** 未命中时记录现场：包名 + 事件数 + 界面上能读到的文字 */
    private void diagnose(String pkg, String reason) {
        long now = SystemClock.uptimeMillis();
        if (now - lastDiagAt < DIAG_THROTTLE_MS && pkg.equals(lastDiagPkg)) {
            return;
        }
        lastDiagAt = now;
        lastDiagPkg = pkg;

        List<String> texts = new ArrayList<String>();
        collectTexts(getRootInActiveWindow(), texts, 0);

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) {
            if (i > 0) {
                sb.append("｜");
            }
            sb.append(texts.get(i));
        }
        if (texts.isEmpty()) {
            sb.append("(空)");
        }
        LogBus.add("诊断 " + reason + " pkg=" + pkg + " 事件数=" + eventCount + " 可见文本: " + sb.toString());
    }

    private void collectTexts(AccessibilityNodeInfo n, List<String> out, int depth) {
        if (n == null || depth > 30 || out.size() >= 15) {
            return;
        }
        String s = n.getText() != null ? n.getText().toString().trim() : "";
        if (s.length() == 0 && n.getContentDescription() != null) {
            s = n.getContentDescription().toString().trim();
        }
        if (s.length() > 0) {
            if (s.length() > 18) {
                s = s.substring(0, 18);
            }
            out.add(s);
        }
        int c = n.getChildCount();
        for (int i = 0; i < c; i++) {
            collectTexts(n.getChild(i), out, depth + 1);
            if (out.size() >= 15) {
                return;
            }
        }
    }

    private boolean isPackageLike(String s) {
        if (s.indexOf('.') <= 0 || s.indexOf(' ') >= 0) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) {
                return false;
            }
        }
        return true;
    }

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
