package com.qt.couponauto;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.0 图像识别版
 *
 * 背景：兑换券弹窗是播放器上的自绘浮层，任何窗口的无障碍节点树里都没有它的文字。
 * 方案：takeScreenshot() 截屏，在像素里找「橙色大圆角按钮」，命中即按中心坐标点击；
 *      按钮由「有」变「无」视为领取成功。
 */
public class ClaimService extends AccessibilityService {

    private static final long POLL_INTERVAL_MS = 1200L;
    private static final long MIN_TAP_GAP_MS = 5000L;
    private static final int MAX_TAP_PER_COUPON = 3;
    private static final long DIAG_THROTTLE_MS = 6000L;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean imageBusy = false;
    private long lastFrameAt = 0L;
    private long lastTapAt = 0L;
    private int lastTapX = -1;
    private int lastTapY = -1;
    private int tapCount = 0;
    private boolean lastFrameHadButton = false;
    private long lastDiagAt = 0L;
    private boolean warnedNoApi = false;
    private boolean warnedNotPkg = false;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Throwable t) {
                LogBus.add("轮询异常: " + t.getClass().getSimpleName());
            }
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        LogBus.add("服务已启动｜图像识别模式");
        if (Build.VERSION.SDK_INT < 30) {
            LogBus.add("警告: 系统低于 Android 11，无法截屏，需要改用录屏授权方案");
        }
        handler.postDelayed(pollTask, 1000L);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 图像模式不依赖事件
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(pollTask);
        super.onDestroy();
    }

    private void tick() {
        Config cfg = Config.load(this);
        if (!cfg.enabled) {
            return;
        }

        String activePkg = activePackage();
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

        AccessibilityNodeInfo btn = findClaimText(cfg.buttonText);
        if (btn != null) {
            if (clickNode(btn)) {
                lastTapAt = SystemClock.uptimeMillis();
                LogBus.add("文本命中｜点击「" + cfg.buttonText + "」");
                sleepQuiet(1200L);
                return;
            }
        }

        requestFrame(activePkg);
    }

    private void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
        }
    }

    private String activePackage() {
        AccessibilityNodeInfo r = null;
        try {
            r = getRootInActiveWindow();
        } catch (Throwable t) {
        }
        if (r != null && r.getPackageName() != null) {
            return r.getPackageName().toString();
        }
        List<AccessibilityWindowInfo> wins = windows();
        for (int i = 0; i < wins.size(); i++) {
            AccessibilityNodeInfo w = null;
            try {
                w = wins.get(i).getRoot();
            } catch (Throwable t) {
            }
            if (w != null && w.getPackageName() != null) {
                return w.getPackageName().toString();
            }
        }
        return "";
    }

    private List<AccessibilityWindowInfo> windows() {
        List<AccessibilityWindowInfo> list = null;
        try {
            list = getWindows();
        } catch (Throwable t) {
        }
        return list == null ? new ArrayList<AccessibilityWindowInfo>() : list;
    }

    private AccessibilityNodeInfo findClaimText(String text) {
        List<AccessibilityWindowInfo> wins = windows();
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
            if (hits != null && !hits.isEmpty()) {
                return hits.get(hits.size() - 1);
            }
        }
        return null;
    }

    private void requestFrame(final String activePkg) {
        if (Build.VERSION.SDK_INT < 30) {
            if (!warnedNoApi) {
                warnedNoApi = true;
                LogBus.add("无法截屏: 需 Android 11 以上");
            }
            return;
        }
        if (imageBusy) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastFrameAt < POLL_INTERVAL_MS) {
            return;
        }
        lastFrameAt = now;
        imageBusy = true;

        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult result) {
                            Bitmap soft = null;
                            Rect found = null;
                            try {
                                if (Build.VERSION.SDK_INT >= 29) {
                                    Bitmap raw = Bitmap.wrapHardwareBuffer(
                                            result.getHardwareBuffer(), result.getColorSpace());
                                    if (raw != null) {
                                        soft = raw.copy(Bitmap.Config.ARGB_8888, false);
                                        raw.recycle();
                                    }
                                }
                                if (soft != null) {
                                    found = findOrangeButton(soft);
                                }
                            } catch (Throwable t) {
                                LogBus.add("图像解析失败: " + t.getClass().getSimpleName());
                            } finally {
                                try {
                                    result.getHardwareBuffer().close();
                                } catch (Throwable ignore) {
                                }
                                if (soft != null) {
                                    soft.recycle();
                                }
                                imageBusy = false;
                            }
                            onFrameResult(found, activePkg);
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            imageBusy = false;
                            LogBus.add("截屏失败 code=" + errorCode);
                        }
                    });
        } catch (Throwable t) {
            imageBusy = false;
            diagnose("截屏调用异常: " + t.getClass().getSimpleName(), activePkg);
        }
    }

    private void onFrameResult(Rect btn, String activePkg) {
        if (btn == null) {
            if (lastFrameHadButton) {
                lastFrameHadButton = false;
                LogBus.add("结果: 按钮已消失，视为领取成功");
                tapCount = 0;
                lastTapX = -1;
                lastTapY = -1;
            }
            diagnose("未找到橙色按钮", activePkg);
            return;
        }

        lastFrameHadButton = true;
        long now = SystemClock.uptimeMillis();

        boolean sameSpot = lastTapX > 0
                && Math.abs(btn.centerX() - lastTapX) < 60
                && Math.abs(btn.centerY() - lastTapY) < 120;

        if (sameSpot && tapCount >= MAX_TAP_PER_COUPON) {
            return;
        }
        if (sameSpot && now - lastTapAt < MIN_TAP_GAP_MS) {
            return;
        }

        int x = btn.centerX() + (int) ((Math.random() - 0.5) * 8);
        int y = btn.centerY() + (int) ((Math.random() - 0.5) * 8);

        if (tap(x, y)) {
            if (!sameSpot) {
                tapCount = 0;
            }
            tapCount++;
            lastTapAt = now;
            lastTapX = btn.centerX();
            lastTapY = btn.centerY();
            LogBus.add("图像命中｜点击(" + x + "," + y + ") 第" + tapCount + "次");
        } else {
            LogBus.add("点击派发失败");
        }
    }

    private Rect findOrangeButton(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int x0 = (int) (w * 0.20);
        int x1 = (int) (w * 0.80);
        int y0 = (int) (h * 0.35);
        int y1 = (int) (h * 0.85);
        int step = 4;

        int minX = Integer.MAX_VALUE, maxX = -1, minY = Integer.MAX_VALUE, maxY = -1;
        int hits = 0;

        for (int y = y0; y < y1; y += step) {
            for (int x = x0; x < x1; x += step) {
                int c = bmp.getPixel(x, y);
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r > 210 && g > 70 && g < 150 && b < 110) {
                    hits++;
                    if (x < minX) {
                        minX = x;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                    if (y < minY) {
                        minY = y;
                    }
                    if (y > maxY) {
                        maxY = y;
                    }
                }
            }
        }

        if (hits < 200 || maxX <= minX || maxY <= minY) {
            return null;
        }

        int bw = maxX - minX;
        int bh = maxY - minY;
        double ratio = bh == 0 ? 0 : (double) bw / (double) bh;
        int cx = (minX + maxX) / 2;

        boolean wideEnough = bw > w * 0.45;
        boolean heightOk = bh > h * 0.02 && bh < h * 0.13;
        boolean ratioOk = ratio > 2.0 && ratio < 7.0;
        boolean centered = cx > w * 0.30 && cx < w * 0.70;

        double density = (double) hits / (double) ((bw / step + 1) * (bh / step + 1));

        if (wideEnough && heightOk && ratioOk && centered && density > 0.45) {
            return new Rect(minX, minY, maxX, maxY);
        }
        return null;
    }

    private void diagnose(String reason, String pkg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastDiagAt < DIAG_THROTTLE_MS) {
            return;
        }
        if (isNoise(pkg)) {
            return;
        }
        lastDiagAt = now;
        LogBus.add("诊断 " + reason + "｜前台=" + pkg + "｜已点" + tapCount + "次");
    }

    private boolean isNoise(String pkg) {
        if (pkg == null || pkg.length() == 0) {
            return true;
        }
        String p = pkg.toLowerCase();
        return p.contains("systemui") || p.contains("launcher") || p.contains("screenshot")
                || p.contains("permissioncontroller");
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
                try {
                    if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true;
                    }
                } catch (Throwable t) {
                }
            }
            try {
                cur = cur.getParent();
            } catch (Throwable t) {
                cur = null;
            }
        }
        Rect r = new Rect();
        try {
            node.getBoundsInScreen(r);
        } catch (Throwable t) {
            return false;
        }
        if (r.width() <= 0 || r.height() <= 0) {
            return false;
        }
        return tap(r.centerX(), r.centerY());
    }

    private boolean tap(int x, int y) {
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
