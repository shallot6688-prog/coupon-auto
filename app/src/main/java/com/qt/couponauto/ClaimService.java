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
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class ClaimService extends AccessibilityService {

    private static final long SCAN_THROTTLE_MS = 300L;
    private static final long VERIFY_DELAY_MS = 1500L;
    private static final long DIAG_THROTTLE_MS = 5000L;
    private static final long POLL_INTERVAL_MS = 2000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<String, Integer> tapTimes = new HashMap<String, Integer>();
    private long lastScanAt = 0L;
    private long lastDiagAt = 0L;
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
        LogBus.add("无障碍服务已启动，多窗口扫描中");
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

    private static class Hit {
        AccessibilityNodeInfo node;
        AccessibilityNodeInfo root;
        String pkg;
    }

    private List<AccessibilityWindowInfo> windows() {
        List<AccessibilityWindowInfo> list = null;
        try {
            list = getWindows();
        } catch (Throwable t) {
        }
        return list == null ? new ArrayList<AccessibilityWindowInfo>() : list;
    }

    private void scan() {
        Config cfg = Config.load(this);
        if (!cfg.enabled) {
            return;
        }

        List<AccessibilityWindowInfo> wins = windows();

        AccessibilityNodeInfo activeRoot = null;
        try {
            activeRoot = getRootInActiveWindow();
        } catch (Throwable t) {
        }
        String activePkg = "";
        if (activeRoot != null && activeRoot.getPackageName() != null) {
            activePkg = activeRoot.getPackageName().toString();
        }
        if (activePkg.length() == 0 || activePkg.equals(getPackageName())) {
            return;
        }

        String want = cfg.targetPkg == null ? "" : cfg.targetPkg.trim();
        boolean filterOn = want.length() > 0 && isPackageLike(want);
        if (filterOn && !activePkg.contains(want)) {
            return;
        }
        if (!filterOn && want.length() > 0 && !warnedNotPkg) {
            warnedNotPkg = true;
            LogBus.add("提示: 「" + want + "」不是包名，已按不限应用处理");
        }

        Hit hit = findClaim(wins, cfg.buttonText);
        if (hit == null) {
            diagnose(activePkg, wins, "未找到「" + cfg.buttonText + "」");
            return;
        }

        String key = couponKey(hit.root, wins, cfg.couponHint);
        Integer usedObj = tapTimes.get(key);
        int used = usedObj == null ? 0 : usedObj.intValue();
        if (used >= cfg.maxTapPerCoupon) {
            return;
        }

        if (!clickNode(hit.node)) {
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

    /** 遍历所有窗口，优先取命中数最少的那个（弹窗层节点少、最干净） */
    private Hit findClaim(List<AccessibilityWindowInfo> wins, String text) {
        Hit best = null;
        int bestCount = Integer.MAX_VALUE;

        for (int i = 0; i < wins.size(); i++) {
            AccessibilityNodeInfo r = null;
            try {
                r = wins.get(i).getRoot();
            } catch (Throwable t) {
            }
            if (r == null) {
                continue;
            }
            List<AccessibilityNodeInfo> hits = null;
            try {
                hits = r.findAccessibilityNodeInfosByText(text);
            } catch (Throwable t) {
            }
            if (hits == null || hits.isEmpty()) {
                continue;
            }
            if (hits.size() < bestCount) {
                bestCount = hits.size();
                best = new Hit();
                best.root = r;
                best.node = hits.get(hits.size() - 1);
                best.pkg = r.getPackageName() == null ? "" : r.getPackageName().toString();
            }
        }
        return best;
    }

    private void verify(Config cfg, String key) {
        List<AccessibilityWindowInfo> wins = windows();

        String[] words = new String[]{"领取成功", "已领取", "领取完成", "已放入", "已抢完", "已被领完", "领取失败", "活动结束"};
        String hint = "";
        for (int i = 0; i < words.length; i++) {
            if (findClaim(wins, words[i]) != null) {
                hint = words[i];
                break;
            }
        }

        Hit still = findClaim(wins, cfg.buttonText);

        if (hint.length() > 0) {
            LogBus.add("结果: " + hint + " | " + key);
        } else if (still == null) {
            LogBus.add("结果: 弹窗已消失(视为成功) | " + key);
        } else {
            LogBus.add("结果: 未确认，等下次重试 | " + key);
        }
    }

    /** 未命中时把所有窗口的文本打出来，一次看清弹窗在第几层 */
    private void diagnose(String activePkg, List<AccessibilityWindowInfo> wins, String reason) {
        long now = SystemClock.uptimeMillis();
        if (now - lastDiagAt < DIAG_THROTTLE_MS) {
            return;
        }
        if (isNoisePackage(activePkg)) {
            return;
        }
        lastDiagAt = now;

        StringBuilder sb = new StringBuilder();
        sb.append("诊断 ").append(reason).append(" 活动窗口=").append(activePkg)
                .append(" 事件数=").append(eventCount).append(" 窗口数=").append(wins.size());

        for (int i = 0; i < wins.size(); i++) {
            AccessibilityNodeInfo r = null;
            try {
                r = wins.get(i).getRoot();
            } catch (Throwable t) {
            }
            String p = "-";
            if (r != null && r.getPackageName() != null) {
                p = r.getPackageName().toString();
            }
            List<String> texts = new ArrayList<String>();
            collectTexts(r, texts, 0, 8);
            StringBuilder ts = new StringBuilder();
            for (int k = 0; k < texts.size(); k++) {
                if (k > 0) {
                    ts.append("｜");
                }
                ts.append(texts.get(k));
            }
            sb.append("  [").append(i).append("]").append(p).append(": ");
            sb.append(ts.length() == 0 ? "(空)" : ts.toString());
        }
        LogBus.add(sb.toString());
    }

    private boolean isNoisePackage(String pkg) {
        if (pkg == null) {
            return true;
        }
        String p = pkg.toLowerCase();
        return p.contains("systemui") || p.contains("launcher") || p.contains("screenshot")
                || p.contains("permissioncontroller");
    }

    private void collectTexts(AccessibilityNodeInfo n, List<String> out, int depth, int limit) {
        if (n == null || depth > 30 || out.size() >= limit) {
            return;
        }
        String s = n.getText() != null ? n.getText().toString().trim() : "";
        if (s.length() == 0 && n.getContentDescription() != null) {
            s = n.getContentDescription().toString().trim();
        }
        if (s.length() > 0) {
            if (s.length() > 16) {
                s = s.substring(0, 16);
            }
            out.add(s);
        }
        int c = n.getChildCount();
        for (int i = 0; i < c; i++) {
            collectTexts(n.getChild(i), out, depth + 1, limit);
            if (out.size() >= limit) {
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

    /** 券标题当幂等键：先在命中窗口找，再遍历其余窗口，最后退化成 30 秒时间桶 */
    private String couponKey(AccessibilityNodeInfo hitRoot, List<AccessibilityWindowInfo> wins, String hint) {
        List<String> found = new ArrayList<String>();
        collect(hitRoot, hint, found, 0);
        if (found.isEmpty()) {
            for (int i = 0; i < wins.size(); i++) {
                AccessibilityNodeInfo r = null;
                try {
                    r = wins.get(i).getRoot();
                } catch (Throwable t) {
                }
                collect(r, hint, found, 0);
                if (!found.isEmpty()) {
                    break;
                }
            }
        }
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
