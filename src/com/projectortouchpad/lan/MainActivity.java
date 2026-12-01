package com.projectortouchpad.lan;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xff101419;
    private static final int PANEL = 0xff1a222a;
    private static final int TEXT = 0xffeef6f7;
    private static final int MUTED = 0xffbccbd0;
    private static final int ACCENT = 0xff8be3cd;
    private final Handler main = new Handler();
    private TextView state, url, code, hint;
    private LinearLayout scan;
    private ConnectionQrView qr;
    private Button permission, toggle, rePair, test;
    private String lastRender = "";
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            render();
            main.postDelayed(this, 350);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        LinearLayout outer = new LinearLayout(this);
        outer.setGravity(Gravity.CENTER);
        outer.setPadding(dp(24), dp(18), dp(24), dp(18));
        scroll.addView(outer);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int available = getResources().getDisplayMetrics().widthPixels - dp(48);
        outer.addView(content, new LinearLayout.LayoutParams(Math.min(dp(780), available), -2));

        TextView title = text("投影触控板", 33, TEXT);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(title);
        TextView subtitle = text("用同一 Wi-Fi 下的手机控制这台投影", 17, MUTED);
        add(content, subtitle, 5);

        LinearLayout panel = new LinearLayout(this);
        boolean widePanel = available >= dp(620);
        panel.setOrientation(widePanel ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), dp(14));
        panel.setBackground(shape(PANEL, 0xff32434b));
        add(content, panel, 16);
        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        panel.addView(status, widePanel ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-1, -2));
        state = text("", 18, ACCENT);
        state.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        status.addView(state);
        url = text("", 23, TEXT);
        url.setTypeface(Typeface.MONOSPACE);
        add(status, url, 6);
        code = text("", 24, TEXT);
        code.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(status, code, 4);
        hint = text("", 15, MUTED);
        add(status, hint, 7);
        scan = new LinearLayout(this);
        scan.setOrientation(LinearLayout.VERTICAL);
        scan.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams scanParams = new LinearLayout.LayoutParams(-2, -2);
        scanParams.leftMargin = widePanel ? dp(20) : 0;
        scanParams.topMargin = widePanel ? 0 : dp(14);
        scanParams.gravity = widePanel ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL;
        panel.addView(scan, scanParams);
        qr = new ConnectionQrView(this);
        scan.addView(qr, new LinearLayout.LayoutParams(dp(144), dp(144)));
        TextView scanLabel = text("手机扫码打开控制页", 14, MUTED);
        scanLabel.setGravity(Gravity.CENTER);
        add(scan, scanLabel, 6);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(available < dp(535) ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        add(content, row, 13);
        permission = button(row, "权限设置", false);
        toggle = button(row, "开启控制", true);
        rePair = button(row, "重新配对", false);
        test = button(row, "操作自测", false);
        permission.setOnClickListener(view -> openSettings());
        toggle.setOnClickListener(view -> {
            ControlService service = ControlService.instance;
            if (service == null) openSettings();
            else if (service.running()) service.stopControl();
            else service.startControl();
            render();
        });
        rePair.setOnClickListener(view -> {
            if (ControlService.instance != null) ControlService.instance.rePair();
            render();
        });
        test.setOnClickListener(view -> startActivity(new Intent(this, TestActivity.class)));
        setContentView(scroll);
        render();
        (ControlService.instance == null ? permission : toggle).requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh.run();
    }

    @Override protected void onPause() {
        main.removeCallbacks(refresh);
        super.onPause();
    }

    private void openSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (ActivityNotFoundException error) {
            new AlertDialog.Builder(this).setTitle("首次启用投影触控板")
                    .setMessage("此投影系统没有提供标准无障碍设置页面。若系统菜单也没有「无障碍」，请按使用说明用电脑一次性启用本服务。启用后，日常控制可关闭 ADB 调试。")
                    .setPositiveButton("知道了", null).show();
        }
    }

    private void render() {
        ControlService service = ControlService.instance;
        boolean running = service != null && service.running();
        String pairing = running ? service.code() : "";
        boolean connected = running && service.connected();
        String signature = (service != null) + "|" + running + "|" + connected + "|" + pairing
                + "|" + (running ? service.address() : "") + "|" + (service == null ? "" : service.startError);
        if (signature.equals(lastRender)) return;
        lastRender = signature;
        state.setText(service == null ? "等待开启无障碍权限" : !running ? "控制已停止"
                : connected ? "控制端已连接" : pairing.equals("已配对") ? "等待控制端重连" : "等待手机配对");
        url.setVisibility(running ? View.VISIBLE : View.GONE);
        code.setVisibility(running ? View.VISIBLE : View.GONE);
        scan.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) {
            url.setText(service.address());
            qr.setAddress(service.address() + "/");
            code.setText(pairing.equals("已配对") ? "已配对"
                    : pairing.equals("已过期") ? "配对码已过期" : "配对码  " + pairing);
        }
        hint.setText(service == null ? "进入权限设置，仅开启「投影触控板」，然后返回。"
                : !service.startError.isEmpty() ? service.startError
                : !running ? "开启后，手机浏览器访问投影显示的地址。"
                : pairing.equals("已配对") ? "用原手机打开网页可重连。换手机时选择「重新配对」。"
                : pairing.equals("已过期") ? "选择「重新配对」获取新码。"
                : "扫码或在浏览器输入上方地址。首次连接需输入配对码。");
        toggle.setText(service == null ? "开启权限" : running ? "停止控制" : "开启控制");
        rePair.setEnabled(running);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private void add(LinearLayout parent, View view, int marginTop) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(marginTop);
        parent.addView(view, params);
    }

    private Button button(LinearLayout row, String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setFocusable(true);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setTextColor(new ColorStateList(new int[][]{
                new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{0xff9aa8ad, primary ? BACKGROUND : Color.WHITE}));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, shape(0xff20272e, 0xff303b43));
        states.addState(new int[]{android.R.attr.state_pressed}, shape(primary ? 0xffbaf5e4 : 0xff42625d, ACCENT));
        states.addState(new int[]{android.R.attr.state_focused}, shape(primary ? ACCENT : 0xff29413d, Color.WHITE));
        states.addState(new int[]{}, shape(primary ? ACCENT : PANEL, 0xff3f5058));
        button.setBackground(states);
        boolean horizontal = row.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(horizontal ? 0 : -1, dp(52),
                horizontal ? 1 : 0);
        params.rightMargin = horizontal ? dp(8) : 0;
        params.bottomMargin = horizontal ? 0 : dp(8);
        row.addView(button, params);
        return button;
    }

    private GradientDrawable shape(int fill, int stroke) {
        GradientDrawable draw = new GradientDrawable();
        draw.setColor(fill);
        draw.setCornerRadius(dp(12));
        draw.setStroke(dp(2), stroke);
        return draw;
    }

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }
}
