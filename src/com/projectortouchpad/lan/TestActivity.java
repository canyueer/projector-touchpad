package com.projectortouchpad.lan;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.MotionEvent;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;

public final class TestActivity extends Activity {
    private WebView page;
    private int moves;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        Button exit = new Button(this);
        exit.setText("返回投影触控板");
        exit.setOnClickListener(view -> finish());
        layout.addView(exit);
        page = new WebView(this);
        page.setBackgroundColor(0xff101419);
        page.getSettings().setJavaScriptEnabled(true);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setBlockNetworkLoads(true);
        layout.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        page.loadUrl("file:///android_asset/test.html");
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                moves = 0;
                Log.i("TouchpadTest", "DOWN " + (int) event.getRawX() + "," + (int) event.getRawY());
                break;
            case MotionEvent.ACTION_MOVE:
                moves++;
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                Log.i("TouchpadTest", MotionEvent.actionToString(event.getAction()) + " "
                        + (int) event.getRawX() + "," + (int) event.getRawY() + " moves=" + moves
                        + " heldMs=" + (event.getEventTime() - event.getDownTime()));
                break;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override protected void onDestroy() {
        ((LinearLayout) page.getParent()).removeView(page);
        page.destroy();
        super.onDestroy();
    }
}
