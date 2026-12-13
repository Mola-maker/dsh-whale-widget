package mola.whale.controller;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {
    private static final int TEXT = Color.rgb(230, 237, 243);
    private static final int MUTED = Color.rgb(139, 148, 158);
    private final Handler handler = new Handler();
    private LinearLayout requests;
    private TextView status;
    private TextView privilegedStatus;
    private String newToken;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().getDecorView().setBackgroundColor(Color.rgb(13, 17, 23));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(36, 42, 36, 42);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);

        TextView title = text("DSH // WHALE CONTROL", 25, TEXT);
        content.addView(title);
        content.addView(text("原生无障碍控制桥\n仅监听 127.0.0.1；不开放局域网，不需要 ADB。\n每次点击、输入、返回或滑动都必须在这里单独批准。", 15, MUTED));
        status = text("正在读取服务状态…", 16, TEXT);
        status.setPadding(0, 30, 0, 20);
        content.addView(status);
        Button toggle = button("启动控制服务");
        toggle.setOnClickListener(view -> {
            try {
                startForegroundService(new Intent(this, ControllerService.class));
                Toast.makeText(this, "控制服务已启动", Toast.LENGTH_SHORT).show();
            } catch (Exception error) {
                Toast.makeText(this, "无法启动服务：" + error.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
            }
        });
        content.addView(toggle);
        Button accessibility = button("开启无障碍权限");
        accessibility.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        content.addView(accessibility);
        Button overlay = button("开启悬浮控制条");
        overlay.setOnClickListener(view -> {
            if (!Settings.canDrawOverlays(this)) startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName())));
            else {
                ControllerService service = ControllerService.instance;
                if (service != null) service.showOverlay();
            }
        });
        content.addView(overlay);
        Button calendar = button("授权只读日历");
        calendar.setOnClickListener(view -> requestPermissions(new String[]{android.Manifest.permission.READ_CALENDAR}, 2));
        content.addView(calendar);
        Button selfCheck = button("运行真实手机控制自检");
        selfCheck.setOnClickListener(view -> new Thread(() -> { org.json.JSONObject result = SelfCheckRunner.run(this); runOnUiThread(() -> Toast.makeText(this, result.optBoolean("ok") ? "自检全部通过" : "自检未全部通过，请在诊断中查看各项原因", Toast.LENGTH_LONG).show()); }).start());
        content.addView(selfCheck);
        Button shell = button("开关 Android Shell");
        shell.setOnClickListener(view -> {
            ControllerService service = ControllerService.instance;
            if (service == null) { Toast.makeText(this, "请先启动控制服务", Toast.LENGTH_SHORT).show(); return; }
            boolean enabled = !service.getServer().getShell().enabled();
            service.getServer().getShell().setEnabled(enabled);
            Toast.makeText(this, (enabled ? "已开启" : "已关闭") + "；每条命令仍需原生确认", Toast.LENGTH_LONG).show();
        });
        content.addView(shell);
        Button backend = button("切换 Shell 后端：App → Shizuku/Sui → Root → ADB");
        backend.setOnClickListener(view -> {
            ControllerService service = ControllerService.instance; if (service == null) return;
            ShellRunner runner = service.getServer().getShell();
            String next = runner.backend().equals("app") ? "shizuku" : runner.backend().equals("shizuku") ? "root" : runner.backend().equals("root") ? "adb" : "app";
            runner.setBackend(next); if (next.equals("shizuku")) runner.requestShizukuPermission();
            Toast.makeText(this, "Shell 后端：" + next + "；身份以每次执行结果为准", Toast.LENGTH_SHORT).show();
        });
        content.addView(backend);
        EditText pairCode = new EditText(this); pairCode.setHint("无线调试六位配对码（不保存）"); pairCode.setTextColor(TEXT); pairCode.setHintTextColor(MUTED); pairCode.setSingleLine(true); content.addView(pairCode);
        EditText pairPort = new EditText(this); pairPort.setHint("配对端口；留空自动发现"); pairPort.setTextColor(TEXT); pairPort.setHintTextColor(MUTED); pairPort.setSingleLine(true); content.addView(pairPort);
        Button adbPair = button("配对本机无线调试 ADB");
        adbPair.setOnClickListener(view -> {
            ControllerService service = ControllerService.instance; if (service == null) return;
            String code = pairCode.getText().toString().trim(); int port = integer(pairPort.getText().toString());
            new Thread(() -> { boolean ok = service.getServer().getShell().pairAdb(code, port); runOnUiThread(() -> { pairCode.setText(""); Toast.makeText(this, ok ? "ADB 配对成功" : "ADB 配对失败，请核对配对码和端口", Toast.LENGTH_LONG).show(); }); }).start();
        });
        content.addView(adbPair);
        EditText connectPort = new EditText(this); connectPort.setHint("连接端口；留空自动发现"); connectPort.setTextColor(TEXT); connectPort.setHintTextColor(MUTED); connectPort.setSingleLine(true); content.addView(connectPort);
        Button adbConnect = button("连接本机 ADB");
        adbConnect.setOnClickListener(view -> {
            ControllerService service = ControllerService.instance; if (service == null) return;
            int port = integer(connectPort.getText().toString());
            new Thread(() -> { boolean ok = service.getServer().getShell().connectAdb(port); runOnUiThread(() -> Toast.makeText(this, ok ? "ADB 已连接" : "ADB 连接失败", Toast.LENGTH_LONG).show()); }).start();
        });
        content.addView(adbConnect);
        Button keeper = button("授权并开启自动恢复无障碍");
        keeper.setOnClickListener(view -> {
            ControllerService service = ControllerService.instance; if (service == null) return;
            new Thread(() -> { boolean ok = service.getServer().getShell().grantSecureSettings(); if (ok) service.getKeeper().setEnabled(true); runOnUiThread(() -> Toast.makeText(this, ok ? "已授权并开启自动恢复" : "未取得权限；请选择 Root/Shizuku/ADB 后端后重试", Toast.LENGTH_LONG).show()); }).start();
        });
        content.addView(keeper);
        privilegedStatus = text("正在读取特权后端状态…", 13, MUTED); content.addView(privilegedStatus);
        EditText blocked = new EditText(this);
        blocked.setHint("不碰的应用包名，例如 com.example.bank"); blocked.setTextColor(TEXT); blocked.setHintTextColor(MUTED); blocked.setSingleLine(true);
        content.addView(blocked);
        Button block = button("加入不碰名单");
        block.setOnClickListener(view -> {
            String pkg = blocked.getText().toString().trim();
            if (!pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) { Toast.makeText(this, "包名格式无效", Toast.LENGTH_SHORT).show(); return; }
            android.content.SharedPreferences prefs = getSharedPreferences("pairing", MODE_PRIVATE);
            String current = prefs.getString("blockedPackages", "");
            if (!java.util.Arrays.asList(current.split("\\n")).contains(pkg)) prefs.edit().putString("blockedPackages", current.isEmpty() ? pkg : current + "\n" + pkg).apply();
            blocked.setText(""); Toast.makeText(this, "已加入；该应用的屏幕动作会被拒绝", Toast.LENGTH_SHORT).show();
        });
        content.addView(block);
        Button unblock = button("清空不碰名单");
        unblock.setOnClickListener(view -> { getSharedPreferences("pairing", MODE_PRIVATE).edit().remove("blockedPackages").apply(); Toast.makeText(this, "不碰名单已清空", Toast.LENGTH_SHORT).show(); });
        content.addView(unblock);
        Button pair = button("生成 / 轮换配对令牌");
        pair.setOnClickListener(view -> {
            ControllerService service = ControllerService.instance;
            if (service == null) { Toast.makeText(this, "请先启动控制服务", Toast.LENGTH_SHORT).show(); return; }
            try {
                newToken = service.getServer().rotateToken();
                Toast.makeText(this, "新令牌已生成，旧令牌已失效", Toast.LENGTH_LONG).show();
            } catch (Exception error) { Toast.makeText(this, "令牌生成失败", Toast.LENGTH_SHORT).show(); }
        });
        content.addView(pair);
        Button copy = button("复制新令牌到剪贴板");
        copy.setOnClickListener(view -> {
            if (newToken == null) { Toast.makeText(this, "请先生成新令牌；已有令牌不可恢复", Toast.LENGTH_SHORT).show(); return; }
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("大肥鱼配对令牌", newToken));
            Toast.makeText(this, "已复制；粘贴到 Widget 后请清空剪贴板", Toast.LENGTH_LONG).show();
        });
        content.addView(copy);
        Button stop = button("紧急停止控制服务");
        stop.setTextColor(Color.rgb(255, 123, 114));
        stop.setOnClickListener(view -> stopService(new Intent(this, ControllerService.class)));
        content.addView(stop);
        content.addView(text("// 待确认操作（操作 60 秒 / 接管 10 分钟过期）", 17, TEXT));
        requests = new LinearLayout(this);
        requests.setOrientation(LinearLayout.VERTICAL);
        content.addView(requests);
        content.addView(text("停止不会撤销已完成的点击或文字。安全窗口、密码框和部分自绘应用可能无法读取或控制。Android 13+ 侧载应用若提示受限设置，请在系统应用信息中允许。", 14, MUTED));
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        view.setLineSpacing(4, 1.1f); view.setPadding(0, 12, 0, 12);
        return view;
    }

    private int integer(String value) { try { return Integer.parseInt(value.trim()); } catch (Exception error) { return 0; } }

    private Button button(String value) {
        Button view = new Button(this);
        view.setText(value); view.setTextColor(TEXT); view.setGravity(Gravity.CENTER);
        view.setMinHeight(120);
        return view;
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (isDestroyed()) return;
            ControllerService service = ControllerService.instance;
            status.setText(getString(R.string.controller_status,
                    service == null ? "[--] 控制服务已停止" : "[ok] 控制服务运行中",
                    WhaleAccessibilityService.instance == null ? "[--] 无障碍未开启" : "[ok] 无障碍已开启"));
            requests.removeAllViews();
            if (service != null) {
                try {
                    privilegedStatus.setText(getString(R.string.privileged_status, service.getServer().getShell().status().toString(), service.getKeeper().status()));
                    List<LocalServer.Action> pending = service.getServer().pending();
                    for (LocalServer.Action action : pending) {
                        String detail = action.kind + " · " + action.data.toString();
                        requests.addView(text(detail, 14, TEXT));
                        LinearLayout row = new LinearLayout(MainActivity.this);
                        Button allow = button(action.kind.equals("handoff") ? "我已完成，继续" : "允许一次");
                        allow.setFilterTouchesWhenObscured(true);
                        allow.setOnClickListener(view -> service.getServer().approve(action.id, true));
                        Button deny = button("拒绝");
                        deny.setOnClickListener(view -> service.getServer().approve(action.id, false));
                        row.addView(allow, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                        row.addView(deny, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                        requests.addView(row);
                        if (!action.data.optString("taskId", "").isEmpty()) {
                            Button task = button("本轮允许 · 同应用同类动作");
                            task.setFilterTouchesWhenObscured(true);
                            task.setOnClickListener(view -> service.getServer().approveForTask(action.id));
                            requests.addView(task);
                        }
                    }
                } catch (Exception error) { status.setText("控制桥状态读取失败，请重启服务"); }
            }
            handler.postDelayed(this, 600);
        }
    };

    @Override protected void onResume() { super.onResume(); if (ControllerService.instance != null) ControllerService.instance.getServer().setVisible(true); handler.removeCallbacks(refresh); handler.post(refresh); }
    @Override protected void onPause() { super.onPause(); if (ControllerService.instance != null) ControllerService.instance.getServer().setVisible(false); handler.removeCallbacks(refresh); }
}
