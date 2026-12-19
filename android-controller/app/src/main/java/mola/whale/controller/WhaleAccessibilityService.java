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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class WhaleAccessibilityService extends AccessibilityService {
    static volatile WhaleAccessibilityService instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicInteger captureSequence = new AtomicInteger();
    private final Map<Integer, AccessibilityNodeInfo> targets = new HashMap<>();
    private final Set<String> consumedVisuals = new HashSet<>();
    private volatile long captureTime;
    private volatile byte[] jpeg;
    private int screenSequence, imageWidth, imageHeight;
    private String screenId = "", capturedScreenId = "";

    @Override public void onServiceConnected() {
        instance = this;
        AccessibilityServiceInfo info = getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        setServiceInfo(info);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
    @Override public void onDestroy() { clearTargets(); instance = null; super.onDestroy(); }

    private Rect displayBounds() {
        Point size = new Point();
        getSystemService(WindowManager.class).getDefaultDisplay().getRealSize(size);
        return new Rect(0, 0, size.x, size.y);
    }

    public synchronized JSONObject screen(boolean includeTree) throws JSONException {
        clearTargets();
        screenId = "s" + (++screenSequence);
        JSONObject result = new JSONObject();
        result.put("id", screenId).put("screen", screenId).put("service", true).put("canControl", true).put("canCapture", true).put("captureMode", "accessibility");
        result.put("captureSeq", captureSequence.get()).put("capturedAt", captureTime).put("capturedScreenId", capturedScreenId);
        result.put("imageWidth", imageWidth).put("imageHeight", imageHeight);
        Rect bounds = displayBounds();
        JSONObject display = new JSONObject().put("width", bounds.width()).put("height", bounds.height()).put("rotation", getSystemService(WindowManager.class).getDefaultDisplay().getRotation());
        result.put("display", display);
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            String pkg = String.valueOf(root.getPackageName());
            result.put("package", pkg).put("foreground", new JSONObject().put("package", pkg));
            AtomicInteger ids = new AtomicInteger(), budget = new AtomicInteger(700);
            JSONObject tree = node(root, 0, 0, budget, ids);
            if (includeTree) result.put("tree", tree);
            result.put("elementCount", ids.get()).put("truncated", budget.get() <= 0).put("poorTree", ids.get() < 5);
            root.recycle();
        }
        return result;
    }

    public synchronized JSONObject currentStatus() throws JSONException {
        JSONObject result = new JSONObject().put("id", screenId).put("screen", screenId).put("service", true).put("canControl", true).put("canCapture", true)
                .put("captureSeq", captureSequence.get()).put("capturedAt", captureTime).put("capturedScreenId", capturedScreenId)
                .put("imageWidth", imageWidth).put("imageHeight", imageHeight).put("display", new JSONObject().put("width", displayBounds().width()).put("height", displayBounds().height()));
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) { String pkg = String.valueOf(root.getPackageName()); result.put("package", pkg).put("foreground", new JSONObject().put("package", pkg)); root.recycle(); }
        return result;
    }

    private JSONObject node(AccessibilityNodeInfo item, int depth, int parentId, AtomicInteger budget, AtomicInteger ids) throws JSONException {
        JSONObject value = new JSONObject();
        if (budget.decrementAndGet() < 0 || depth > 22) return value;
        int id = ids.incrementAndGet();
        value.put("id", id).put("parentId", parentId).put("role", role(item));
        if (item.getClassName() != null) value.put("class", item.getClassName());
        if (item.getViewIdResourceName() != null) value.put("viewId", item.getViewIdResourceName());
        boolean password = item.isPassword();
        if (!password) {
            if (item.getText() != null) value.put("text", redact(clip(item.getText().toString(), 512)));
            if (item.getContentDescription() != null) value.put("description", redact(clip(item.getContentDescription().toString(), 300)));
            if (item.isEditable() && item.getText() != null) value.put("content", redact(clip(item.getText().toString(), 1024)));
            if (item.getHintText() != null) value.put("hint", redact(clip(item.getHintText().toString(), 300)));
        } else value.put("password", true).put("text", "••••");
        value.put("clickable", item.isClickable()).put("editable", item.isEditable()).put("scrollable", item.isScrollable()).put("focused", item.isFocused()).put("visible", item.isVisibleToUser());
        Rect rect = new Rect(); item.getBoundsInScreen(rect);
        value.put("bounds", new JSONArray(new int[]{rect.left, rect.top, rect.right, rect.bottom}));
        targets.put(id, AccessibilityNodeInfo.obtain(item));
        JSONArray children = new JSONArray();
        for (int i = 0; i < item.getChildCount() && budget.get() > 0; i++) {
            AccessibilityNodeInfo child = item.getChild(i);
            if (child != null) { children.put(node(child, depth + 1, id, budget, ids)); child.recycle(); }
        }
        if (children.length() > 0) value.put("children", children);
        return value;
    }

    private String role(AccessibilityNodeInfo item) {
        String name = item.getClassName() == null ? "" : item.getClassName().toString();
        if (item.isEditable()) return "input";
        if (item.isHeading()) return "heading";
        if (name.contains("Tab")) return "tab";
        if (name.contains("Switch")) return "switch";
        if (name.contains("CheckBox")) return "checkbox";
        if (name.contains("RadioButton")) return "radio";
        if (name.contains("SeekBar")) return "slider";
        if (name.contains("Spinner")) return "combobox";
        if (name.contains("Image")) return "image";
        if (item.isScrollable()) return "list";
        if (item.isClickable() || name.contains("Button")) return "button";
        return "text";
    }

    private String clip(String text, int limit) { return text.length() <= limit ? text : text.substring(0, limit); }
    private String redact(String text) {
        return text.replaceAll("(?<!\\d)(\\d{6})\\d{6,11}(\\d{2,4}[Xx]?)(?!\\d)", "$1********$2")
                .replaceAll("(?<!\\d)(\\d{4})[ -]?\\d{4}[ -]?\\d{4}[ -]?(\\d{4})(?!\\d)", "$1 **** **** $2");
    }
    private void clearTargets() { for (AccessibilityNodeInfo item : targets.values()) item.recycle(); targets.clear(); }

    public synchronized void prepareTarget(JSONObject data) throws Exception {
        if (!data.has("id") && !data.has("targetText") && !data.has("textTarget")) return;
        String requestedScreen = data.optString("screen", screenId);
        if (!requestedScreen.equals(screenId)) throw new IllegalArgumentException("STALE_SCREEN");
        AccessibilityNodeInfo found = null;
        if (data.has("id")) found = targets.get(data.getInt("id"));
        else {
            String text = data.has("targetText") ? data.getString("targetText") : data.getString("textTarget");
            for (AccessibilityNodeInfo item : targets.values()) {
                boolean match = text.equals(item.getText() == null ? null : item.getText().toString()) || text.equals(item.getContentDescription() == null ? null : item.getContentDescription().toString());
                if (match) { if (found != null) throw new IllegalArgumentException("TARGET_AMBIGUOUS"); found = item; }
            }
        }
        if (found == null) throw new IllegalArgumentException("TARGET_NOT_FOUND");
        data.put("_target", identity(found));
    }

    private JSONObject identity(AccessibilityNodeInfo item) throws JSONException {
        JSONObject value = new JSONObject().put("viewId", item.getViewIdResourceName()).put("text", item.getText() == null ? JSONObject.NULL : item.getText().toString())
                .put("description", item.getContentDescription() == null ? JSONObject.NULL : item.getContentDescription().toString()).put("role", role(item));
        return value;
    }

    private AccessibilityNodeInfo freshTarget(JSONObject identity) throws Exception {
        List<AccessibilityNodeInfo> matches = new ArrayList<>();
        for (AccessibilityNodeInfo item : targets.values()) {
            String viewId = identity.optString("viewId", "");
            boolean match;
            if (!viewId.isEmpty() && !viewId.equals("null")) match = viewId.equals(item.getViewIdResourceName());
            else {
                String text = identity.optString("text", ""), desc = identity.optString("description", "");
                match = (text.isEmpty() || text.equals("null") || text.equals(item.getText() == null ? null : item.getText().toString()))
                        && (desc.isEmpty() || desc.equals("null") || desc.equals(item.getContentDescription() == null ? null : item.getContentDescription().toString()))
                        && identity.optString("role").equals(role(item));
            }
            if (match) matches.add(item);
        }
        if (matches.isEmpty()) throw new IllegalArgumentException("TARGET_NOT_FOUND");
        if (matches.size() > 1) throw new IllegalArgumentException("TARGET_AMBIGUOUS");
        return matches.get(0);
    }

    public synchronized boolean nodeAction(String kind, JSONObject data) throws Exception {
        screen(false);
        AccessibilityNodeInfo target = null;
        if (data.has("_target")) target = freshTarget(data.getJSONObject("_target"));
        else if (kind.equals("text") || kind.equals("type")) {
            AccessibilityNodeInfo root = getRootInActiveWindow(); if (root == null) return false;
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus != null) { targets.put(-1, AccessibilityNodeInfo.obtain(focus)); focus.recycle(); }
            root.recycle(); target = targets.get(-1);
        } else target = firstScrollable();
        if (target == null) throw new IllegalArgumentException(kind.equals("scroll") ? "SCROLL_TARGET_MISSING" : "TEXT_TARGET_MISSING");
        if (kind.equals("scroll")) {
            int action;
            switch (data.getString("direction")) {
                case "up": action = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD; break;
                case "down": action = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD; break;
                case "left": action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.getId(); break;
                case "right": action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.getId(); break;
                default: throw new IllegalArgumentException("BAD_DIRECTION");
            }
            return target.performAction(action);
        }
        if (kind.equals("tap")) {
            boolean clicked = target.performAction(data.optBoolean("long") ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK);
            if (clicked) return true;
            Rect bounds = new Rect(); target.getBoundsInScreen(bounds); if (bounds.isEmpty()) return false;
            Rect display = displayBounds();
            JSONObject point = new JSONObject().put("x", (bounds.centerX() + .5) / display.width()).put("y", (bounds.centerY() + .5) / display.height());
            return gesture(data.optBoolean("long") ? "long" : "tap", point);
        }
        if (target.isPassword()) throw new IllegalArgumentException("SECRET_FIELD_HANDOFF_REQUIRED");
        String text = data.getString("text");
        Bundle arguments = new Bundle();
        String existing = target.getText() == null ? "" : target.getText().toString();
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, data.optBoolean("replace", true) ? text : existing + text);
        boolean applied = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments);
        if (applied && data.optBoolean("submit") && !target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()))
            throw new IllegalStateException("TEXT_APPLIED_SUBMIT_UNSUPPORTED_DO_NOT_RETRY_INPUT");
        return applied;
    }

    public synchronized JSONObject collect(JSONObject data) throws Exception {
        int maxPages = data.optInt("maxPages", 10); if (maxPages < 1 || maxPages > 30) throw new IllegalArgumentException("BAD_MAX_PAGES");
        String until = data.optString("until", "");
        LinkedHashSet<String> items = new LinkedHashSet<>();
        int pages = 0; String stop = "end";
        while (pages < maxPages) {
            screen(false); pages++;
            for (AccessibilityNodeInfo item : targets.values()) {
                if (item.getText() != null && !item.isPassword()) items.add(redact(clip(item.getText().toString(), 512)));
            }
            JSONArray joined = new JSONArray(items);
            if (!until.isEmpty() && joined.toString().contains(until)) { stop = "until"; break; }
            AccessibilityNodeInfo list = data.has("_target") ? freshTarget(data.getJSONObject("_target")) : firstScrollable();
            if (list == null || !list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
            Thread.sleep(350);
        }
        if (pages == maxPages) stop = "page_limit";
        return new JSONObject().put("items", new JSONArray(items)).put("pages", pages).put("stopReason", stop);
    }

    private AccessibilityNodeInfo firstScrollable() { for (AccessibilityNodeInfo item : targets.values()) if (item.isScrollable()) return item; return null; }

    public synchronized void prepareVisual(JSONObject data) throws Exception {
        String observation = data.getString("observation");
        if (!observation.equals(capturedScreenId) || consumedVisuals.contains(observation) || System.currentTimeMillis() - captureTime > 90000 || imageWidth <= 0 || imageHeight <= 0) throw new IllegalArgumentException("STALE_OR_USED_OBSERVATION");
        int x = data.getInt("x"), y = data.getInt("y");
        if (x < 0 || y < 0 || x >= imageWidth || y >= imageHeight) throw new IllegalArgumentException("VISUAL_COORDINATE_OUT_OF_RANGE");
        data.put("x", (x + .5) / imageWidth).put("y", (y + .5) / imageHeight);
        String gesture = data.optString("action", "tap");
        if (gesture.equals("swipe")) {
            int x2 = data.getInt("x2"), y2 = data.getInt("y2");
            if (x2 < 0 || y2 < 0 || x2 >= imageWidth || y2 >= imageHeight) throw new IllegalArgumentException("VISUAL_COORDINATE_OUT_OF_RANGE");
            data.put("x2", (x2 + .5) / imageWidth).put("y2", (y2 + .5) / imageHeight).put("durationMs", data.optLong("durationMs", 400));
        } else if (gesture.equals("long")) data.put("durationMs", 800L);
        consumedVisuals.add(observation);
    }

    public boolean gesture(String type, JSONObject data) throws Exception {
        Rect bounds = displayBounds(); Path path = new Path();
        path.moveTo((float)(data.getDouble("x") * bounds.width()), (float)(data.getDouble("y") * bounds.height()));
        long duration = data.optLong("durationMs", type.equals("long") ? 800 : 100);
        if (type.equals("swipe")) path.lineTo((float)(data.getDouble("x2") * bounds.width()), (float)(data.getDouble("y2") * bounds.height()));
        GestureDescription gesture = new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build();
        CountDownLatch latch = new CountDownLatch(1); AtomicReference<Boolean> accepted = new AtomicReference<>(false);
        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription value) { accepted.set(true); latch.countDown(); }
            @Override public void onCancelled(GestureDescription value) { latch.countDown(); }
        }, handler);
        if (!dispatched) throw new IllegalStateException("GESTURE_REJECTED");
        if (!latch.await(Math.max(4000, duration + 2500), TimeUnit.MILLISECONDS)) throw new IllegalStateException("ACTION_TIMEOUT");
        return accepted.get();
    }

    public synchronized byte[] ocrImage() throws Exception {
        if (jpeg != null && capturedScreenId.equals(screenId) && System.currentTimeMillis() - captureTime < 2000) return jpeg;
        return screenshot();
    }

    public synchronized byte[] screenshot() throws Exception {
        CountDownLatch latch = new CountDownLatch(1); AtomicReference<Exception> failure = new AtomicReference<>();
        takeScreenshot(Display.DEFAULT_DISPLAY, command -> handler.post(command), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult screenshot) {
                Bitmap hardware = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(), screenshot.getColorSpace());
                if (hardware == null) { failure.set(new IllegalStateException("CAPTURE_EMPTY")); latch.countDown(); return; }
                Bitmap bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false); hardware.recycle(); screenshot.getHardwareBuffer().close();
                if (bitmap == null) { failure.set(new IllegalStateException("CAPTURE_EMPTY")); latch.countDown(); return; }
                float scale = Math.min(1f, 1280f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
                if (scale < 1f) bitmap = Bitmap.createScaledBitmap(bitmap, Math.round(bitmap.getWidth() * scale), Math.round(bitmap.getHeight() * scale), true);
                ByteArrayOutputStream output = new ByteArrayOutputStream(); bitmap.compress(Bitmap.CompressFormat.JPEG, 82, output);
                imageWidth = bitmap.getWidth(); imageHeight = bitmap.getHeight(); bitmap.recycle();
                byte[] bytes = output.toByteArray();
                if (bytes.length > 2 * 1024 * 1024) failure.set(new IllegalStateException("CAPTURE_TOO_LARGE"));
                else { jpeg = bytes; captureTime = System.currentTimeMillis(); capturedScreenId = screenId; captureSequence.incrementAndGet(); }
                latch.countDown();
            }
            @Override public void onFailure(int code) {
                String reason = code == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ? "SECURE_WINDOW" : code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ? "CAPTURE_THROTTLED" : code == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ? "CAPTURE_PERMISSION_REQUIRED" : "CAPTURE_FAILED_" + code;
                failure.set(new IllegalStateException(reason)); latch.countDown();
            }
        });
        if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("CAPTURE_TIMEOUT");
        if (failure.get() != null) throw failure.get();
        return jpeg;
    }
}
