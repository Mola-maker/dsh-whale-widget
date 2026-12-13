package mola.whale.controller;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class LocalServer implements Runnable {
    private static final int PORT = 38742;
    private static final int MAX_BODY = 32768;
    private final Context context;
    private final SharedPreferences preferences;
    private final ExecutorService io = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(8), new ThreadPoolExecutor.AbortPolicy());
    private final ExecutorService actions = Executors.newSingleThreadExecutor();
    private final Map<String, Action> history = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile ServerSocket listener;
    private volatile Action running;

    public LocalServer(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("pairing", Context.MODE_PRIVATE);
        if (!preferences.contains("tokenHash")) rotateToken();
    }

    public String rotateToken() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        StringBuilder token = new StringBuilder();
        for (byte value : random) token.append(String.format("%02x", value));
        preferences.edit().putString("tokenHash", hash(token.toString())).apply();
        return token.toString();
    }

    private static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte item : bytes) result.append(String.format("%02x", item));
            return result.toString();
        } catch (Exception error) { throw new AssertionError(error); }
    }

    private boolean authenticated(String header) {
        if (header == null || !header.startsWith("Bearer ")) return false;
        return MessageDigest.isEqual(hash(header.substring(7)).getBytes(StandardCharsets.US_ASCII),
                preferences.getString("tokenHash", "").getBytes(StandardCharsets.US_ASCII));
    }

    @Override public void run() {
        try {
            listener = new ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1"));
            while (!stopped.get()) {
                Socket socket = listener.accept();
                try { io.execute(() -> serve(socket)); }
                catch (RejectedExecutionException error) { close(socket); }
            }
        } catch (IOException error) {
            if (!stopped.get()) ControllerService.failed();
        } finally { stopped.set(true); }
    }

    private void serve(Socket socket) {
        try (Socket client = socket) {
            client.setSoTimeout(5000);
            if (!(client.getInetAddress() instanceof Inet4Address) || !client.getInetAddress().isLoopbackAddress()) return;
            BufferedInputStream input = new BufferedInputStream(client.getInputStream());
            BufferedOutputStream output = new BufferedOutputStream(client.getOutputStream());
            String requestLine = readLine(input);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length != 3 || !parts[2].equals("HTTP/1.1")) { send(output, 400, error("BAD_REQUEST"), null); return; }
            Map<String, String> headers = new java.util.HashMap<>();
            int headerBytes = requestLine.length();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                headerBytes += line.length() + 2;
                if (headerBytes > 16384) { send(output, 431, error("HEADERS_TOO_LARGE"), null); return; }
                int colon = line.indexOf(':');
                if (colon <= 0) { send(output, 400, error("BAD_HEADER"), null); return; }
                String key = line.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT);
                if (headers.put(key, line.substring(colon + 1).trim()) != null) { send(output, 400, error("DUPLICATE_HEADER"), null); return; }
            }
            String host = headers.get("host");
            if (host == null || !(host.startsWith("127.0.0.1:") || host.equals("127.0.0.1")) || !authenticated(headers.get("authorization"))) {
                send(output, 401, error("UNAUTHORIZED"), null); return;
            }
            if (headers.containsKey("transfer-encoding")) { send(output, 400, error("BAD_ENCODING"), null); return; }
            byte[] body = new byte[0];
            if (headers.containsKey("content-length")) {
                int length;
                try { length = Integer.parseInt(headers.get("content-length")); }
                catch (NumberFormatException error) { send(output, 411, error("BAD_LENGTH"), null); return; }
                if (length < 0 || length > MAX_BODY) { send(output, 413, error("BODY_TOO_LARGE"), null); return; }
                body = readBytes(input, length);
            }
            route(parts[0], parts[1], body, output);
        } catch (Exception error) {
            try { send(new BufferedOutputStream(socket.getOutputStream()), 400, error("BAD_REQUEST"), null); }
            catch (Exception ignored) { }
        }
    }

    private void route(String method, String path, byte[] body, BufferedOutputStream output) throws Exception {
        if (method.equals("GET") && path.equals("/v1/status")) {
            send(output, 200, status(false), null); return;
        }
        WhaleAccessibilityService accessibility = WhaleAccessibilityService.instance;
        if (accessibility == null) { send(output, 503, error("ACCESSIBILITY_DISABLED"), null); return; }
        if (method.equals("GET") && path.equals("/v1/screen")) {
            send(output, 200, accessibility.screen(true), null); return;
        }
        if (method.equals("GET") && path.equals("/v1/screenshot")) {
            send(output, 200, null, accessibility.screenshot()); return;
        }
        if (method.equals("GET") && path.equals("/v1/actions")) {
            org.json.JSONArray values = new org.json.JSONArray();
            for (Action action : pending()) values.put(action.json());
            send(output, 200, new JSONObject().put("ok", true).put("pending", values), null); return;
        }
        if (method.equals("GET") && path.startsWith("/v1/actions/")) {
            Action action = history.get(path.substring("/v1/actions/".length()));
            send(output, action == null ? 404 : 200, action == null ? error("UNKNOWN_ACTION") : action.json(), null); return;
        }
        if (method.equals("POST") && path.equals("/v1/emergency-stop")) {
            stopped.set(true);
            for (Action action : history.values()) if (!action.terminal()) action.finish("cancelled", "EMERGENCY_STOP");
            JSONObject result = new JSONObject().put("ok", true).put("stopped", true);
            send(output, 200, result, null);
            ControllerService.stopLater();
            return;
        }
        if (method.equals("POST") && path.equals("/v1/actions")) {
            if (stopped.get()) { send(output, 423, error("STOPPED"), null); return; }
            JSONObject data = new JSONObject(new String(body, StandardCharsets.UTF_8));
            Action action = submit(data);
            int code = "IDEMPOTENCY_CONFLICT".equals(action.error) ? 409 : action.state.equals("awaiting_approval") ? 202 : 200;
            send(output, code, action.json(), null); return;
        }
        send(output, 404, error("NOT_FOUND"), null);
    }

    public JSONObject status(boolean includeActions) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("ok", true);
        result.put("api", 1);
        result.put("running", !stopped.get());
        result.put("android", Build.VERSION.RELEASE);
        result.put("sdk", Build.VERSION.SDK_INT);
        result.put("service", WhaleAccessibilityService.instance != null);
        result.put("canControl", WhaleAccessibilityService.instance != null && !stopped.get());
        result.put("canCapture", WhaleAccessibilityService.instance != null);
        if (WhaleAccessibilityService.instance != null) result.put("screen", WhaleAccessibilityService.instance.screen(false));
        if (running != null) result.put("active", running.json());
        if (includeActions) {
            org.json.JSONArray values = new org.json.JSONArray();
            for (Action action : pending()) values.put(action.json());
            result.put("pending", values);
        }
        return result;
    }

    public List<Action> pending() {
        ArrayList<Action> values = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Action action : history.values()) {
            if (action.state.equals("awaiting_approval") && now - action.created < 60000) values.add(action);
        }
        Collections.sort(values, (left, right) -> Long.compare(left.created, right.created));
        return values;
    }

    private Action submit(JSONObject data) throws JSONException {
        String id = data.getString("requestId");
        if (!id.matches("[A-Za-z0-9_.:-]{8,100}")) throw new JSONException("BAD_REQUEST_ID");
        String canonical = data.toString();
        Action existing = history.get(id);
        if (existing != null) {
            if (!existing.canonical.equals(canonical)) {
                Action conflict = new Action(id, "conflict", canonical, data);
                conflict.finish("failed", "IDEMPOTENCY_CONFLICT");
                return conflict;
            }
            return existing;
        }
        if (history.size() >= 128) {
            for (Action item : history.values()) if (item.terminal()) history.remove(item.id, item);
            if (history.size() >= 128) throw new JSONException("TOO_MANY_PENDING_ACTIONS");
        }
        String kind = data.getString("kind");
        if (!kind.matches("tap|swipe|text|back|home")) throw new JSONException("UNKNOWN_ACTION_KIND");
        validate(data, kind);
        Action action = new Action(id, kind, canonical, data);
        Action raced = history.putIfAbsent(id, action);
        return raced == null ? action : raced;
    }

    private void validate(JSONObject data, String kind) throws JSONException {
        if (kind.equals("tap") || kind.equals("swipe")) {
            coordinate(data, "x"); coordinate(data, "y");
            if (kind.equals("swipe")) {
                coordinate(data, "x2"); coordinate(data, "y2");
                long duration = data.getLong("durationMs");
                if (duration < 100 || duration > 2000) throw new JSONException("BAD_DURATION");
            }
        } else if (kind.equals("text") && data.getString("text").length() > 8192) throw new JSONException("TEXT_TOO_LONG");
    }

    private void coordinate(JSONObject data, String key) throws JSONException {
        double value = data.getDouble(key);
        if (!Double.isFinite(value) || value < 0 || value > 1) throw new JSONException("BAD_COORDINATE");
    }

    public void approve(String id, boolean allowed) {
        Action action = history.get(id);
        if (action == null || !action.state.equals("awaiting_approval") || System.currentTimeMillis() - action.created >= 60000 || stopped.get()) {
            if (action != null && action.state.equals("awaiting_approval")) action.finish("expired", "APPROVAL_EXPIRED");
            return;
        }
        if (!allowed) { action.finish("denied", "USER_DENIED"); return; }
        action.state = "approved";
        String target = action.data.optString("expectedPackage", "");
        if (target.isEmpty()) { action.finish("failed", "TARGET_MISSING"); return; }
        try {
            android.content.Intent launch = context.getPackageManager().getLaunchIntentForPackage(target);
            if (launch == null) { action.finish("failed", "TARGET_NOT_LAUNCHABLE"); return; }
            launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(launch);
            actions.execute(() -> execute(action));
        } catch (RejectedExecutionException error) { action.finish("cancelled", "STOPPED"); }
        catch (Exception error) { action.finish("failed", "TARGET_LAUNCH_FAILED"); }
    }

    private void execute(Action action) {
        if (stopped.get()) { action.finish("cancelled", "STOPPED"); return; }
        WhaleAccessibilityService accessibility = WhaleAccessibilityService.instance;
        if (accessibility == null) { action.finish("failed", "ACCESSIBILITY_DISABLED"); return; }
        running = action;
        action.state = "running";
        try {
            String packageName = accessibility.screen(false).optString("package");
            String expectedPackage = action.data.optString("expectedPackage", "");
            for (int attempt = 0; attempt < 30 && !expectedPackage.equals(packageName) && !stopped.get(); attempt++) {
                Thread.sleep(100);
                packageName = accessibility.screen(false).optString("package");
            }
            if (packageName.matches("mola\\.whale\\.controller|com\\.android\\.settings|com\\.android\\.packageinstaller|com\\.google\\.android\\.packageinstaller")) {
                action.finish("failed", "PROTECTED_PACKAGE"); return;
            }
            if (!expectedPackage.equals(packageName)) {
                action.finish("failed", "SCREEN_CHANGED"); return;
            }
            boolean success;
            if (action.kind.equals("back")) success = accessibility.performGlobalAction(WhaleAccessibilityService.GLOBAL_ACTION_BACK);
            else if (action.kind.equals("home")) success = accessibility.performGlobalAction(WhaleAccessibilityService.GLOBAL_ACTION_HOME);
            else if (action.kind.equals("text")) success = accessibility.input(action.data.getString("text"), action.data.optBoolean("replace", true));
            else success = accessibility.gesture(action.kind, action.data);
            action.finish(success ? "succeeded" : "failed", success ? null : "ACTION_NOT_SUPPORTED");
        } catch (Exception error) {
            action.finish("failed", error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage()).replaceAll("[\\r\\n]", " ").substring(0, Math.min(120, String.valueOf(error.getMessage()).length())));
        } finally { running = null; }
    }

    public void close() {
        if (!stopped.getAndSet(true)) {
            for (Action action : history.values()) if (!action.terminal()) action.finish("cancelled", "SERVICE_STOPPED");
        }
        try { if (listener != null) listener.close(); } catch (IOException ignored) { }
        io.shutdownNow();
        actions.shutdownNow();
    }

    private String readLine(BufferedInputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int current, previous = -1;
        while ((current = input.read()) != -1) {
            if (previous == '\r' && current == '\n') {
                byte[] bytes = output.toByteArray();
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.US_ASCII);
            }
            output.write(current); previous = current;
            if (output.size() > 8192) throw new IOException("HEADER_TOO_LARGE");
        }
        return output.size() == 0 ? null : new String(output.toByteArray(), StandardCharsets.US_ASCII);
    }

    private byte[] readBytes(BufferedInputStream input, int size) throws IOException {
        byte[] result = new byte[size];
        int offset = 0;
        while (offset < size) {
            int read = input.read(result, offset, size - offset);
            if (read < 0) throw new IOException("INCOMPLETE_BODY");
            offset += read;
        }
        return result;
    }

    private JSONObject error(String code) {
        try { return new JSONObject().put("ok", false).put("error", code); }
        catch (JSONException impossible) { throw new AssertionError(impossible); }
    }

    private void send(BufferedOutputStream output, int code, JSONObject json, byte[] jpeg) throws IOException {
        byte[] body = jpeg != null ? jpeg : (json == null ? new byte[0] : json.toString().getBytes(StandardCharsets.UTF_8));
        output.write(("HTTP/1.1 " + code + " OK\r\nContent-Type: " + (jpeg != null ? "image/jpeg" : "application/json; charset=utf-8") +
                "\r\nContent-Length: " + body.length + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        output.write(body); output.flush();
    }

    private void close(Socket socket) { try { socket.close(); } catch (IOException ignored) { } }

    public static class Action {
        public final String id, kind, canonical;
        public final JSONObject data;
        public final long created = System.currentTimeMillis();
        public volatile String state = "awaiting_approval", error;
        Action(String id, String kind, String canonical, JSONObject data) { this.id = id; this.kind = kind; this.canonical = canonical; this.data = data; }
        public boolean terminal() { return state.matches("succeeded|failed|cancelled|denied|expired"); }
        void finish(String result, String reason) { state = result; error = reason; }
        public JSONObject json() {
            if (state.equals("awaiting_approval") && System.currentTimeMillis() - created >= 60000) finish("expired", "APPROVAL_EXPIRED");
            try {
                return new JSONObject().put("id", id).put("requestId", id).put("kind", kind).put("state", state)
                        .put("createdAt", created).put("payload", data).put("error", error == null ? JSONObject.NULL : error);
            } catch (JSONException impossible) { throw new AssertionError(impossible); }
        }
    }
}
