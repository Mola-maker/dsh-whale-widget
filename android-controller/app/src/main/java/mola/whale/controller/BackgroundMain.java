package mola.whale.controller;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.util.Base64;
import android.view.Display;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class BackgroundMain {
    private Context context;
    private ImageReader reader;
    private VirtualDisplay display;
    private int width, height, density;
    private String targetPackage = "";

    public static void main(String[] args) {
        new BackgroundMain().run();
    }

    private void run() {
        try {
            Class<?> type = Class.forName("android.app.ActivityThread");
            Object thread = type.getDeclaredMethod("systemMain").invoke(null);
            context = (Context) type.getDeclaredMethod("getSystemContext").invoke(thread);
        } catch (Exception error) { reply(new JSONObject(), error); return; }
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = input.readLine()) != null) {
                JSONObject request = new JSONObject(line), response = new JSONObject().put("requestId", request.optString("requestId"));
                try {
                    String op = request.getString("op");
                    if (op.equals("probe")) response.put("ok", true).put("version", 1).put("uid", android.os.Process.myUid());
                    else if (op.equals("create")) response.put("ok", true).put("display", create(request.optInt("width", 720), request.optInt("height", 1600), request.optInt("density", 320)));
                    else if (op.equals("open")) response.put("ok", open(request.getString("package"))).put("package", targetPackage).put("display", displayId());
                    else if (op.equals("capture")) response = capture(response);
                    else if (op.equals("input")) response.put("ok", input(request));
                    else if (op.equals("destroy")) { closeDisplay(); response.put("ok", true); }
                    else if (op.equals("stop")) { response.put("ok", true); reply(response, null); break; }
                    else response.put("ok", false).put("error", "UNKNOWN_OPERATION");
                } catch (Exception error) { response.put("ok", false).put("error", reason(error)); }
                reply(response, null);
            }
        } catch (Exception error) { reply(new JSONObject(), error); }
        finally { closeDisplay(); }
    }

    private int create(int requestedWidth, int requestedHeight, int requestedDensity) {
        closeDisplay(); width = clamp(requestedWidth, 360, 1440); height = clamp(requestedHeight, 640, 2560); density = clamp(requestedDensity, 160, 640);
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        display = manager.createVirtualDisplay("dsh-whale-background", width, height, density, reader.getSurface(), DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
        if (display == null) throw new IllegalStateException("VIRTUAL_DISPLAY_CREATE_FAILED");
        return displayId();
    }
    private int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
    private int displayId() { if (display == null || display.getDisplay() == null) throw new IllegalStateException("BACKGROUND_DISPLAY_NOT_CREATED"); return display.getDisplay().getDisplayId(); }

    private boolean open(String pkg) throws Exception {
        if (display == null) create(720, 1600, 320);
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null || launch.getComponent() == null) throw new IllegalArgumentException("APP_NOT_LAUNCHABLE");
        ComponentName component = launch.getComponent();
        boolean ok = command(new String[]{"/system/bin/am", "start", "--display", String.valueOf(displayId()), "-n", component.flattenToString()}, 10000);
        if (ok) targetPackage = pkg; return ok;
    }

    private boolean input(JSONObject request) throws Exception {
        String action = request.getString("action"); int id = displayId();
        if (action.equals("tap")) return command(new String[]{"/system/bin/input", "-d", String.valueOf(id), "tap", String.valueOf(request.getInt("x")), String.valueOf(request.getInt("y"))}, 5000);
        if (action.equals("long")) return command(new String[]{"/system/bin/input", "-d", String.valueOf(id), "swipe", String.valueOf(request.getInt("x")), String.valueOf(request.getInt("y")), String.valueOf(request.getInt("x")), String.valueOf(request.getInt("y")), "800"}, 7000);
        if (action.equals("swipe")) return command(new String[]{"/system/bin/input", "-d", String.valueOf(id), "swipe", String.valueOf(request.getInt("x")), String.valueOf(request.getInt("y")), String.valueOf(request.getInt("x2")), String.valueOf(request.getInt("y2")), String.valueOf(request.optInt("durationMs", 400))}, 7000);
        if (action.equals("key")) return command(new String[]{"/system/bin/input", "-d", String.valueOf(id), "keyevent", request.getString("key")}, 5000);
        if (action.equals("text")) {
            String text = request.getString("text"); if (text.length() > 8192 || text.contains("\0")) throw new IllegalArgumentException("BAD_TEXT");
            return command(new String[]{"/system/bin/input", "-d", String.valueOf(id), "text", text}, 10000);
        }
        throw new IllegalArgumentException("UNKNOWN_INPUT_ACTION");
    }

    private JSONObject capture(JSONObject response) throws Exception {
        displayId(); Image image = reader.acquireLatestImage(); if (image == null) throw new IllegalStateException("BACKGROUND_FRAME_NOT_READY");
        try {
            Image.Plane plane = image.getPlanes()[0]; ByteBuffer buffer = plane.getBuffer(); buffer.rewind();
            int rowStride = plane.getRowStride(), pixelStride = plane.getPixelStride();
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            if (rowStride == width * pixelStride && pixelStride == 4) bitmap.copyPixelsFromBuffer(buffer);
            else {
                int[] pixels = new int[width * height]; byte[] row = new byte[rowStride];
                for (int y = 0; y < height; y++) {
                    buffer.position(y * rowStride); int length = Math.min(rowStride, buffer.remaining()); buffer.get(row, 0, length);
                    for (int x = 0; x < width; x++) { int offset = x * pixelStride; if (offset + 3 >= length) continue; pixels[y * width + x] = 0xff000000 | (row[offset] & 0xff) << 16 | (row[offset + 1] & 0xff) << 8 | row[offset + 2] & 0xff; }
                }
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream(); bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output); bitmap.recycle();
            byte[] bytes = output.toByteArray(); if (bytes.length > 2 * 1024 * 1024) throw new IllegalStateException("CAPTURE_TOO_LARGE");
            response.put("ok", true).put("display", displayId()).put("width", width).put("height", height).put("package", targetPackage).put("capturedAt", System.currentTimeMillis()).put("jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP));
            return response;
        } finally { image.close(); }
    }

    private boolean command(String[] arguments, long timeout) throws Exception {
        Process process = new ProcessBuilder(arguments).redirectErrorStream(true).start();
        Thread drain = new Thread(() -> { try { byte[] buffer = new byte[4096]; while (process.getInputStream().read(buffer) >= 0) { } } catch (Exception ignored) { } }); drain.start();
        boolean finished = process.waitFor(timeout, TimeUnit.MILLISECONDS); if (!finished) process.destroyForcibly(); return finished && process.exitValue() == 0;
    }
    private void closeDisplay() { if (display != null) try { display.release(); } catch (Exception ignored) { } display = null; if (reader != null) try { reader.close(); } catch (Exception ignored) { } reader = null; }
    private static String reason(Exception error) { String message = String.valueOf(error.getMessage()).replaceAll("[\\r\\n]", " "); return message.isEmpty() || message.equals("null") ? error.getClass().getSimpleName() : message.substring(0, Math.min(180, message.length())); }
    private static void reply(JSONObject response, Exception error) { try { if (error != null) response.put("ok", false).put("error", reason(error)); System.out.println(response.toString()); System.out.flush(); } catch (Exception ignored) { } }
}
