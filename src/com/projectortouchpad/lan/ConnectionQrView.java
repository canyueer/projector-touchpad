package com.projectortouchpad.lan;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;
import io.nayuki.qrcodegen.QrCode;

final class ConnectionQrView extends View {
    private final Paint ink = new Paint();
    private String address = "";
    private QrCode modules;

    ConnectionQrView(Context context) {
        super(context);
        ink.setColor(Color.BLACK);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setAddress(String value) {
        if (address.equals(value)) return;
        address = value;
        modules = QrCode.encodeText(value, QrCode.Ecc.MEDIUM);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (modules == null) return;
        int size = modules.size;
        int scale = Math.min(getWidth(), getHeight()) / (size + 8);
        if (scale == 0) return;
        canvas.drawColor(Color.WHITE);
        int left = (getWidth() - size * scale) / 2;
        int top = (getHeight() - size * scale) / 2;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (!modules.getModule(x, y)) continue;
                int x0 = left + scale * x;
                int y0 = top + scale * y;
                canvas.drawRect(x0, y0, x0 + scale, y0 + scale, ink);
            }
        }
    }
}
