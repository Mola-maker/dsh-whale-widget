package mola.whale.controller;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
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
import java.net.URLDecoder;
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
    private static final int PORT = 38742, MAX_BODY = 131072;
    private final Context context;
    private final SharedPreferences preferences;
    private final SystemActions system;
    private final ShellRunner shell;
    private final BackgroundController background;
    private final ExecutorService io = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(8), new ThreadPoolExecutor.AbortPolicy());
    private final ExecutorService actions = Executors.newSingleThreadExecutor();
    private final Map<String, Action> history = new ConcurrentHashMap<>();
    private final Map<String, Boolean> taskConsents = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final Object pauseMonitor = new Object();
    private volatile ServerSocket listener;
    private volatile Action running;
    private volatile boolean paused;
    private volatile Runnable activityListener;

    public LocalServer(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("pairing", Context.MODE_PRIVATE);
        system = new SystemActions(context); shell = new ShellRunner(context); background = new BackgroundController(shell);
        if (!preferences.contains("tokenHash")) rotateToken();
    }

    public String rotateToken() {
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        StringBuilder token = new StringBuilder(); for (byte value : random) token.append(String.format("%02x", value));
        preferences.edit().putString("tokenHash", hash(token.toString())).apply(); return token.toString();
    }
    private static String hash(String value) {
        try { byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); StringBuilder result = new StringBuilder(); for (byte item : bytes) result.append(String.format("%02x", item)); return result.toString(); }
        catch (Exception error) { throw new AssertionError(error); }
    }
    private boolean authenticated(String header) {
        if (header == null || !header.startsWith("Bearer ")) return false;
        return MessageDigest.isEqual(hash(header.substring(7)).getBytes(StandardCharsets.US_ASCII), preferences.getString("tokenHash", "").getBytes(StandardCharsets.US_ASCII));
    }
    public void setVisible(boolean value) { system.setVisible(value); }
    public ShellRunner getShell() { return shell; }
    public void setActivityListener(Runnable value) { activityListener = value; }
    public void setPaused(boolean value) {
        if (paused == value) return;
        paused = value;
        synchronized (pauseMonitor) { pauseMonitor.notifyAll(); }
        activityChanged();
    }
    public boolean isPaused() { return paused; }
    private void activityChanged() {
        Runnable listener = activityListener;
        if (listener != null) listener.run();
    }
    private void wakeActions() { synchronized (pauseMonitor) { pauseMonitor.notifyAll(); } }

    public ActivitySnapshot activitySnapshot() {
        Action current = null, latest = null;
        long now = System.currentTimeMillis();
        for (Action action : history.values()) {
            action.expireIfNeeded();
            if (!action.terminal()) {
                if (current == null || action.created > current.created) current = action;
            } else if (action.finishedAt > 0 && now - action.finishedAt < 8000 && (latest == null || action.finishedAt > latest.finishedAt)) latest = action;
        }
        Action selected = current != null ? current : latest;
        if (selected == null) return null;
        String target = selected.data.optString("expectedPackage", selected.data.optString("app", selected.data.optString("url", "")));
        long expiresAt = selected.state.equals("awaiting_approval") ? selected.created + selected.approvalTimeout() : 0;
        return new ActivitySnapshot(selected.kind, selected.state, selected.error, target, selected.created, expiresAt, paused && current != null);
    }

    public static class ActivitySnapshot {
        public final String kind, state, error, target;
        public final long created, expiresAt;
        public final boolean paused;
        ActivitySnapshot(String kind, String state, String error, String target, long created, long expiresAt, boolean paused) {
            this.kind = kind; this.state = state; this.error = error; this.target = target; this.created = created; this.expiresAt = expiresAt; this.paused = paused;
        }
        public boolean terminal() { return state.matches("succeeded|failed|cancelled|denied|expired"); }
    }

    @Override public void run() {
        try {
            listener = new ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1"));
            while (!stopped.get()) {
                Socket socket = listener.accept();
                try { io.execute(() -> serve(socket)); } catch (RejectedExecutionException error) { close(socket); }
            }
        } catch (IOException error) { if (!stopped.get()) ControllerService.failed(); }
        finally { stopped.set(true); }
    }

    private void serve(Socket socket) {
        try (Socket client = socket) {
            client.setSoTimeout(8000);
            if (!(client.getInetAddress() instanceof Inet4Address) || !client.getInetAddress().isLoopbackAddress()) return;
            BufferedInputStream input = new BufferedInputStream(client.getInputStream()); BufferedOutputStream output = new BufferedOutputStream(client.getOutputStream());
            String requestLine = readLine(input); if (requestLine == null) return;
            String[] parts = requestLine.split(" "); if (parts.length != 3 || !parts[2].equals("HTTP/1.1")) { send(output, 400, error("BAD_REQUEST"), null); return; }
            Map<String, String> headers = new java.util.HashMap<>(); int headerBytes = requestLine.length(); String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                headerBytes += line.length() + 2; if (headerBytes > 16384) { send(output, 431, error("HEADERS_TOO_LARGE"), null); return; }
                int colon = line.indexOf(':'); if (colon <= 0) { send(output, 400, error("BAD_HEADER"), null); return; }
                String key = line.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT);
                if (headers.put(key, line.substring(colon + 1).trim()) != null) { send(output, 400, error("DUPLICATE_HEADER"), null); return; }
            }
            String host = headers.get("host");
            if (host == null || !(host.startsWith("127.0.0.1:") || host.equals("127.0.0.1")) || !authenticated(headers.get("authorization"))) { send(output, 401, error("UNAUTHORIZED"), null); return; }
            if (headers.containsKey("transfer-encoding")) { send(output, 400, error("BAD_ENCODING"), null); return; }
            byte[] body = new byte[0];
            if (headers.containsKey("content-length")) {
                int length; try { length = Integer.parseInt(headers.get("content-length")); } catch (NumberFormatException error) { send(output, 411, error("BAD_LENGTH"), null); return; }
                if (length < 0 || length > MAX_BODY) { send(output, 413, error("BODY_TOO_LARGE"), null); return; }
                body = readBytes(input, length);
            }
            route(parts[0], parts[1], body, output);
        } catch (IllegalArgumentException | IllegalStateException error) {
            String code = error.getMessage() == null ? "INVALID_ARGUMENT" : error.getMessage().replaceAll("[^A-Z0-9_]", "");
            try { send(new BufferedOutputStream(socket.getOutputStream()), 400, error(code.isEmpty() ? "INVALID_ARGUMENT" : code), null); } catch (Exception ignored) { }
        } catch (Exception error) {
            try { send(new BufferedOutputStream(socket.getOutputStream()), 400, error("BAD_REQUEST"), null); } catch (Exception ignored) { }
        }
    }

    private void route(String method, String path, byte[] body, BufferedOutputStream output) throws Exception {
        if (method.equals("GET") && path.equals("/v1/status")) { send(output, 200, status(), null); return; }
        if (method.equals("GET") && path.startsWith("/v1/apps")) { send(output, 200, system.apps(parameter(path, "query")), null); return; }
        if (method.equals("GET") && path.startsWith("/v1/calendar")) { send(output, 200, system.calendar(requiredParameter(path, "start"), requiredParameter(path, "end")), null); return; }
        if (method.equals("GET") && path.equals("/v1/diagnostics")) { send(output, 200, diagnostics(), null); return; }
        if (method.equals("GET") && path.equals("/v1/selfcheck")) { send(output, 200, SelfCheckRunner.last(), null); return; }
        if (method.equals("POST") && path.equals("/v1/selfcheck")) { send(output, 200, SelfCheckRunner.run(context), null); return; }
        if (method.equals("GET") && path.equals("/v1/background/status")) { send(output, 200, background.status(), null); return; }
        if (method.equals("GET") && path.equals("/v1/background/screen")) { send(output, 200, background.capture(), null); return; }
        if (method.equals("GET") && path.equals("/v1/background/screenshot")) { send(output, 200, null, background.screenshot()); return; }
        if (method.equals("GET") && path.equals("/v1/actions")) { JSONArray values = new JSONArray(); for (Action action : pending()) values.put(action.json()); send(output, 200, new JSONObject().put("ok", true).put("pending", values), null); return; }
        if (method.equals("GET") && path.startsWith("/v1/actions/")) { Action action = history.get(path.substring("/v1/actions/".length())); send(output, action == null ? 404 : 200, action == null ? error("UNKNOWN_ACTION") : action.json(), null); return; }
        if (method.equals("POST") && path.equals("/v1/pause")) { setPaused(!paused); send(output, 200, new JSONObject().put("ok", true).put("paused", paused), null); return; }
        if (method.equals("POST") && path.equals("/v1/emergency-stop")) {
            stopped.set(true); wakeActions(); shell.cancel(); background.destroy(); for (Action action : history.values()) if (!action.terminal()) action.finish("cancelled", "EMERGENCY_STOP");
            send(output, 200, new JSONObject().put("ok", true).put("stopped", true), null); ControllerService.stopLater(); return;
        }
        WhaleAccessibilityService accessibility = WhaleAccessibilityService.instance;
        if (method.equals("GET") && path.equals("/v1/screen")) { if (accessibility == null) throw new IllegalArgumentException("ACCESSIBILITY_DISABLED"); send(output, 200, accessibility.screen(true), null); return; }
        if (method.equals("GET") && path.equals("/v1/screenshot")) { if (accessibility == null) throw new IllegalArgumentException("ACCESSIBILITY_DISABLED"); send(output, 200, null, accessibility.screenshot()); return; }
        if (method.equals("GET") && path.equals("/v1/ocr")) { if (accessibility == null) throw new IllegalArgumentException("ACCESSIBILITY_DISABLED"); send(output, 200, LocalOcr.recognize(accessibility.ocrImage()), null); return; }
        if (method.equals("POST") && path.equals("/v1/actions")) {
            if (stopped.get()) { send(output, 423, error("STOPPED"), null); return; }
            Action action = submit(new JSONObject(new String(body, StandardCharsets.UTF_8)));
            int code = "IDEMPOTENCY_CONFLICT".equals(action.error) ? 409 : action.state.equals("awaiting_approval") ? 202 : 200;
            send(output, code, action.json(), null); return;
        }
        send(output, 404, error("NOT_FOUND"), null);
    }

    private String parameter(String path, String name) throws Exception { String value = requiredParameter(path, name); return value == null ? "" : value; }
    private String requiredParameter(String path, String name) throws Exception {
        String query = path.contains("?") ? path.substring(path.indexOf('?') + 1) : "";
        for (String item : query.split("&")) { String[] pair = item.split("=", 2); if (pair.length == 2 && pair[0].equals(name)) return URLDecoder.decode(pair[1], StandardCharsets.UTF_8.name()); }
        return null;
    }

    public JSONObject status() throws JSONException {
        JSONObject result = new JSONObject().put("ok", true).put("api", 2).put("running", !stopped.get()).put("paused", paused)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("service", WhaleAccessibilityService.instance != null)
                .put("canControl", WhaleAccessibilityService.instance != null && !stopped.get()).put("canCapture", WhaleAccessibilityService.instance != null)
                .put("ocr", true).put("overlay", Settings.canDrawOverlays(context)).put("shellEnabled", shell.enabled()).put("shellIdentity", shell.backend()).put("shellBackends", shell.status())
                .put("a11yKeeper", ControllerService.instance == null ? "unknown" : ControllerService.instance.getKeeper().status())
                .put("liveActivity", ControllerService.instance == null || ControllerService.instance.getLiveActivity() == null ? new JSONObject().put("enabled", LiveActivity.isEnabled(context)) : ControllerService.instance.getLiveActivity().statusJson())
                .put("backgroundDisplay", background.status().optBoolean("connected")).put("background", background.status()).put("backgroundReason", background.status().optBoolean("available") ? "特权后端已授权，可打开后台屏" : "请在 APK 选择并授权 Shizuku、自连 ADB 或 Root；后台屏需要 Android 14+");
        if (WhaleAccessibilityService.instance != null) result.put("screen", WhaleAccessibilityService.instance.currentStatus());
        if (running != null) result.put("active", running.json());
        return result;
    }

    private JSONObject diagnostics() throws Exception {
        JSONObject result = status(); JSONArray recent = new JSONArray();
        ArrayList<Action> values = new ArrayList<>(history.values()); Collections.sort(values, (a,b) -> Long.compare(b.created, a.created));
        for (Action action : values) { if (recent.length() >= 50) break; recent.put(new JSONObject().put("requestId", action.id).put("kind", action.kind).put("state", action.state).put("createdAt", action.created).put("error", action.error == null ? JSONObject.NULL : action.error)); }
        result.put("recent", recent).put("collectedAt", System.currentTimeMillis()); return result;
    }

    public List<Action> pending() {
        ArrayList<Action> values = new ArrayList<>(); long now = System.currentTimeMillis();
        for (Action action : history.values()) if (action.state.equals("awaiting_approval") && now - action.created < action.approvalTimeout()) values.add(action);
        Collections.sort(values, (left, right) -> Long.compare(left.created, right.created)); return values;
    }

    private Action submit(JSONObject data) throws Exception {
        String id = data.getString("requestId"); if (!id.matches("[A-Za-z0-9_.:-]{8,100}")) throw new JSONException("BAD_REQUEST_ID");
        String canonical = data.toString(); Action existing = history.get(id);
        if (existing != null) {
            if (!existing.canonical.equals(canonical)) { Action conflict = new Action(id, "conflict", canonical, data); conflict.finish("failed", "IDEMPOTENCY_CONFLICT"); return conflict; }
            return existing;
        }
        if (history.size() >= 128) { for (Action item : history.values()) if (item.terminal()) history.remove(item.id, item); if (history.size() >= 128) throw new JSONException("TOO_MANY_PENDING_ACTIONS"); }
        String kind = data.getString("kind"); validate(data, kind);
        WhaleAccessibilityService accessibility = WhaleAccessibilityService.instance;
        if (isScreenKind(kind) && accessibility == null) throw new IllegalArgumentException("ACCESSIBILITY_DISABLED");
        if ((kind.equals("tap") || kind.equals("type") || kind.equals("scroll") || kind.equals("collect")) && (data.has("id") || data.has("targetText") || data.has("textTarget"))) accessibility.prepareTarget(data);
        if (kind.equals("visual")) accessibility.prepareVisual(data);
        Action action = new Action(id, kind, canonical, data); Action raced = history.putIfAbsent(id, action);
        if (raced != null) return raced;
        activityChanged();
        String taskId = data.optString("taskId", ""), expected = data.optString("expectedPackage", "");
        if (!taskId.isEmpty() && taskConsents.containsKey(taskId + "|" + expected + "|" + kind) && accessibility != null && expected.equals(accessibility.currentStatus().optString("package"))) {
            action.state = "approved"; activityChanged(); actions.execute(() -> execute(action));
        }
        return action;
    }

    private boolean isScreenKind(String kind) { return kind.matches("tap|swipe|visual|text|type|scroll|key|collect"); }
    private void validate(JSONObject data, String kind) throws Exception {
        if (!kind.matches("tap|swipe|visual|text|type|scroll|key|collect|open|intent|notify|clipboard|shell|handoff|bg_open|bg_visual|bg_key|bg_text")) throw new JSONException("UNKNOWN_ACTION_KIND");
        if (kind.equals("tap") && !data.has("id") && !data.has("targetText")) { coordinate(data, "x"); coordinate(data, "y"); }
        if (kind.equals("swipe")) { coordinate(data, "x"); coordinate(data, "y"); coordinate(data, "x2"); coordinate(data, "y2"); duration(data); }
        if ((kind.equals("text") || kind.equals("type")) && data.getString("text").length() > 8192) throw new JSONException("TEXT_TOO_LONG");
        if (kind.equals("scroll") && !data.optString("direction").matches("up|down|left|right")) throw new JSONException("BAD_DIRECTION");
        if (kind.equals("key") && !data.optString("key").matches("back|home|recents|notifications")) throw new JSONException("BAD_KEY");
        if (kind.equals("collect") && (data.optInt("maxPages", 10) < 1 || data.optInt("maxPages", 10) > 30)) throw new JSONException("BAD_MAX_PAGES");
        if (kind.equals("open") && data.has("app") == data.has("url")) throw new JSONException("APP_OR_URL_REQUIRED");
        if (kind.equals("shell")) { if (!shell.enabled()) throw new JSONException("ANDROID_SHELL_DISABLED"); String command = data.optString("command"); if (command.isEmpty() || command.getBytes(StandardCharsets.UTF_8).length > 2048) throw new JSONException("SHELL_COMMAND_LENGTH"); }
        if (kind.equals("handoff") && data.optString("reason").isEmpty()) throw new JSONException("HANDOFF_REASON_REQUIRED");
    }
    private void coordinate(JSONObject data, String key) throws JSONException { double value = data.getDouble(key); if (!Double.isFinite(value) || value < 0 || value > 1) throw new JSONException("BAD_COORDINATE"); }
    private void duration(JSONObject data) throws JSONException { long duration = data.getLong("durationMs"); if (duration < 100 || duration > 2000) throw new JSONException("BAD_DURATION"); }

    public void approveForTask(String id) {
        Action action = history.get(id);
        if (action == null || !action.kind.matches("tap|swipe|visual|text|type|scroll|key|collect")) return;
        String taskId = action.data.optString("taskId", "");
        if (taskId.isEmpty()) return;
        taskConsents.put(taskId + "|" + action.data.optString("expectedPackage", "") + "|" + action.kind, true);
        approve(id, true);
    }

    public void approve(String id, boolean allowed) {
        Action action = history.get(id);
        if (action == null || !action.state.equals("awaiting_approval") || System.currentTimeMillis() - action.created >= action.approvalTimeout() || stopped.get()) { if (action != null && action.state.equals("awaiting_approval")) action.finish("expired", "APPROVAL_EXPIRED"); return; }
        if (!allowed) { action.finish("denied", "USER_DENIED"); return; }
        if (action.kind.equals("handoff")) { action.result = new JSONObject(); try { action.result.put("continued", true); } catch (JSONException ignored) { } action.finish("succeeded", null); return; }
        action.state = "approved";
        activityChanged();
        try {
            if (isScreenKind(action.kind)) {
                String target = action.data.optString("expectedPackage", ""); if (target.isEmpty()) { action.finish("failed", "TARGET_MISSING"); return; }
                android.content.Intent launch = context.getPackageManager().getLaunchIntentForPackage(target); if (launch == null) { action.finish("failed", "TARGET_NOT_LAUNCHABLE"); return; }
                launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(launch);
            }
            actions.execute(() -> execute(action));
        } catch (RejectedExecutionException error) { action.finish("cancelled", "STOPPED"); }
        catch (Exception error) { action.finish("failed", "TARGET_LAUNCH_FAILED"); }
    }

    private void execute(Action action) {
        if (stopped.get()) { action.finish("cancelled", "STOPPED"); return; }
        running = action; action.state = "running"; activityChanged();
        try {
            synchronized (pauseMonitor) { while (paused && !stopped.get()) pauseMonitor.wait(); }
            if (stopped.get()) { action.finish("cancelled", "STOPPED"); return; }
            if (!isScreenKind(action.kind)) { action.result = systemAction(action); action.finish("succeeded", null); return; }
            WhaleAccessibilityService accessibility = WhaleAccessibilityService.instance; if (accessibility == null) { action.finish("failed", "ACCESSIBILITY_DISABLED"); return; }
            String packageName = accessibility.screen(false).optString("package"), expectedPackage = action.data.optString("expectedPackage", "");
            for (int attempt = 0; attempt < 30 && !expectedPackage.equals(packageName) && !stopped.get(); attempt++) { Thread.sleep(100); packageName = accessibility.screen(false).optString("package"); }
            if (packageName.matches("mola\\.whale\\.controller|com\\.android\\.settings|com\\.android\\.packageinstaller|com\\.google\\.android\\.packageinstaller")) { action.finish("failed", "PROTECTED_PACKAGE"); return; }
            String blocked = preferences.getString("blockedPackages", "");
            if (java.util.Arrays.asList(blocked.split("\\n")).contains(packageName)) { action.finish("failed", "APP_IN_DO_NOT_TOUCH_LIST"); return; }
            if (!expectedPackage.equals(packageName)) { action.finish("failed", "SCREEN_CHANGED"); return; }
            boolean success = true; String kind = action.kind;
            if (kind.equals("open") || kind.equals("intent") || kind.equals("notify") || kind.equals("clipboard") || kind.equals("shell")) action.result = systemAction(action);
            else if (kind.equals("key")) {
                int key; switch (action.data.getString("key")) { case "home": key = WhaleAccessibilityService.GLOBAL_ACTION_HOME; break; case "recents": key = WhaleAccessibilityService.GLOBAL_ACTION_RECENTS; break; case "notifications": key = WhaleAccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; break; default: key = WhaleAccessibilityService.GLOBAL_ACTION_BACK; }
                success = accessibility.performGlobalAction(key);
            } else if (kind.equals("swipe") || kind.equals("visual") || kind.equals("tap") && !action.data.has("_target") && !action.data.has("id") && !action.data.has("targetText")) {
                String gesture = kind.equals("visual") ? action.data.optString("action", "tap") : kind.equals("tap") ? "tap" : kind; success = accessibility.gesture(gesture, action.data);
            } else if (kind.equals("collect")) { action.result = accessibility.collect(action.data); action.result.put("screen", accessibility.screen(true)); }
            else success = accessibility.nodeAction(kind, action.data);
            if (action.result == null) action.result = accessibility.screen(true);
            action.result.put("screenChanged", true); action.finish(success ? "succeeded" : "failed", success ? null : "ACTION_NOT_SUPPORTED");
        } catch (Exception error) { action.finish("failed", sanitize(error)); }
        finally { running = null; activityChanged(); }
    }

    private JSONObject systemAction(Action action) throws Exception {
        switch (action.kind) {
            case "open": return system.open(action.data);
            case "intent": return system.intent(action.data);
            case "notify": return system.notifyUser(action.data);
            case "clipboard": return system.clipboard(action.data);
            case "shell": return shell.execute(action.data);
            case "bg_open": case "bg_visual": case "bg_key": case "bg_text": return backgroundAction(action);
            default: throw new IllegalArgumentException("UNKNOWN_SYSTEM_ACTION");
        }
    }
    private JSONObject backgroundAction(Action action) throws Exception {
        String pkg = action.kind.equals("bg_open") ? action.data.optString("app", "") : background.status().optString("package", "");
        String blocked = preferences.getString("blockedPackages", "");
        if (pkg.matches("mola\\.whale\\.controller|com\\.android\\.settings|com\\.android\\.packageinstaller|com\\.google\\.android\\.packageinstaller") || java.util.Arrays.asList(blocked.split("\\n")).contains(pkg)) throw new IllegalStateException("BACKGROUND_APP_PROTECTED");
        return background.action(action.kind, action.data);
    }
    private String sanitize(Exception error) { String message = String.valueOf(error.getMessage()).replaceAll("[\\r\\n]", " "); return error.getClass().getSimpleName() + ": " + message.substring(0, Math.min(160, message.length())); }

    public void close() {
        stopped.set(true); wakeActions(); activityListener = null;
        for (Action action : history.values()) if (!action.terminal()) action.finish("cancelled", "SERVICE_STOPPED");
        taskConsents.clear(); background.destroy(); shell.close(); try { if (listener != null) listener.close(); } catch (IOException ignored) { } io.shutdownNow(); actions.shutdownNow();
    }
    private String readLine(BufferedInputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); int current, previous = -1;
        while ((current = input.read()) != -1) { if (previous == '\r' && current == '\n') { byte[] bytes = output.toByteArray(); return new String(bytes, 0, bytes.length - 1, StandardCharsets.US_ASCII); } output.write(current); previous = current; if (output.size() > 8192) throw new IOException("HEADER_TOO_LARGE"); }
        return output.size() == 0 ? null : new String(output.toByteArray(), StandardCharsets.US_ASCII);
    }
    private byte[] readBytes(BufferedInputStream input, int size) throws IOException { byte[] result = new byte[size]; int offset = 0; while (offset < size) { int read = input.read(result, offset, size - offset); if (read < 0) throw new IOException("INCOMPLETE_BODY"); offset += read; } return result; }
    private JSONObject error(String code) { try { return new JSONObject().put("ok", false).put("error", code); } catch (JSONException impossible) { throw new AssertionError(impossible); } }
    private void send(BufferedOutputStream output, int code, JSONObject json, byte[] jpeg) throws IOException {
        byte[] body = jpeg != null ? jpeg : (json == null ? new byte[0] : json.toString().getBytes(StandardCharsets.UTF_8));
        output.write(("HTTP/1.1 " + code + " OK\r\nContent-Type: " + (jpeg != null ? "image/jpeg" : "application/json; charset=utf-8") + "\r\nContent-Length: " + body.length + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); output.write(body); output.flush();
    }
    private void close(Socket socket) { try { socket.close(); } catch (IOException ignored) { } }

    public class Action {
        public final String id, kind, canonical; public final JSONObject data; public final long created = System.currentTimeMillis();
        public volatile String state = "awaiting_approval", error; public volatile JSONObject result; public volatile long finishedAt;
        Action(String id, String kind, String canonical, JSONObject data) { this.id = id; this.kind = kind; this.canonical = canonical; this.data = data; }
        public boolean terminal() { return state.matches("succeeded|failed|cancelled|denied|expired"); }
        long approvalTimeout() { return kind.equals("handoff") ? 600000 : 60000; }
        void finish(String result, String reason) { error = reason; finishedAt = System.currentTimeMillis(); state = result; activityChanged(); }
        void expireIfNeeded() { if (state.equals("awaiting_approval") && System.currentTimeMillis() - created >= approvalTimeout()) finish("expired", "APPROVAL_EXPIRED"); }
        public JSONObject json() {
            expireIfNeeded();
            try { return new JSONObject().put("id", id).put("requestId", id).put("kind", kind).put("state", state).put("createdAt", created).put("payload", data).put("result", result == null ? JSONObject.NULL : result).put("error", error == null ? JSONObject.NULL : error); }
            catch (JSONException impossible) { throw new AssertionError(impossible); }
        }
    }
}
