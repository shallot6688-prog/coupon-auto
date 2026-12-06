package com.qt.couponauto;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 主界面：不依赖 AndroidX，全部用代码搭 UI，纯框架类，编译面最小 */
public class MainActivity extends Activity {

    private TextView statusView;
    private TextView logView;
    private ScrollView logScroll;
    private EditText pkgEdit;
    private EditText btnEdit;
    private EditText hintEdit;
    private Button toggleBtn;
    private Button capBtn;
    private final Handler ui = new Handler();

    private static final int REQ_CAP = 1001;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(buildUi());

        Config cfg = Config.load(this);
        pkgEdit.setText(cfg.targetPkg);
        btnEdit.setText(cfg.buttonText);
        hintEdit.setText(cfg.couponHint);

        ui.post(ticker);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAP) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            LogBus.add("录屏授权被取消");
            return;
        }
        try {
            Intent svc = new Intent(this, ProjectionService.class);
            svc.putExtra("code", resultCode);
            svc.putExtra("data", data);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
            LogBus.add("已请求启动录屏识别");
        } catch (Exception e) {
            LogBus.add("启动录屏服务失败: " + e.getClass().getSimpleName());
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("领券助手");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("直播间弹出优惠券时自动点击「立即领取」，只监听你设定的应用。");
        sub.setTextSize(12);
        sub.setTextColor(Color.DKGRAY);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setTextColor(Color.BLACK);
        statusView.setPadding(0, 0, 0, dp(8));
        root.addView(statusView);

        Button openSettings = new Button(this);
        openSettings.setText("① 打开无障碍设置，开启「领券助手」");
        openSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception e) {
                    LogBus.add("跳转无障碍设置失败: " + e.getClass().getSimpleName());
                }
            }
        });
        root.addView(openSettings, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        capBtn = new Button(this);
        capBtn.setText("② 授权截屏并开始识别");
        capBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    MediaProjectionManager mpm = (MediaProjectionManager)
                            getSystemService(MEDIA_PROJECTION_SERVICE);
                    startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAP);
                } catch (Exception e) {
                    LogBus.add("发起录屏授权失败: " + e.getClass().getSimpleName());
                }
            }
        });
        root.addView(capBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pkgEdit = addField(root, "目标应用包名（留空=任意应用）", InputType.TYPE_CLASS_TEXT);
        btnEdit = addField(root, "按钮文字", InputType.TYPE_CLASS_TEXT);
        hintEdit = addField(root, "券标题关键词（用于去重）", InputType.TYPE_CLASS_TEXT);

        toggleBtn = new Button(this);
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Config cfg = Config.load(MainActivity.this);
                cfg.enabled = !cfg.enabled;
                cfg.targetPkg = pkgEdit.getText().toString().trim();
                cfg.buttonText = fallback(btnEdit.getText().toString(), "立即领取");
                cfg.couponHint = fallback(hintEdit.getText().toString(), "兑换券");
                Config.save(MainActivity.this, cfg);
                LogBus.add(cfg.enabled ? "已开始监听" : "已暂停监听");
                refresh();
            }
        });
        root.addView(toggleBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setPadding(0, dp(12), 0, dp(4));

        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志");
        logTitle.setTextSize(13);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logTitle.setTextColor(Color.BLACK);
        logHead.addView(logTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button clearBtn = new Button(this);
        clearBtn.setText("清空");
        clearBtn.setTextSize(12);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LogBus.clear();
                refresh();
            }
        });
        logHead.addView(clearBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(logHead);

        logScroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTextColor(Color.BLACK);
        logView.setTypeface(Typeface.MONOSPACE);
        logScroll.addView(logView);
        root.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private EditText addField(LinearLayout parent, String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setTextSize(14);
        et.setInputType(inputType);
        et.setSingleLine(true);
        parent.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return et;
    }

    private String fallback(String s, String def) {
        if (s == null || s.trim().length() == 0) {
            return def;
        }
        return s.trim();
    }

    private boolean isAccessibilityOn() {
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null) {
                return false;
            }
            return s.contains(getPackageName()) && s.contains("ClaimService");
        } catch (Exception e) {
            return false;
        }
    }

    private void refresh() {
        if (statusView == null) {
            return;
        }
        Config cfg = Config.load(this);
        boolean on = isAccessibilityOn();
        statusView.setText("无障碍服务: " + (on ? "已开启" : "未开启")
                + "　|　监听状态: " + (cfg.enabled ? "运行中" : "已暂停"));
        statusView.setTextColor(on ? Color.parseColor("#2E7D32") : Color.parseColor("#C62828"));
        toggleBtn.setText(cfg.enabled ? "暂停监听" : "开始监听");

        logView.setText(TextUtils.join("\n", LogBus.snapshot()));
        logScroll.post(new Runnable() {
            @Override
            public void run() {
                logScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }
}
