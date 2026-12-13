package mola.whale.controller;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class WhaleAccessibilityService extends AccessibilityService {
    static volatile WhaleAccessibilityService instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicInteger captureSequence = new AtomicInteger();
    private volatile long captureTime;
    private volatile byte[] jpeg;

    @Override
    public void onServiceConnected() {
        instance = this;
        AccessibilityServiceInfo info = getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        setServiceInfo(info);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    private Rect displayBounds() {
        Point size = new Point();
        getSystemService(WindowManager.class).getDefaultDisplay().getRealSize(size);
        return new Rect(0, 0, size.x, size.y);
    }

    JSONObject screen(boolean includeTree) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("service", true);
        result.put("canControl", true);
        result.put("canCapture", true);
        result.put("captureMode", "accessibility");
        result.put("captureSeq", captureSequence.get());
        result.put("capturedAt", captureTime);
        Rect bounds = displayBounds();
        JSONObject display = new JSONObject();
        display.put("width", bounds.width());
        display.put("height", bounds.height());
        display.put("rotation", getSystemService(WindowManager.class).getDefaultDisplay().getRotation());
        result.put("display", display);
        AccessibilityNodeInfo root = getRootInActiveWindow();
        JSONObject foreground = new JSONObject();
        if (root != null) {
            foreground.put("package", String.valueOf(root.getPackageName()));
            result.put("package", String.valueOf(root.getPackageName()));
            if (includeTree) {
                AtomicInteger budget = new AtomicInteger(600);
                result.put("tree", node(root, 0, budget));
                result.put("truncated", budget.get() <= 0);
            }
            root.recycle();
        }
        result.put("foreground", foreground);
        return result;
    }

    private JSONObject node(AccessibilityNodeInfo item, int depth, AtomicInteger budget) throws JSONException {
        JSONObject value = new JSONObject();
        if (budget.decrementAndGet() < 0 || depth > 18) return value;
        if (item.getClassName() != null) value.put("class", item.getClassName());
        if (item.getViewIdResourceName() != null) value.put("id", item.getViewIdResourceName());
        if (!item.isPassword()) {
            if (item.getText() != null) value.put("text", clip(item.getText().toString()));
            if (item.getContentDescription() != null) value.put("description", clip(item.getContentDescription().toString()));
        } else {
            value.put("password", true);
        }
        value.put("clickable", item.isClickable());
        value.put("editable", item.isEditable());
        value.put("focused", item.isFocused());
        Rect rect = new Rect();
        item.getBoundsInScreen(rect);
        value.put("bounds", new JSONArray(new int[]{rect.left, rect.top, rect.right, rect.bottom}));
        JSONArray children = new JSONArray();
        for (int i = 0; i < item.getChildCount() && budget.get() > 0; i++) {
            AccessibilityNodeInfo child = item.getChild(i);
            if (child != null) {
                children.put(node(child, depth + 1, budget));
                child.recycle();
            }
        }
        if (children.length() > 0) value.put("children", children);
        return value;
    }

    private String clip(String text) {
        return text.length() <= 512 ? text : text.substring(0, 512);
    }

    boolean input(String text, boolean replace) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (target == null || !target.isEditable()) {
            root.recycle();
            return false;
        }
        Bundle arguments = new Bundle();
        String existing = target.getText() == null ? "" : target.getText().toString();
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, replace ? text : existing + text);
        boolean result = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments);
        target.recycle();
        root.recycle();
        return result;
    }

    boolean gesture(String type, JSONObject data) throws Exception {
        Rect bounds = displayBounds();
        Path path = new Path();
        float x1 = (float) (data.getDouble("x") * bounds.width());
        float y1 = (float) (data.getDouble("y") * bounds.height());
        path.moveTo(x1, y1);
        long duration = 100;
        if (type.equals("swipe")) {
            path.lineTo((float) (data.getDouble("x2") * bounds.width()), (float) (data.getDouble("y2") * bounds.height()));
            duration = data.getLong("durationMs");
        }
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Boolean> accepted = new AtomicReference<>(false);
        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription value) { accepted.set(true); latch.countDown(); }
            @Override public void onCancelled(GestureDescription value) { latch.countDown(); }
        }, handler);
        if (!dispatched) throw new IllegalStateException("GESTURE_REJECTED");
        if (!latch.await(Math.max(4000, duration + 2500), TimeUnit.MILLISECONDS)) throw new IllegalStateException("ACTION_TIMEOUT");
        return accepted.get();
    }

    byte[] screenshot() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Exception> failure = new AtomicReference<>();
        takeScreenshot(Display.DEFAULT_DISPLAY, command -> handler.post(command), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult screenshot) {
                Bitmap hardware = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(), screenshot.getColorSpace());
                if (hardware == null) { failure.set(new IllegalStateException("CAPTURE_EMPTY")); latch.countDown(); return; }
                Bitmap bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false);
                hardware.recycle();
                screenshot.getHardwareBuffer().close();
                if (bitmap == null) { failure.set(new IllegalStateException("CAPTURE_EMPTY")); latch.countDown(); return; }
                float scale = Math.min(1f, 1280f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
                if (scale < 1f) bitmap = Bitmap.createScaledBitmap(bitmap, Math.round(bitmap.getWidth() * scale), Math.round(bitmap.getHeight() * scale), true);
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.JPEG, 78, output);
                bitmap.recycle();
                byte[] bytes = output.toByteArray();
                if (bytes.length > 2 * 1024 * 1024) { failure.set(new IllegalStateException("CAPTURE_TOO_LARGE")); }
                else { jpeg = bytes; captureTime = System.currentTimeMillis(); captureSequence.incrementAndGet(); }
                latch.countDown();
            }
            @Override public void onFailure(int code) { failure.set(new IllegalStateException("CAPTURE_FAILED_" + code)); latch.countDown(); }
        });
        if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("CAPTURE_TIMEOUT");
        if (failure.get() != null) throw failure.get();
        return jpeg;
    }
}
