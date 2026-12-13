package mola.whale.controller;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class ShellRunner {
    private final Context context;
    private volatile Process process;

    public ShellRunner(Context context) { this.context = context; }
    public boolean enabled() { return context.getSharedPreferences("pairing", Context.MODE_PRIVATE).getBoolean("shellEnabled", false); }
    public void setEnabled(boolean value) { context.getSharedPreferences("pairing", Context.MODE_PRIVATE).edit().putBoolean("shellEnabled", value).apply(); if (!value) cancel(); }

    public JSONObject execute(JSONObject data) throws Exception {
        if (!enabled()) throw new IllegalArgumentException("ANDROID_SHELL_DISABLED");
        String command = data.getString("command");
        if (command.isEmpty() || command.getBytes(StandardCharsets.UTF_8).length > 2048) throw new IllegalArgumentException("SHELL_COMMAND_LENGTH");
        long timeout = data.optLong("timeoutMs", 30000);
        if (timeout < 100 || timeout > 60000) throw new IllegalArgumentException("SHELL_TIMEOUT_RANGE");
        Process child = new ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(false).start();
        process = child;
        ByteArrayOutputStream stdout = new ByteArrayOutputStream(), stderr = new ByteArrayOutputStream();
        Thread out = reader(child.getInputStream(), stdout), err = reader(child.getErrorStream(), stderr);
        out.start(); err.start();
        boolean finished = child.waitFor(timeout, TimeUnit.MILLISECONDS);
        if (!finished) { child.destroy(); if (!child.waitFor(300, TimeUnit.MILLISECONDS)) child.destroyForcibly(); }
        out.join(500); err.join(500);
        return new JSONObject().put("ok", finished && child.exitValue() == 0).put("identity", "app").put("uid", android.os.Process.myUid())
                .put("exitCode", finished ? child.exitValue() : JSONObject.NULL).put("timedOut", !finished)
                .put("stdout", stdout.toString(StandardCharsets.UTF_8.name())).put("stderr", stderr.toString(StandardCharsets.UTF_8.name()));
    }

    private Thread reader(InputStream input, ByteArrayOutputStream output) {
        return new Thread(() -> {
            try {
                byte[] buffer = new byte[4096]; int read; int total = 0;
                while ((read = input.read(buffer)) >= 0) {
                    if (total < 65536) output.write(buffer, 0, Math.min(read, 65536 - total));
                    total += read;
                }
            } catch (Exception ignored) { }
        });
    }

    public void cancel() { Process child = process; if (child != null) { child.destroy(); child.destroyForcibly(); } }
}
