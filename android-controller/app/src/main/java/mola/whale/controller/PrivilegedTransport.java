package mola.whale.controller;

import io.github.muntashirakon.adb.AdbStream;

import java.io.Closeable;
import java.io.InputStream;
import java.io.OutputStream;

public class PrivilegedTransport implements Closeable {
    private final Process process;
    private final AdbStream stream;
    public final InputStream input;
    public final OutputStream output;

    public PrivilegedTransport(Process process) throws Exception { this.process = process; stream = null; input = process.getInputStream(); output = process.getOutputStream(); drain(process.getErrorStream()); }
    public PrivilegedTransport(AdbStream stream) throws Exception { process = null; this.stream = stream; input = stream.openInputStream(); output = stream.openOutputStream(); }
    private void drain(InputStream input) { new Thread(() -> { try { byte[] buffer = new byte[4096]; while (input.read(buffer) >= 0) { } } catch (Exception ignored) { } }).start(); }
    public boolean alive() { return process != null ? process.isAlive() : !stream.isClosed(); }
    @Override public void close() {
        try { output.close(); } catch (Exception ignored) { } try { input.close(); } catch (Exception ignored) { }
        if (process != null) { process.destroy(); process.destroyForcibly(); }
        if (stream != null) try { stream.close(); } catch (Exception ignored) { }
    }
}
