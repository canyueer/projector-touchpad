package com.projectortouchpad.lan;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;

public final class ControlService extends AccessibilityService implements LanServer.Receiver {
    static ControlService instance;
    private final Handler main = new Handler();
    private final AtomicInteger pending = new AtomicInteger();
    private final ArrayDeque<Action> actions = new ArrayDeque<>();
    private final TextInput keyboard = new TextInput();
    private long keyboardGeneration = -1;
    private WindowManager windows;
    private Cursor cursor;
    private Network network;
    private LinkAddress address;
    private LanServer server;
    private int width, height, rotation;
    private int x, y, anchorX, anchorY, endX, endY;
    private boolean held, release, busy;
    private StrokeDescription tail;
    private LanServer dragServer;
    private long dragGeneration;
    private long lastRepeat;
    private volatile String feedback = "";
    private int feedbackId;
    String startError = "";

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        windows = getSystemService(WindowManager.class);
        instance = this;
        updateGeometry();
        main.post(watch);
    }

    String address() { return server == null ? "" : server.url; }
    String code() { return server == null ? "" : server.pairingCode(); }
    boolean running() { return server != null; }
    boolean connected() { return server != null && server.connected(); }

    void startControl() {
        if (server != null) return;
        startError = "";
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        Network best = connectivity.getActiveNetwork();
        LinkAddress local = localAddress(connectivity, best);
        if (local == null) {
            for (Network candidate : connectivity.getAllNetworks()) {
                local = localAddress(connectivity, candidate);
                if (local == null) continue;
                best = candidate;
                break;
            }
        }
        if (local == null) {
            startError = "请先将投影连接到家庭 Wi-Fi 或有线局域网";
            return;
        }
        try {
            byte[][] page = {asset("index.html"), asset("app.js"), asset("style.css")};
            SharedPreferences pairing = getSharedPreferences("pairing", MODE_PRIVATE);
            server = new LanServer((Inet4Address) local.getAddress(), local.getPrefixLength(),
                    8765, page, this, pairing.getString("trust", ""),
                    digest -> pairing.edit().putString("trust", digest).commit());
            network = best;
            address = local;
            feedback = "";
            centerCursor();
            server.start();
        } catch (IOException error) {
            startError = "无法开启控制。请检查网络，或稍后重试。";
            android.util.Log.w("ProjectionPad", "Cannot start LAN control", error);
        }
    }

    private LinkAddress localAddress(ConnectivityManager connectivity, Network candidate) {
        if (candidate == null) return null;
        NetworkCapabilities caps = connectivity.getNetworkCapabilities(candidate);
        if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return null;
        LinkProperties links = connectivity.getLinkProperties(candidate);
        if (links == null) return null;
        for (LinkAddress link : links.getLinkAddresses()) {
            if (link.getAddress() instanceof Inet4Address && link.getAddress().isSiteLocalAddress()) {
                return link;
            }
        }
        return null;
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int read; (read = in.read(buffer)) != -1; ) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }

    void rePair() {
        if (server == null) return;
        if (!server.rotate()) {
            startError = "无法清除已记住的手机，请重试";
            return;
        }
        startError = "";
        endInput();
        hideCursor();
        centerCursor();
        feedback = "";
    }

    void stopControl() {
        LanServer closing = server;
        server = null;
        if (closing != null) closing.stop();
        endInput();
        hideCursor();
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (server != null) {
                LinkAddress current = localAddress(getSystemService(ConnectivityManager.class), network);
                if (!address.equals(current)) {
                    stopControl();
                    startError = "网络地址已变化，请重新开启控制";
                } else if (server.connected()) {
                    ensureCursor();
                } else {
                    endInput();
                    hideCursor();
                }
            }
            main.postDelayed(this, 350);
        }
    };

    @Override public String feedback() { return feedback; }

    private void report(String message) {
        feedback = (++feedbackId) + "\n" + message;
    }

    @Override public boolean enqueue(LanServer source, long generation, String commands) {
        if (pending.incrementAndGet() > 12) {
            pending.decrementAndGet();
            return false;
        }
        boolean posted = main.post(() -> {
            pending.decrementAndGet();
            if (server != source || !source.active(generation)) return;
            updateGeometry();
            ensureCursor();
            if (dragServer != null && !dragServer.active(dragGeneration)) endInput();
            if (keyboardGeneration != generation) keyboard.close();
            for (String line : commands.split("\n")) command(source, generation, line);
            pump();
        });
        if (!posted) pending.decrementAndGet();
        return posted;
    }

    private void command(LanServer source, long generation, String command) {
        String[] parts = command.split(" ");
        switch (parts[0]) {
            case "m":
                x = clamp(x + Integer.parseInt(parts[1]), width);
                y = clamp(y + Integer.parseInt(parts[2]), height);
                cursorChanged();
                break;
            case "down":
                if (held || release) break;
                held = true;
                dragServer = source;
                dragGeneration = generation;
                endX = anchorX = x;
                endY = anchorY = y;
                actions.clear();
                cursorChanged();
                pump();
                break;
            case "up":
                if (held && !release) {
                    anchorX = x;
                    anchorY = y;
                    release = true;
                    cursorChanged();
                    pump();
                }
                break;
            case "s":
                if (held || actions.size() >= 8) break;
                Action scroll = actions.peekLast();
                if (scroll == null || !scroll.type.equals("s")) {
                    scroll = new Action(source, generation, "s", x, y);
                    actions.add(scroll);
                }
                scroll.dx += Integer.parseInt(parts[1]);
                scroll.dy += Integer.parseInt(parts[2]);
                break;
            default:
                if (!held && actions.size() < 8) {
                    actions.add(new Action(source, generation, command, x, y));
                }
        }
    }

    private static int clamp(int coordinate, int size) {
        return Math.max(0, Math.min(size - 1, coordinate));
    }

    private void updateGeometry() {
        Point point = new Point();
        windows.getDefaultDisplay().getRealSize(point);
        int newRotation = windows.getDefaultDisplay().getRotation();
        if (point.x == width && point.y == height && newRotation == rotation) return;
        if (width > 0 && height > 0) {
            endInput();
            x = clamp(Math.round((float) x * point.x / width), point.x);
            y = clamp(Math.round((float) y * point.y / height), point.y);
        } else {
            x = point.x / 2;
            y = point.y / 2;
        }
        width = point.x;
        height = point.y;
        rotation = newRotation;
        cursorChanged();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (windows != null) updateGeometry();
    }

    private void endInput() {
        actions.clear();
        keyboard.close();
        keyboardGeneration = -1;
        if (held) {
            release = true;
            anchorX = endX;
            anchorY = endY;
            pump();
        }
    }

    private void pump() {
        if (busy) return;
        if (held) {
            if (dragServer == null || !dragServer.active(dragGeneration)) {
                release = true;
                anchorX = endX;
                anchorY = endY;
            }
            int toX = release ? anchorX : x;
            int toY = release ? anchorY : y;
            boolean continuation = !release;
            if (tail == null && release) {
                resetDrag();
                pump();
                return;
            }
            // Android 9 rejects a continued stroke that produces neither MOVE nor UP.
            // Keep the existing stroke open while the controller is stationary.
            if (tail != null && continuation && toX == endX && toY == endY) return;
            StrokeDescription stroke = tail == null
                    ? new StrokeDescription(path(endX, endY, endX, endY), 0, 40, true)
                    : tail.continueStroke(path(endX, endY, toX, toY), 0,
                            continuation ? 45 : 32, continuation);
            if (tail != null) {
                endX = toX;
                endY = toY;
            }
            tail = stroke;
            dispatch(new GestureDescription.Builder().addStroke(stroke).build(), continuation);
            return;
        }
        while (!actions.isEmpty()) {
            Action action = actions.remove();
            if (server != action.source || !action.source.active(action.generation)) continue;
            if (perform(action)) return;
        }
    }

    private void resetDrag() {
        tail = null;
        held = false;
        release = false;
        dragServer = null;
        cursorChanged();
    }

    private void dispatch(GestureDescription gesture, boolean keepHeld) {
        busy = true;
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription completed) {
                finishGesture(true, keepHeld);
            }
            @Override public void onCancelled(GestureDescription cancelled) {
                finishGesture(false, keepHeld);
            }
        }, main);
        if (!accepted) finishGesture(false, keepHeld);
    }

    private void finishGesture(boolean succeeded, boolean keepHeld) {
        busy = false;
        if (tail != null && (!keepHeld || !succeeded)) resetDrag();
        if (!succeeded) report("投影取消了手势，请重新操作");
        main.post(this::pump);
    }

    private boolean perform(Action action) {
        if (action.type.startsWith("text")) {
            useKeyboard(action);
            return false;
        }
        GestureDescription.Builder builder = new GestureDescription.Builder();
        switch (action.type) {
            case "tap":
            case "double":
                builder.addStroke(tap(action.x, action.y, 0, 52));
                if (action.type.equals("double")) builder.addStroke(tap(action.x, action.y, 126, 52));
                break;
            case "long":
                builder.addStroke(tap(action.x, action.y, 0, ViewConfiguration.getLongPressTimeout() + 180));
                break;
            case "s":
                boolean horizontal = Math.abs(action.dx) > Math.abs(action.dy);
                int delta = horizontal ? action.dx : action.dy;
                if (delta == 0) return false;
                int extent = (horizontal ? width : height);
                int length = Math.min(extent / 2, Math.max(24, Math.abs(delta) * 3));
                int requested = horizontal ? action.x : action.y;
                int margin = Math.max(1, extent / 35);
                int from = delta > 0
                        ? Math.max(margin + length, Math.min(extent - 1 - margin, requested))
                        : Math.min(extent - 1 - margin - length, Math.max(margin, requested));
                int to = from - Integer.signum(delta) * length;
                Path swipe = horizontal ? path(from, action.y, to, action.y)
                        : path(action.x, from, action.x, to);
                builder.addStroke(new StrokeDescription(swipe, 0, 160));
                break;
            default:
                navigate(action.type);
                return busy;
        }
        dispatch(builder.build(), false);
        return true;
    }

    private void useKeyboard(Action action) {
        if (action.type.equals("text-end")) {
            keyboard.close();
            keyboardGeneration = -1;
            return;
        }
        AccessibilityNodeInfo node = findEditableFocus();
        try {
            String message;
            if (action.type.equals("text-start")) {
                keyboardGeneration = action.generation;
                message = keyboard.begin(node);
            } else {
                message = keyboard.update(node, action.type.substring(5));
            }
            if (message != null) report("keyboard:" + message);
        } finally {
            if (node != null) node.recycle();
        }
    }

    private AccessibilityNodeInfo findEditableFocus() {
        // Query application windows explicitly when the TV keyboard is on top of a WebView.
        AccessibilityNodeInfo best = null;
        int topLayer = -1;
        for (AccessibilityWindowInfo window : getWindows()) {
            try {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                        || !(window.isActive() || window.isFocused())
                        || window.getLayer() <= topLayer) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                AccessibilityNodeInfo focused;
                try {
                    focused = editableIn(root);
                } finally {
                    root.recycle();
                }
                if (TextInput.canEdit(focused)) {
                    focused.refresh();
                    if (best != null) best.recycle();
                    best = focused;
                    topLayer = window.getLayer();
                } else if (focused != null) {
                    focused.recycle();
                }
            } finally {
                window.recycle();
            }
        }
        return best;
    }

    private AccessibilityNodeInfo editableIn(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo direct = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (TextInput.canEdit(direct)) return direct;
        if (direct != null) direct.recycle();

        ArrayDeque<AccessibilityNodeInfo> nodes = new ArrayDeque<>();
        nodes.add(AccessibilityNodeInfo.obtain(root));
        AccessibilityNodeInfo result = null;
        for (int inspected = 0; !nodes.isEmpty() && inspected < 300; inspected++) {
            AccessibilityNodeInfo node = nodes.removeFirst();
            if (node.isFocused() && TextInput.canEdit(node)) {
                result = node;
                break;
            }
            for (int childIndex = 0; childIndex < node.getChildCount() && nodes.size() < 300; childIndex++) {
                AccessibilityNodeInfo child = node.getChild(childIndex);
                if (child != null) nodes.addLast(child);
            }
            node.recycle();
        }
        while (!nodes.isEmpty()) nodes.removeFirst().recycle();
        return result;
    }

    private void navigate(String key) {
        boolean ok;
        switch (key) {
            case "home": goHome(); return;
            case "back": ok = performGlobalAction(GLOBAL_ACTION_BACK); break;
            default:
                int global;
                int direction;
                switch (key) {
                    case "left": global = GLOBAL_ACTION_DPAD_LEFT; direction = View.FOCUS_LEFT; break;
                    case "right": global = GLOBAL_ACTION_DPAD_RIGHT; direction = View.FOCUS_RIGHT; break;
                    case "above": global = GLOBAL_ACTION_DPAD_UP; direction = View.FOCUS_UP; break;
                    case "below": global = GLOBAL_ACTION_DPAD_DOWN; direction = View.FOCUS_DOWN; break;
                    default: global = GLOBAL_ACTION_DPAD_CENTER; direction = 0;
                }
                ok = (Build.VERSION.SDK_INT >= 33 && performGlobalAction(global))
                        || focus(direction);
        }
        if (!ok) report("当前页面没有可操作的焦点，请用触控板点击");
    }

    private void goHome() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(home);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            report("投影未能打开系统主页");
        }
    }

    private boolean focus(int direction) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo current = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (current == null) current = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        try {
            if (direction == 0) return confirm(current);
            if (current != null) {
                AccessibilityNodeInfo next = current.focusSearch(direction);
                if (next != null) {
                    try {
                        if (next.isVisibleToUser() && next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                            return true;
                        }
                    } finally { next.recycle(); }
                }
            }
            Rect bounds = new Rect(x, y, x, y);
            if (current != null) current.getBoundsInScreen(bounds);
            return nearest(root, current, bounds, direction);
        } finally {
            if (current != null) current.recycle();
            root.recycle();
        }
    }

    private boolean confirm(AccessibilityNodeInfo node) {
        if (node == null) {
            dispatch(new GestureDescription.Builder().addStroke(tap(x, y, 0, 52)).build(), false);
            return true;
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!bounds.intersect(0, 0, width, height)) return false;
        dispatch(new GestureDescription.Builder().addStroke(tap(bounds.centerX(), bounds.centerY(), 0, 52)).build(), false);
        return true;
    }

    private boolean nearest(AccessibilityNodeInfo root, AccessibilityNodeInfo focused, Rect origin,
            int direction) {
        ArrayDeque<AccessibilityNodeInfo> remaining = new ArrayDeque<>();
        remaining.add(AccessibilityNodeInfo.obtain(root));
        AccessibilityNodeInfo best = null;
        double score = Double.MAX_VALUE;
        int inspected = 0;
        while (!remaining.isEmpty() && inspected++ < 220) {
            AccessibilityNodeInfo node = remaining.remove();
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (node.isEnabled() && node.isVisibleToUser() && (node.isFocusable() || node.isClickable())
                    && !node.equals(focused) && bounds.intersect(0, 0, width, height)) {
                int dx = bounds.centerX() - origin.centerX(), dy = bounds.centerY() - origin.centerY();
                boolean horizontal = direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT;
                int axis = horizontal ? dx : dy;
                if (direction == View.FOCUS_LEFT || direction == View.FOCUS_UP) axis = -axis;
                double candidate = axis * (double) axis + 4.0 * (horizontal ? dy * (double) dy : dx * (double) dx);
                if ((axis > 0 || focused == null) && candidate < score) {
                    if (best != null) best.recycle();
                    best = AccessibilityNodeInfo.obtain(node);
                    score = candidate;
                }
            }
            for (int i = 0; i < node.getChildCount() && remaining.size() < 220; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) remaining.add(child);
            }
            node.recycle();
        }
        while (!remaining.isEmpty()) remaining.remove().recycle();
        if (best == null) return false;
        try {
            return best.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    || best.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
        } finally { best.recycle(); }
    }

    private static Path path(int x1, int y1, int x2, int y2) {
        Path path = new Path();
        path.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) path.lineTo(x2, y2);
        return path;
    }

    private static StrokeDescription tap(int x, int y, int delay, int duration) {
        return new StrokeDescription(path(x, y, x, y), delay, duration);
    }

    private void ensureCursor() {
        if (cursor != null || SystemClock.uptimeMillis() - lastRepeat < 1000) return;
        Cursor view = new Cursor(this);
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        try {
            windows.addView(view, params);
            cursor = view;
        } catch (RuntimeException error) {
            lastRepeat = SystemClock.uptimeMillis();
            report("投影系统拒绝显示指针");
        }
    }

    private void hideCursor() {
        if (cursor == null) return;
        windows.removeViewImmediate(cursor);
        cursor = null;
    }

    private void cursorChanged() {
        if (cursor != null) cursor.invalidate();
    }

    private void centerCursor() {
        updateGeometry();
        x = width / 2;
        y = height / 2;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { endInput(); }
    @Override public void onDestroy() {
        if (instance == this) instance = null;
        main.removeCallbacks(watch);
        stopControl();
        super.onDestroy();
    }

    private static final class Action {
        final LanServer source;
        final long generation;
        final String type;
        final int x, y;
        int dx, dy;

        Action(LanServer source, long generation, String type, int x, int y) {
            this.source = source;
            this.generation = generation;
            this.type = type;
            this.x = x;
            this.y = y;
        }
    }

    private final class Cursor extends View {
        private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final int[] screen = new int[2];
        private final float scale;

        Cursor(Context context) {
            super(context);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            scale = Math.max(1, getResources().getDisplayMetrics().density);
            arrow.moveTo(0, 0);
            arrow.lineTo(2, 21);
            arrow.lineTo(7, 16);
            arrow.lineTo(11, 24);
            arrow.lineTo(15, 22);
            arrow.lineTo(11, 14);
            arrow.lineTo(18, 13);
            arrow.close();
        }

        @Override protected void onDraw(Canvas canvas) {
            getLocationOnScreen(screen);
            canvas.save();
            canvas.translate(x - screen[0], y - screen[1]);
            canvas.scale(x >= width - 22 * scale ? -scale : scale,
                    y >= height - 26 * scale ? -scale : scale);
            brush.setStyle(Paint.Style.STROKE);
            brush.setStrokeJoin(Paint.Join.ROUND);
            brush.setStrokeWidth(3);
            brush.setColor(Color.rgb(17, 24, 28));
            canvas.drawPath(arrow, brush);
            brush.setStyle(Paint.Style.FILL);
            brush.setColor(held && !release ? 0xff65e0c0 : Color.WHITE);
            canvas.drawPath(arrow, brush);
            canvas.restore();
        }
    }
}
