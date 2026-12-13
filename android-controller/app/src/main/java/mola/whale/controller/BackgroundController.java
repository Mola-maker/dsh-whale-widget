package mola.whale.controller;

import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class BackgroundController {
    private final ShellRunner shell;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<String> consumed = new HashSet<>();
    private PrivilegedTransport transport;
    private BufferedReader input;
    private OutputStreamWriter output;
    private int displayId, sequence;
    private String targetPackage = "", observation = "", transportBackend = "";
    private long capturedAt;
    private byte[] jpeg;

    public BackgroundController(ShellRunner shell) { this.shell = shell; }

    public synchronized JSONObject status() {
        try { return new JSONObject().put("backend", shell.backend()).put("connected", transport != null && transport.alive()).put("displayId", displayId).put("package", targetPackage).put("available", android.os.Build.VERSION.SDK_INT >= 34 && shell.privilegedReady()).put("configured", !shell.backend().equals("app")).put("observation", observation).put("capturedAt", capturedAt); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
    }

    private JSONObject call(JSONObject request) throws Exception {
        if (transport != null && !transportBackend.equals(shell.backend())) close();
        if (transport == null || !transport.alive()) {
            close(); transport = shell.openAppProcess(BackgroundMain.class.getName()); input = new BufferedReader(new InputStreamReader(transport.input, StandardCharsets.UTF_8)); output = new OutputStreamWriter(transport.output, StandardCharsets.UTF_8);
            JSONObject probe = exchange(new JSONObject().put("op", "probe")); if (!probe.optBoolean("ok") || probe.optInt("version") != 1) throw new IllegalStateException("BACKGROUND_PROTOCOL_FAILED");
            transportBackend = shell.backend();
        }
        return exchange(request);
    }
    private JSONObject exchange(JSONObject request) throws Exception {
        String id = java.util.UUID.randomUUID().toString(); request.put("requestId", id); output.write(request.toString() + "\n"); output.flush();
        Future<JSONObject> future = worker.submit((Callable<JSONObject>) () -> { String line = input.readLine(); if (line == null || line.length() > 4 * 1024 * 1024) throw new IllegalStateException("BACKGROUND_DISCONNECTED"); return new JSONObject(line); });
        try {
            JSONObject response = future.get(30, TimeUnit.SECONDS);
            if (!id.equals(response.optString("requestId"))) throw new IllegalStateException("BACKGROUND_RESPONSE_MISMATCH");
            if (!response.optBoolean("ok")) throw new IllegalStateException(response.optString("error", "BACKGROUND_OPERATION_FAILED"));
            return response;
        } catch (Exception error) { future.cancel(true); close(); if (error instanceof java.util.concurrent.TimeoutException) throw new IllegalStateException("BACKGROUND_RESULT_UNKNOWN_TIMEOUT"); throw error; }
    }

    public synchronized JSONObject open(String pkg) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 34) throw new IllegalStateException("BACKGROUND_REQUIRES_ANDROID_14");
        if (displayId == 0) { JSONObject created = call(new JSONObject().put("op", "create")); displayId = created.getInt("display"); }
        JSONObject response = call(new JSONObject().put("op", "open").put("package", pkg)); targetPackage = pkg; displayId = response.getInt("display"); observation = ""; return new JSONObject().put("ok", true).put("displayId", displayId).put("package", targetPackage).put("message", "后台 Display 启动请求已回话，不代表业务完成");
    }

    public synchronized JSONObject capture() throws Exception {
        if (displayId == 0) throw new IllegalStateException("BACKGROUND_APP_NOT_OPENED");
        JSONObject response = call(new JSONObject().put("op", "capture")); jpeg = Base64.decode(response.getString("jpeg"), Base64.DEFAULT); response.remove("jpeg");
        capturedAt = response.optLong("capturedAt"); observation = "b" + (++sequence); response.put("id", observation).put("screen", observation).put("observation", observation).put("poorTree", true).put("treeAvailable", false).put("packageVerified", false);
        response.put("ocr", LocalOcr.recognize(jpeg)); return response;
    }
    public synchronized byte[] screenshot() throws Exception { if (jpeg == null || System.currentTimeMillis() - capturedAt > 2000) capture(); return jpeg; }

    public synchronized JSONObject action(String kind, JSONObject data) throws Exception {
        if (kind.equals("bg_open")) return open(data.getString("app"));
        if (kind.equals("bg_visual")) {
            if (!observation.equals(data.getString("observation")) || consumed.contains(observation) || System.currentTimeMillis() - capturedAt > 90000) throw new IllegalStateException("STALE_OR_USED_BACKGROUND_OBSERVATION");
            consumed.add(observation); data.put("action", data.optString("action", "tap")); return input(data);
        }
        if (kind.equals("bg_key")) {
            String key = data.getString("key"); if (key.equals("notifications")) throw new IllegalStateException("BACKGROUND_NOTIFICATIONS_UNSUPPORTED");
            String code = key.equals("back") ? "4" : key.equals("home") ? "3" : "187"; data.put("action", "key").put("key", code); return input(data);
        }
        if (kind.equals("bg_text")) {
            if (data.has("x") && data.has("y")) {
                JSONObject tap = new JSONObject().put("op", "input").put("action", "tap").put("x", data.getInt("x")).put("y", data.getInt("y")); call(tap);
            }
            data.put("action", "text"); JSONObject result = input(data);
            if (data.optBoolean("submit")) {
                try { data.put("action", "key").put("key", "66"); input(data); }
                catch (Exception error) { throw new IllegalStateException("BACKGROUND_TEXT_APPLIED_SUBMIT_UNKNOWN_DO_NOT_RETRY"); }
            }
            return result;
        }
        throw new IllegalArgumentException("UNKNOWN_BACKGROUND_ACTION");
    }
    private JSONObject input(JSONObject data) throws Exception {
        data.put("op", "input"); JSONObject response = call(data); return new JSONObject().put("ok", true).put("displayId", displayId).put("package", targetPackage).put("accepted", response.optBoolean("ok"));
    }
    public void destroy() { close(); worker.shutdownNow(); }
    public synchronized void close() {
        if (output != null) try { output.write(new JSONObject().put("op", "stop").put("requestId", "close").toString() + "\n"); output.flush(); } catch (Exception ignored) { }
        if (transport != null) transport.close(); transport = null; input = null; output = null; displayId = 0; targetPackage = ""; observation = ""; transportBackend = ""; jpeg = null;
    }
}
