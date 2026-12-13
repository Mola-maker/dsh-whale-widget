package mola.whale.controller;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import io.github.muntashirakon.adb.android.AdbMdns;
import rikka.shizuku.Shizuku;
import rikka.sui.Sui;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShellRunner {
    private final Context context;
    private final SharedPreferences preferences;
    private final AdbIdentity identity;
    private volatile Process process;
    private volatile AdbStream stream;
    private final AbsAdbConnectionManager adb;

    public ShellRunner(Context context) {
        this.context = context; preferences = context.getSharedPreferences("pairing", Context.MODE_PRIVATE); identity = new AdbIdentity(context);
        adb = new AbsAdbConnectionManager() {
            {
                setApi(Build.VERSION.SDK_INT); setTimeout(8, TimeUnit.SECONDS);
                try { java.security.Security.insertProviderAt(new org.conscrypt.OpenSSLProvider(), 1); } catch (Exception ignored) { }
            }
            @Override protected PrivateKey getPrivateKey() { try { return identity.privateKey(); } catch (Exception error) { throw new IllegalStateException(error); } }
            @Override protected Certificate getCertificate() { try { return identity.certificate(); } catch (Exception error) { throw new IllegalStateException(error); } }
            @Override protected String getDeviceName() { return "dsh-whale-controller"; }
        };
    }

    public boolean enabled() { return preferences.getBoolean("shellEnabled", false); }
    public void setEnabled(boolean value) { preferences.edit().putBoolean("shellEnabled", value).apply(); if (!value) cancel(); }
    public String backend() { return preferences.getString("shellBackend", "app"); }
    public void setBackend(String value) { if (!value.matches("app|shizuku|root|adb")) throw new IllegalArgumentException("UNKNOWN_SHELL_BACKEND"); preferences.edit().putString("shellBackend", value).apply(); cancel(); }

    public JSONObject status() {
        try {
            return new JSONObject().put("enabled", enabled()).put("backend", backend()).put("sui", Sui.isSui()).put("shizukuRunning", shizukuRunning()).put("shizukuGranted", shizukuGranted())
                    .put("shizukuUid", shizukuGranted() ? Shizuku.getUid() : -1).put("adbPaired", preferences.getBoolean("adbPaired", false)).put("adbConnected", adb.isConnected());
        } catch (Exception impossible) { throw new AssertionError(impossible); }
    }
    private boolean shizukuRunning() { try { return Shizuku.pingBinder(); } catch (Exception error) { return false; } }
    private boolean shizukuGranted() { try { return shizukuRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; } catch (Exception error) { return false; } }
    public boolean privilegedReady() { String backend = backend(); return backend.equals("root") || backend.equals("shizuku") && shizukuGranted() || backend.equals("adb") && preferences.getBoolean("adbPaired", false); }
    public boolean requestShizukuPermission() { if (!shizukuRunning()) return false; try { Shizuku.requestPermission(7311); return true; } catch (Exception error) { return false; } }

    public boolean pairAdb(String code, int manualPort) {
        if (!code.matches("[0-9]{6}")) return false;
        try {
            int port = manualPort > 0 ? manualPort : discover(AdbMdns.SERVICE_TYPE_TLS_PAIRING);
            if (port < 1 || port > 65535) return false;
            boolean paired = adb.pair("127.0.0.1", port, code); if (paired) preferences.edit().putBoolean("adbPaired", true).apply(); return paired;
        } catch (Exception error) { return false; }
    }
    public boolean connectAdb(int manualPort) {
        try {
            boolean connected = manualPort > 0 ? adb.connect("127.0.0.1", manualPort) : adb.autoConnect(context, 8000);
            if (connected) preferences.edit().putInt("adbPort", manualPort).apply(); return connected;
        } catch (Exception error) { return false; }
    }
    private int discover(String type) throws Exception {
        CountDownLatch latch = new CountDownLatch(1); AtomicInteger port = new AtomicInteger();
        AdbMdns mdns = new AdbMdns(context, type, (address, value) -> {
            if (!local(address)) return;
            if (value > 0 && value <= 65535) { port.set(value); latch.countDown(); }
        });
        try { mdns.start(); latch.await(8, TimeUnit.SECONDS); return port.get(); }
        finally { try { mdns.stop(); } catch (Exception ignored) { } }
    }
    private boolean local(InetAddress address) {
        if (address == null) return false;
        if (address.isLoopbackAddress()) return true;
        try { return NetworkInterface.getByInetAddress(address) != null; } catch (Exception error) { return false; }
    }

    public JSONObject execute(JSONObject data) throws Exception {
        if (!enabled()) throw new IllegalArgumentException("ANDROID_SHELL_DISABLED");
        String command = data.getString("command");
        if (command.isEmpty() || command.getBytes(StandardCharsets.UTF_8).length > 2048) throw new IllegalArgumentException("SHELL_COMMAND_LENGTH");
        long timeout = data.optLong("timeoutMs", 30000); if (timeout < 100 || timeout > 60000) throw new IllegalArgumentException("SHELL_TIMEOUT_RANGE");
        String backend = backend();
        if (backend.equals("shizuku") && !shizukuGranted()) throw new IllegalStateException("SHIZUKU_PERMISSION_REQUIRED");
        if (backend.equals("adb") && !preferences.getBoolean("adbPaired", false)) throw new IllegalStateException("ADB_PAIRING_REQUIRED");
        if (backend.equals("adb")) return executeAdb(command, timeout);
        ProcessBuilder builder;
        if (backend.equals("root")) builder = new ProcessBuilder("su", "-c", command);
        else if (backend.equals("app")) builder = new ProcessBuilder("/system/bin/sh", "-c", command);
        else return executeShizuku(command, timeout);
        Process child = builder.start(); process = child;
        try { return executeProcess(child, backend.equals("root") ? 0 : android.os.Process.myUid(), backend, timeout); }
        finally { process = null; }
    }

    private JSONObject executeShizuku(String command, long timeout) throws Exception {
        Process child = shizukuProcess(new String[]{"/system/bin/sh", "-c", command}, null); process = child;
        try { return executeProcess(child, Shizuku.getUid(), Sui.isSui() ? "sui" : "shizuku", timeout); }
        finally { process = null; }
    }

    private Process shizukuProcess(String[] arguments, String[] environment) throws Exception {
        if (!shizukuGranted()) throw new IllegalStateException("SHIZUKU_PERMISSION_REQUIRED");
        Method method = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        method.setAccessible(true); return (Process) method.invoke(null, arguments, environment, null);
    }

    public PrivilegedTransport openAppProcess(String mainClass) throws Exception {
        if (!mainClass.matches("[A-Za-z0-9_.]+")) throw new IllegalArgumentException("INVALID_APP_PROCESS");
        android.content.pm.ApplicationInfo info = context.getApplicationInfo();
        java.util.List<String> paths = new java.util.ArrayList<>(); paths.add(info.sourceDir);
        if (info.splitSourceDirs != null) java.util.Collections.addAll(paths, info.splitSourceDirs);
        String classpath = android.text.TextUtils.join(":", paths), backend = backend();
        if (backend.equals("shizuku")) return new PrivilegedTransport(shizukuProcess(new String[]{"/system/bin/app_process", "/system/bin", mainClass}, new String[]{"CLASSPATH=" + classpath}));
        if (backend.equals("root")) return new PrivilegedTransport(new ProcessBuilder("su", "-c", "CLASSPATH='" + classpath.replace("'", "'\\''") + "' exec /system/bin/app_process /system/bin " + mainClass).start());
        if (backend.equals("adb")) {
            if (!adb.isConnected() && !connectAdb(preferences.getInt("adbPort", 0))) throw new IllegalStateException("ADB_CONNECTION_FAILED");
            return new PrivilegedTransport(adb.openStream("shell:CLASSPATH='" + classpath.replace("'", "'\\''") + "' exec /system/bin/app_process /system/bin " + mainClass));
        }
        throw new IllegalStateException("BACKGROUND_REQUIRES_SHIZUKU_ROOT_OR_ADB");
    }

    private JSONObject executeProcess(Process child, int uid, String backend, long timeout) throws Exception {
        StreamCollector stdout = new StreamCollector(), stderr = new StreamCollector();
        Thread out = stdout.read(child.getInputStream()), err = stderr.read(child.getErrorStream()); out.start(); err.start();
        boolean finished = child.waitFor(timeout, TimeUnit.MILLISECONDS);
        if (!finished) { child.destroy(); if (!child.waitFor(300, TimeUnit.MILLISECONDS)) child.destroyForcibly(); }
        out.join(500); err.join(500);
        return new JSONObject().put("ok", finished && child.exitValue() == 0).put("identity", backend).put("uid", uid)
                .put("exitCode", finished ? child.exitValue() : JSONObject.NULL).put("timedOut", !finished)
                .put("stdout", stdout.text()).put("stderr", stderr.text()).put("truncated", stdout.truncated || stderr.truncated);
    }

    private JSONObject executeAdb(String command, long timeout) throws Exception {
        if (!adb.isConnected()) {
            int port = preferences.getInt("adbPort", 0);
            if (!connectAdb(port)) throw new IllegalStateException("ADB_CONNECTION_FAILED");
        }
        String marker = "__WHALE_" + java.util.UUID.randomUUID().toString().replace("-", "") + "__";
        String wrapped = "({ " + command + "; }) 2>&1; code=$?; printf '\\n" + marker + "%d\\n' \"$code\"";
        AdbStream current = adb.openStream("shell:" + wrapped); stream = current;
        try {
            StreamCollector output = new StreamCollector(); Thread reader = output.read(current.openInputStream()); reader.start();
            long deadline = System.currentTimeMillis() + timeout;
            while (!current.isClosed() && reader.isAlive() && System.currentTimeMillis() < deadline) Thread.sleep(50);
            boolean timedOut = reader.isAlive(); if (timedOut) { current.close(); reader.join(500); }
            Matcher match = Pattern.compile(Pattern.quote(marker) + "([0-9]+)").matcher(output.tail()); int exit = -1;
            if (match.find()) exit = Integer.parseInt(match.group(1));
            String text = output.text().replaceAll(Pattern.quote(marker) + "[0-9]+", "");
            return new JSONObject().put("ok", !timedOut && exit == 0).put("identity", "adb").put("uid", 2000).put("exitCode", exit >= 0 ? exit : JSONObject.NULL)
                    .put("timedOut", timedOut).put("stdout", text).put("stderr", "").put("combinedOutput", true).put("truncated", output.truncated).put("resultUnknown", !timedOut && exit < 0);
        } finally { try { current.close(); } catch (Exception ignored) { } stream = null; }
    }

    public boolean grantSecureSettings() {
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) return true;
        try {
            String command = "pm grant " + context.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
            JSONObject request = new JSONObject().put("command", command).put("timeoutMs", 15000);
            boolean wasEnabled = enabled(); if (!wasEnabled) setEnabled(true);
            execute(request); if (!wasEnabled) setEnabled(false);
        } catch (Exception ignored) { }
        return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    public void cancel() {
        Process child = process; if (child != null) { child.destroy(); child.destroyForcibly(); }
        AdbStream current = stream; if (current != null) try { current.close(); } catch (Exception ignored) { }
    }
    public void close() { cancel(); try { adb.disconnect(); } catch (Exception ignored) { } }

    private static class StreamCollector {
        private final ByteArrayOutputStream first = new ByteArrayOutputStream(), last = new ByteArrayOutputStream();
        private volatile boolean truncated;
        private long total;
        Thread read(InputStream input) {
            Thread thread = new Thread(() -> {
                try {
                    byte[] buffer = new byte[4096]; int read;
                    while ((read = input.read(buffer)) >= 0) {
                        synchronized (this) {
                            total += read;
                            if (first.size() < 65536) {
                                first.write(buffer, 0, Math.min(read, 65536 - first.size()));
                            }
                            truncated = total > 65536;
                            last.write(buffer, 0, read);
                            if (last.size() > 1024) {
                                byte[] bytes = last.toByteArray(); last.reset(); last.write(bytes, bytes.length - 1024, 1024);
                            }
                        }
                    }
                } catch (Exception ignored) { }
            });
            thread.setDaemon(true); return thread;
        }
        synchronized String text() { return new String(first.toByteArray(), StandardCharsets.UTF_8); }
        synchronized String tail() { return new String(last.toByteArray(), StandardCharsets.UTF_8); }
    }
}
