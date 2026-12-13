package mola.whale.controller;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

public class SelfCheckRunner {
    private static final Object LOCK = new Object();
    private static volatile JSONObject last = new JSONObject();

    public static JSONObject last() { return last; }
    public static JSONObject run(Context context) {
        synchronized (LOCK) {
            long started = System.currentTimeMillis(); JSONArray steps = new JSONArray(); SelfCheckActivity target = null;
            WhaleAccessibilityService service = WhaleAccessibilityService.instance;
            try {
                context.startActivity(new Intent(context, SelfCheckActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                long deadline = started + 5000;
                while (SelfCheckActivity.instance == null && System.currentTimeMillis() < deadline) Thread.sleep(100);
                target = SelfCheckActivity.instance;
                if (target == null) { steps.put(step("device", "failed", "TARGET_ACTIVITY_UNAVAILABLE")); return finish(steps, started); }
                steps.put(step("device", "passed", null));
                if (service == null) { steps.put(step("channel", "failed", "ACCESSIBILITY_DISABLED")); return finish(steps, started); }
                steps.put(step("channel", "passed", null));
                AccessibilityNodeInfo title = find("SELF_CHECK_TARGET", false, false);
                steps.put(step("tree", title != null ? "passed" : "failed", title == null ? "TARGET_NOT_FOUND" : null)); if (title != null) title.recycle();
                AccessibilityNodeInfo button = find("SELF_CHECK_TAP", false, false);
                boolean tapped = button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK); if (button != null) button.recycle(); Thread.sleep(150);
                steps.put(step("tap", tapped && target.taps() == 1 ? "passed" : "failed", tapped ? "READBACK_MISMATCH" : "CLICK_REJECTED"));
                AccessibilityNodeInfo input = find(null, true, false); String expected = "自检输入✓"; boolean typed = input != null;
                if (input != null) { Bundle arguments = new Bundle(); arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expected); typed = input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments); input.recycle(); }
                Thread.sleep(150); steps.put(step("unicode_input", typed && expected.equals(target.entered()) ? "passed" : "failed", typed ? "READBACK_MISMATCH" : "EDITABLE_NOT_FOUND"));
                AccessibilityNodeInfo scroll = find(null, false, true); boolean scrolled = scroll != null && scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); if (scroll != null) scroll.recycle(); Thread.sleep(250);
                steps.put(step("scroll", scrolled && target.scrolled() ? "passed" : "failed", scrolled ? "READBACK_MISMATCH" : "SCROLL_REJECTED"));
                byte[] image = service.screenshot(); steps.put(step("capture", image != null && image.length > 1000 ? "passed" : "failed", null));
                JSONObject ocr = LocalOcr.recognize(image); boolean recognized = ocr.toString().contains("SELF_CHECK");
                steps.put(step("ocr", recognized ? "passed" : "failed", recognized ? null : "EXPECTED_TEXT_NOT_RECOGNIZED"));
            } catch (Exception error) { steps.put(step("runtime", "unknown", error.getClass().getSimpleName())); }
            finally {
                SelfCheckActivity current = target;
                if (current != null) new Handler(Looper.getMainLooper()).post(current::finish);
                steps.put(step("cleanup", "passed", null));
            }
            return finish(steps, started);
        }
    }

    private static AccessibilityNodeInfo find(String text, boolean editable, boolean scrollable) {
        WhaleAccessibilityService service = WhaleAccessibilityService.instance; if (service == null) return null;
        AccessibilityNodeInfo root = service.getRootInActiveWindow(); if (root == null) return null;
        AccessibilityNodeInfo result = findNode(root, text, editable, scrollable); root.recycle(); return result;
    }
    private static AccessibilityNodeInfo findNode(AccessibilityNodeInfo node, String text, boolean editable, boolean scrollable) {
        boolean match = text != null && text.equals(node.getText() == null ? null : node.getText().toString()) || editable && node.isEditable() || scrollable && node.isScrollable();
        if (match) return AccessibilityNodeInfo.obtain(node);
        for (int i = 0; i < node.getChildCount(); i++) { AccessibilityNodeInfo child = node.getChild(i); if (child == null) continue; AccessibilityNodeInfo found = findNode(child, text, editable, scrollable); child.recycle(); if (found != null) return found; }
        return null;
    }
    private static JSONObject step(String name, String state, String reason) { try { return new JSONObject().put("name", name).put("state", state).put("reason", reason == null ? JSONObject.NULL : reason); } catch (Exception impossible) { throw new AssertionError(impossible); } }
    private static JSONObject finish(JSONArray steps, long started) {
        try {
            boolean passed = true; for (int i = 0; i < steps.length(); i++) if (!steps.getJSONObject(i).getString("state").equals("passed")) passed = false;
            last = new JSONObject().put("ok", passed).put("coverage", passed ? "self-target" : "partial").put("steps", steps).put("startedAt", started).put("durationMs", System.currentTimeMillis() - started).put("finishedAt", System.currentTimeMillis()); return last;
        } catch (Exception impossible) { throw new AssertionError(impossible); }
    }
}
