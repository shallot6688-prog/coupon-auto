package com.qt.couponauto;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.nio.ByteBuffer;

/**
 * 录屏识别服务：用 MediaProjection 拿屏幕帧，找橙色大按钮，点它。
 * 点亮靠 ClaimService（无障碍服务）的 dispatchGesture。
 */
public class ProjectionService extends Service {

    private static final int SCALE = 2;
    private static final long ANALYZE_INTERVAL_MS = 1000L;
    private static final long MIN_TAP_GAP_MS = 5000L;
    private static final int MAX_TAP = 3;
    private static final String CH_ID = "coupon_monitor";

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;

    private long lastAnalyzeAt = 0L;
    private long lastTapAt = 0L;
    private long lastBeatAt = 0L;
    private long lastTextTapAt = 0L;
    private int frameCount = 0;
    private boolean imageBusy = false;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** 不依赖系统回调，主动去 ImageReader 取最新帧；顺带每 10 秒报心跳 */
    private final Runnable pollFrame = new Runnable() {
        @Override
        public void run() {
            if (reader != null && !imageBusy) {
                imageBusy = true;
                Image img = null;
                try {
                    img = reader.acquireLatestImage();
                } catch (Throwable t) {
                }
                if (img != null) {
                    handleImage(img);
                }
                imageBusy = false;
            }

            long t = SystemClock.uptimeMillis();
            if (t - lastBeatAt > 10000L) {
                lastBeatAt = t;
                LogBus.add("心跳 帧数=" + frameCount + " 监听="
                        + (Config.load(ProjectionService.this).enabled ? "开" : "关"));
            }
            mainHandler.postDelayed(this, 1200L);
        }
    };
    private int lastX = -1;
    private int lastY = -1;
    private int tapCount = 0;
    private boolean hadButton = false;
    private int missStreak = 0;
    private boolean awaitResult = false;
    private boolean warnedNoAccess = false;
    private int lastHits = 0;
    private int lastBands = 0;
    private long lastDiagAt = 0L;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }

        if (intent == null) {
            return START_STICKY;
        }
        int code = intent.getIntExtra("code", 0);
        Intent data = null;
        try {
            data = (Intent) intent.getParcelableExtra("data");
        } catch (Throwable t) {
        }
        if (data == null || code == 0) {
            LogBus.add("录屏授权数据为空，请重新点「授权截屏」");
            stopSelf();
            return START_NOT_STICKY;
        }
        startProjection(code, data);
        return START_STICKY;
    }

    private void startProjection(int code, Intent data) {
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) {
                LogBus.add("获取 MediaProjection 失败");
                stopSelf();
                return;
            }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    LogBus.add("录屏已停止（需重新授权）");
                    stopSelf();
                }
            }, new Handler(Looper.getMainLooper()));

            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getMetrics(dm);

            int outW = Math.max(1, dm.widthPixels / SCALE);
            int outH = Math.max(1, dm.heightPixels / SCALE);
            int dpi = Math.max(1, dm.densityDpi / SCALE);

            reader = ImageReader.newInstance(outW, outH, PixelFormat.RGBA_8888, 2);
            virtualDisplay = projection.createVirtualDisplay("coupon-monitor", outW, outH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, null);

            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader r) {
                    Image img = null;
                    try {
                        img = r.acquireLatestImage();
                    } catch (Throwable t) {
                    }
                    if (img != null) {
                        handleImage(img);
                    }
                }
            }, mainHandler);

            lastBeatAt = SystemClock.uptimeMillis();
            mainHandler.post(pollFrame);

            LogBus.add("录屏监控已启动 " + outW + "x" + outH
                    + " 监听=" + (Config.load(this).enabled ? "开" : "关"));
        } catch (Throwable t) {
            LogBus.add("启动录屏失败: " + t.getClass().getSimpleName());
            stopSelf();
        }
    }

    private void handleImage(Image img) {
        frameCount++;

        long now = SystemClock.uptimeMillis();
        if (now - lastAnalyzeAt < ANALYZE_INTERVAL_MS) {
            try {
                img.close();
            } catch (Throwable ignore) {
            }
            return;
        }
        lastAnalyzeAt = now;

        Bitmap bmp = null;
        try {
            bmp = toBitmap(img);
        } catch (Throwable t) {
            LogBus.add("帧转换失败: " + t.getClass().getSimpleName());
        } finally {
            try {
                img.close();
            } catch (Throwable ignore) {
            }
        }
        if (bmp != null) {
            try {
                analyze(bmp);
            } finally {
                bmp.recycle();
            }
        }
    }

    private Bitmap toBitmap(Image img) {
        Image.Plane[] planes = img.getPlanes();
        if (planes == null || planes.length == 0) {
            return null;
        }
        Image.Plane plane = planes[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int w = img.getWidth();
        int h = img.getHeight();
        int rowPadding = rowStride - pixelStride * w;

        Bitmap raw = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888);
        raw.copyPixelsFromBuffer(buffer);
        if (rowPadding == 0) {
            return raw;
        }
        Bitmap cropped = Bitmap.createBitmap(raw, 0, 0, w, h);
        raw.recycle();
        return cropped;
    }

    private void analyze(Bitmap bmp) {
        Config cfg = Config.load(this);
        if (!cfg.enabled) {
            long t = SystemClock.uptimeMillis();
            if (t - lastDiagAt > 10000L) {
                lastDiagAt = t;
                LogBus.add("已暂停监听（回 App 点「开始监听」）");
            }
            return;
        }

        // 录屏切页/锁屏常返回近全黑帧，跳过，别拿它当"按钮消失"
        if (isBlankFrame(bmp)) {
            return;
        }

        // 通道一优先：节点树文本点击，不吃「模拟点击」权限
        long tn = SystemClock.uptimeMillis();
        if (tn - lastTextTapAt > 5000L && ClaimService.ready()
                && ClaimService.clickByText(cfg.buttonText)) {
            lastTextTapAt = tn;
            lastTapAt = tn;
            awaitResult = true;
            LogBus.add("文本通道: 命中并点击「" + cfg.buttonText + "」");
            return;
        }

        Rect btn = findOrangeButton(bmp);
        if (btn == null) {
            if (awaitResult) {
                awaitResult = false;
                LogBus.add("复查: 按钮已消失，点击生效");
            }
            if (hadButton) {
                missStreak++;
                if (missStreak >= 3) {
                    hadButton = false;
                    missStreak = 0;
                    tapCount = 0;
                    lastX = -1;
                    lastY = -1;
                    LogBus.add("结果: 连续3帧无按钮，判定领取成功");
                }
            }
            diag();
            return;
        }

        if (!hadButton) {
            hadButton = true;
            missStreak = 0;
            LogBus.add("检测到领取按钮");
        }
        missStreak = 0;

        long now = SystemClock.uptimeMillis();

        if (awaitResult && now - lastTapAt > 1200L) {
            awaitResult = false;
            LogBus.add("复查: 点击后按钮仍在，判定未生效");
        }

        boolean sameSpot = lastX > 0
                && Math.abs(btn.centerX() - lastX) < 40
                && Math.abs(btn.centerY() - lastY) < 80;

        if (sameSpot && tapCount >= MAX_TAP) {
            return;
        }
        if (sameSpot && now - lastTapAt < MIN_TAP_GAP_MS) {
            return;
        }

        if (!ClaimService.ready()) {
            if (!warnedNoAccess) {
                warnedNoAccess = true;
                LogBus.add("找到按钮，但无障碍服务未开启，无法点击");
            }
            return;
        }
        warnedNoAccess = false;

        // 同一位置连点不中时，向上/下偏移再试
        int offset = 0;
        int bh = btn.height();
        if (sameSpot && tapCount == 1) {
            offset = (int) (bh * 0.22);
        } else if (sameSpot && tapCount == 2) {
            offset = -(int) (bh * 0.22);
        }

        int x = (btn.centerX() + (int) ((Math.random() - 0.5) * 6)) * SCALE;
        int y = (btn.centerY() + offset + (int) ((Math.random() - 0.5) * 6)) * SCALE;

        if (ClaimService.tapAt(x, y)) {
            if (!sameSpot) {
                tapCount = 0;
            }
            tapCount++;
            lastTapAt = now;
            lastX = btn.centerX();
            lastY = btn.centerY();
            awaitResult = true;
            LogBus.add("图像命中｜点击(" + x + "," + y + ") 第" + tapCount + "次");
        } else {
            LogBus.add("点击派发失败");
        }
    }

    /** 按行扫描横向连续橙色块找按钮，避免粉色弹窗背景把范围撑爆 */
    /** 近全黑/纯色帧视为无效（录屏切页时常见），返回 true 表示跳过 */
    private boolean isBlankFrame(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int sum = 0;
        int n = 0;
        for (int y = (int) (h * 0.10); y < h * 0.90; y += Math.max(1, h / 20)) {
            for (int x = (int) (w * 0.10); x < w * 0.90; x += Math.max(1, w / 20)) {
                int c = bmp.getPixel(x, y);
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                sum += (r + g + b) / 3;
                n++;
            }
        }
        return n == 0 || (sum / n) < 18;
    }

    private Rect findOrangeButton(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int step = 3;
        int x0 = (int) (w * 0.15);
        int x1 = (int) (w * 0.85);
        int y0 = (int) (h * 0.28);
        int y1 = (int) (h * 0.88);
        if (x1 <= x0 || y1 <= y0) {
            return null;
        }

        int minRowHits = (int) (((x1 - x0) / step) * 0.30);
        lastHits = 0;
        lastBands = 0;

        Rect best = null;
        int bestArea = 0;

        boolean inBand = false;
        int bMinY = 0, bMaxY = 0, bMinX = 0, bMaxX = 0;

        for (int y = y0; y <= y1; y += step) {
            int rowHits = 0;
            int rowMinX = Integer.MAX_VALUE;
            int rowMaxX = -1;
            for (int x = x0; x < x1; x += step) {
                int c = bmp.getPixel(x, y);
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r >= 200 && g >= 55 && g <= 175 && b <= 135 && g >= b + 8) {
                    rowHits++;
                    if (x < rowMinX) {
                        rowMinX = x;
                    }
                    if (x > rowMaxX) {
                        rowMaxX = x;
                    }
                }
            }
            lastHits += rowHits;

            if (rowHits >= minRowHits) {
                if (!inBand) {
                    inBand = true;
                    bMinY = y;
                    bMinX = rowMinX;
                    bMaxX = rowMaxX;
                }
                bMaxY = y;
                if (rowMinX < bMinX) {
                    bMinX = rowMinX;
                }
                if (rowMaxX > bMaxX) {
                    bMaxX = rowMaxX;
                }
            } else if (inBand) {
                Rect r = judgeBand(bMinY, bMaxY, bMinX, bMaxX, w, h, step);
                if (r != null) {
                    lastBands++;
                    int area = r.width() * r.height();
                    if (area > bestArea) {
                        bestArea = area;
                        best = r;
                    }
                }
                inBand = false;
            }
        }

        if (inBand) {
            Rect r = judgeBand(bMinY, bMaxY, bMinX, bMaxX, w, h, step);
            if (r != null) {
                lastBands++;
                int area = r.width() * r.height();
                if (area > bestArea) {
                    best = r;
                }
            }
        }

        return best;
    }

    private Rect judgeBand(int minY, int maxY, int minX, int maxX, int w, int h, int step) {
        int bw = maxX - minX;
        int bh = maxY - minY + step;
        if (bw <= 0 || bh <= 0) {
            return null;
        }
        double ratio = (double) bw / (double) bh;
        int cx = (minX + maxX) / 2;

        boolean widthOk = bw > w * 0.30;
        boolean heightOk = bh > h * 0.008 && bh < h * 0.22;
        boolean ratioOk = ratio > 1.3 && ratio < 20.0;
        boolean centered = cx > w * 0.20 && cx < w * 0.80;

        if (widthOk && heightOk && ratioOk && centered) {
            return new Rect(minX, minY, maxX, maxY);
        }
        return null;
    }

    private void diag() {
        long now = SystemClock.uptimeMillis();
        if (now - lastDiagAt < 8000L) {
            return;
        }
        lastDiagAt = now;
        LogBus.add("未命中｜橙色像素=" + lastHits + "｜候选区段=" + lastBands);
    }

    private Notification buildNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CH_ID, "领券监控",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("正在识别直播间优惠券弹窗");
            nm.createNotificationChannel(ch);
            builder = new Notification.Builder(this, CH_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        return builder.setContentTitle("领券助手监控中")
                .setContentText("检测到兑换券会自动点击")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        try {
            mainHandler.removeCallbacks(pollFrame);
        } catch (Throwable ignore) {
        }
        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
        } catch (Throwable ignore) {
        }
        try {
            if (reader != null) {
                reader.close();
                reader = null;
            }
        } catch (Throwable ignore) {
        }
        try {
            if (projection != null) {
                projection.stop();
                projection = null;
            }
        } catch (Throwable ignore) {
        }
        super.onDestroy();
    }
}
