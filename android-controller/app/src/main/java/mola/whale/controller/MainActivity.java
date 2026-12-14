package mola.whale.controller;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private LinearLayout requests;
    private TextView status, privilegedStatus, liveStatus;
    private PixelButton liveToggle;
    private PixelWhaleView whale;
    private String newToken, pendingSignature = "";

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        int side = PixelUi.dp(this, 16); content.setPadding(side, PixelUi.dp(this, 18), side, PixelUi.dp(this, 28));
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setBackground(PixelUi.background()); scroll.addView(content); setContentView(scroll);

        LinearLayout hero = PixelUi.card(this, "DSH // WHALE.EXE", PixelUi.CYAN);
        whale = new PixelWhaleView(this); hero.addView(whale, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PixelUi.dp(this, 148)));
        PixelUi.add(hero, PixelUi.title(this, "[ PIXEL OCEAN · LOCAL CONTROL ]", "大肥鱼控制桥"));
        PixelUi.add(hero, PixelUi.text(this, "仅监听 127.0.0.1 · 原生逐步审批\n无障碍 / OCR / 后台屏 / Android Shell", 14, PixelUi.MUTED));
        status = PixelUi.text(this, "正在读取服务状态…", 14, PixelUi.TEXT); PixelUi.add(hero, status, 6); PixelUi.add(content, hero);

        LinearLayout service = PixelUi.card(this, "01 // SERVICE & DISPLAY", PixelUi.BLUE);
        PixelButton start = button("[>] 启动控制服务", PixelUi.GREEN); start.setOnClickListener(view -> {
            try { startForegroundService(new Intent(this, ControllerService.class)); start.flash(); toast("控制服务已启动"); }
            catch (Exception error) { toast("无法启动服务：" + error.getClass().getSimpleName()); }
        }); PixelUi.add(service, start, 8);
        PixelButton accessibility = button("[::] 开启无障碍权限", PixelUi.BLUE); accessibility.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        PixelButton overlay = button("[o] 开启悬浮控制条", PixelUi.PURPLE); overlay.setOnClickListener(view -> {
            if (!Settings.canDrawOverlays(this)) startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName())));
            else { ControllerService instance = ControllerService.instance; if (instance != null) instance.showOverlay(); overlay.flash(); }
        }); PixelUi.addRow(service, accessibility, overlay);
        liveToggle = button("[~] 灵动岛 / 实时活动", PixelUi.CYAN); liveToggle.setOnClickListener(view -> {
            boolean enabled = !LiveActivity.isEnabled(this); ControllerService instance = ControllerService.instance;
            if (instance != null && instance.getLiveActivity() != null) instance.getLiveActivity().setEnabled(enabled);
            else getSharedPreferences("pairing", MODE_PRIVATE).edit().putBoolean("liveActivityEnabled", enabled).apply();
            updateLiveToggle(); liveToggle.flash(); toast(enabled ? "实时活动已开启；仅在实际动作期间显示" : "实时活动已关闭；悬浮条不受影响");
        }); PixelUi.add(service, liveToggle, 8);
        liveStatus = PixelUi.text(this, "正在探测系统与厂商能力…", 12, PixelUi.MUTED); PixelUi.add(service, liveStatus);
        PixelButton liveSettings = button("[>] 通知 / 实时活动设置", PixelUi.CYAN); liveSettings.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; boolean opened = instance != null && instance.getLiveActivity() != null && instance.getLiveActivity().openSettings(this);
            if (!opened) try { startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())); }
            catch (Exception error) { toast("系统没有可用的通知设置页面"); }
        });
        PixelButton calendar = button("[+] 授权只读日历", PixelUi.BLUE); calendar.setOnClickListener(view -> requestPermissions(new String[]{android.Manifest.permission.READ_CALENDAR}, 2)); PixelUi.addRow(service, liveSettings, calendar);
        PixelButton selfCheck = button("[check] 运行真实手机控制自检", PixelUi.GREEN); selfCheck.setOnClickListener(view -> {
            selfCheck.setEnabled(false); new Thread(() -> { org.json.JSONObject result = SelfCheckRunner.run(this); runOnUiThread(() -> { selfCheck.setEnabled(true); selfCheck.flash(); toast(result.optBoolean("ok") ? "自检全部通过" : "自检未全部通过，请查看诊断各项原因"); }); }).start();
        }); PixelUi.add(service, selfCheck, 8); PixelUi.add(content, service, 10);

        LinearLayout privileged = PixelUi.card(this, "02 // PRIVILEGED BACKENDS", PixelUi.YELLOW);
        PixelButton shell = button("[$] 开关 Android Shell", PixelUi.YELLOW); shell.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; if (instance == null) { toast("请先启动控制服务"); return; }
            boolean enabled = !instance.getServer().getShell().enabled(); instance.getServer().getShell().setEnabled(enabled); shell.flash(); toast((enabled ? "Shell 已开启" : "Shell 已关闭") + "；每条命令仍需原生确认");
        }); PixelUi.add(privileged, shell, 8);
        PixelButton backend = button("[app > shizuku > root > adb] 切换后端", PixelUi.BLUE); backend.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; if (instance == null) return; ShellRunner runner = instance.getServer().getShell();
            String next = runner.backend().equals("app") ? "shizuku" : runner.backend().equals("shizuku") ? "root" : runner.backend().equals("root") ? "adb" : "app";
            runner.setBackend(next); if (next.equals("shizuku")) runner.requestShizukuPermission(); backend.flash(); toast("Shell 后端：" + next + "；身份以执行结果为准");
        }); PixelUi.add(privileged, backend, 8);
        EditText pairCode = PixelUi.input(this, "六位 ADB 配对码（不保存）"), pairPort = PixelUi.input(this, "配对端口；留空自动发现"), connectPort = PixelUi.input(this, "连接端口；留空自动发现");
        PixelUi.add(privileged, pairCode, 8); PixelUi.add(privileged, pairPort, 6);
        PixelButton adbPair = button("[pair] 配对本机无线调试 ADB", PixelUi.PURPLE); adbPair.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; if (instance == null) return; String code = pairCode.getText().toString().trim(); int port = integer(pairPort.getText().toString()); adbPair.setEnabled(false);
            new Thread(() -> { boolean ok = instance.getServer().getShell().pairAdb(code, port); runOnUiThread(() -> { adbPair.setEnabled(true); pairCode.setText(""); if (ok) adbPair.flash(); toast(ok ? "ADB 配对成功" : "ADB 配对失败，请核对配对码和端口"); }); }).start();
        }); PixelUi.add(privileged, adbPair, 8); PixelUi.add(privileged, connectPort, 6);
        PixelButton adbConnect = button("[connect] 连接本机 ADB", PixelUi.PURPLE); adbConnect.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; if (instance == null) return; int port = integer(connectPort.getText().toString()); adbConnect.setEnabled(false);
            new Thread(() -> { boolean ok = instance.getServer().getShell().connectAdb(port); runOnUiThread(() -> { adbConnect.setEnabled(true); if (ok) adbConnect.flash(); toast(ok ? "ADB 已连接" : "ADB 连接失败"); }); }).start();
        }); PixelUi.add(privileged, adbConnect, 8);
        PixelButton keeper = button("[keep] 授权并开启自动恢复无障碍", PixelUi.YELLOW); keeper.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; if (instance == null) return; keeper.setEnabled(false);
            new Thread(() -> { boolean ok = instance.getServer().getShell().grantSecureSettings(); if (ok) instance.getKeeper().setEnabled(true); runOnUiThread(() -> { keeper.setEnabled(true); if (ok) keeper.flash(); toast(ok ? "已授权并开启自动恢复" : "未取得权限；请选择 Root/Shizuku/ADB 后重试"); }); }).start();
        }); PixelUi.add(privileged, keeper, 8);
        privilegedStatus = PixelUi.text(this, "正在读取特权后端状态…", 12, PixelUi.MUTED); PixelUi.add(privileged, privilegedStatus); PixelUi.add(content, privileged, 10);

        LinearLayout security = PixelUi.card(this, "03 // SAFETY & PAIRING", PixelUi.GREEN);
        EditText blocked = PixelUi.input(this, "不碰的应用包名，例如 com.example.bank"); PixelUi.add(security, blocked, 8);
        PixelButton block = button("[+] 加入不碰名单", PixelUi.YELLOW); block.setOnClickListener(view -> {
            String pkg = blocked.getText().toString().trim(); if (!pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) { toast("包名格式无效"); return; }
            android.content.SharedPreferences prefs = getSharedPreferences("pairing", MODE_PRIVATE); String current = prefs.getString("blockedPackages", "");
            if (!java.util.Arrays.asList(current.split("\\n")).contains(pkg)) prefs.edit().putString("blockedPackages", current.isEmpty() ? pkg : current + "\n" + pkg).apply();
            blocked.setText(""); block.flash(); toast("已加入；该应用的屏幕动作会被拒绝");
        });
        PixelButton unblock = button("[x] 清空不碰名单", PixelUi.RED); unblock.setOnClickListener(view -> { getSharedPreferences("pairing", MODE_PRIVATE).edit().remove("blockedPackages").apply(); unblock.flash(); toast("不碰名单已清空"); }); PixelUi.addRow(security, block, unblock);
        PixelButton pair = button("[key] 生成 / 轮换配对令牌", PixelUi.GREEN); pair.setOnClickListener(view -> {
            ControllerService instance = ControllerService.instance; if (instance == null) { toast("请先启动控制服务"); return; }
            try { newToken = instance.getServer().rotateToken(); pair.flash(); toast("新令牌已生成，旧令牌已失效"); } catch (Exception error) { toast("令牌生成失败"); }
        });
        PixelButton copy = button("[copy] 复制新令牌", PixelUi.BLUE); copy.setOnClickListener(view -> {
            if (newToken == null) { toast("请先生成新令牌；已有令牌不可恢复"); return; }
            ClipboardManager clipboard = getSystemService(ClipboardManager.class); clipboard.setPrimaryClip(ClipData.newPlainText("大肥鱼配对令牌", newToken)); copy.flash(); toast("已复制；粘贴到 Widget 后请清空剪贴板");
        }); PixelUi.addRow(security, pair, copy); PixelUi.add(content, security, 10);

        LinearLayout approval = PixelUi.card(this, "04 // APPROVAL QUEUE", PixelUi.PURPLE);
        PixelUi.add(approval, PixelUi.text(this, "操作 60 秒过期 · 人工接管 10 分钟\n允许一次 / 本轮允许 / 拒绝", 12, PixelUi.MUTED));
        requests = new LinearLayout(this); requests.setOrientation(LinearLayout.VERTICAL); PixelUi.add(approval, requests, 4); PixelUi.add(content, approval, 10);
        PixelButton stop = button("[STOP] 紧急停止控制服务", PixelUi.RED); stop.setOnClickListener(view -> { stop.flash(); stopService(new Intent(this, ControllerService.class)); }); PixelUi.add(content, stop, 12);
        PixelUi.add(content, PixelUi.text(this, "停止不会撤销已完成的点击或文字。安全窗口、密码框和部分自绘应用可能无法读取或控制。侧载应用如遇受限设置，请在系统应用信息中允许。", 12, PixelUi.MUTED), 8);
        updateLiveToggle(); if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    private PixelButton button(String value, int tone) { return PixelUi.button(this, value, tone); }
    private int integer(String value) { try { return Integer.parseInt(value.trim()); } catch (Exception error) { return 0; } }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    private void updateLiveToggle() { if (liveToggle != null) liveToggle.setText(LiveActivity.isEnabled(this) ? "[on] 灵动岛 / 实时活动" : "[off] 灵动岛 / 实时活动"); }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (isDestroyed()) return; ControllerService service = ControllerService.instance;
            status.setText(getString(R.string.controller_status, service == null ? "[--] 控制服务已停止" : "[ok] 控制服务运行中", WhaleAccessibilityService.instance == null ? "[--] 无障碍未开启" : "[ok] 无障碍已开启"));
            liveStatus.setText(service == null || service.getLiveActivity() == null ? (LiveActivity.isEnabled(MainActivity.this) ? "[ok] 开关已保存；启动服务后探测能力。\n" : "[--] 实时活动已关闭。\n") + "通知不可用时悬浮条仍可使用。" : service.getLiveActivity().statusText());
            if (service == null) { whale.setMood("sleep"); privilegedStatus.setText("服务离线 · 配置仍保留在本机"); updateRequests(null); }
            else try {
                privilegedStatus.setText(getString(R.string.privileged_status, service.getServer().getShell().status().toString(), service.getKeeper().status()));
                LocalServer.ActivitySnapshot snapshot = service.getServer().activitySnapshot();
                whale.setMood(service.getServer().isPaused() ? "paused" : snapshot != null && snapshot.state.equals("awaiting_approval") ? "waiting" : snapshot != null && snapshot.state.equals("running") ? "working" : "idle");
                updateRequests(service.getServer().pending());
            } catch (Exception error) { status.setText("控制桥状态读取失败，请重启服务"); }
            handler.postDelayed(this, 700);
        }
    };

    private void updateRequests(List<LocalServer.Action> pending) {
        StringBuilder signature = new StringBuilder(); if (pending != null) for (LocalServer.Action action : pending) signature.append(action.id).append(';');
        if (signature.toString().equals(pendingSignature)) return; pendingSignature = signature.toString(); requests.removeAllViews(); if (pending == null) return;
        if (pending.isEmpty()) { PixelUi.add(requests, PixelUi.text(this, "[ idle ] 没有等待确认的操作", 13, PixelUi.MUTED)); return; }
        for (LocalServer.Action action : pending) {
            LinearLayout card = PixelUi.card(this, action.kind.toUpperCase() + " // " + action.id, action.kind.equals("handoff") ? PixelUi.YELLOW : PixelUi.PURPLE);
            PixelUi.add(card, PixelUi.text(this, action.data.toString(), 12, PixelUi.TEXT));
            PixelButton allow = button(action.kind.equals("handoff") ? "[>] 我已完成，继续" : "[check] 允许一次", PixelUi.GREEN), deny = button("[x] 拒绝", PixelUi.RED);
            allow.setFilterTouchesWhenObscured(true); deny.setFilterTouchesWhenObscured(true); ControllerService service = ControllerService.instance;
            allow.setOnClickListener(view -> { allow.flash(); if (service != null) service.getServer().approve(action.id, true); }); deny.setOnClickListener(view -> { if (service != null) service.getServer().approve(action.id, false); }); PixelUi.addRow(card, allow, deny);
            if (!action.data.optString("taskId", "").isEmpty()) {
                PixelButton task = button("[task] 本轮允许 · 同应用同类动作", PixelUi.PURPLE); task.setFilterTouchesWhenObscured(true); task.setOnClickListener(view -> { task.flash(); if (service != null) service.getServer().approveForTask(action.id); }); PixelUi.add(card, task, 8);
            }
            PixelUi.add(requests, card, 8);
        }
    }

    @Override protected void onResume() {
        super.onResume(); updateLiveToggle(); ControllerService service = ControllerService.instance;
        if (service != null) { service.getServer().setVisible(true); if (service.getLiveActivity() != null) service.getLiveActivity().probe(true); }
        pendingSignature = "refresh"; handler.removeCallbacks(refresh); handler.post(refresh);
    }
    @Override protected void onPause() { super.onPause(); if (ControllerService.instance != null) ControllerService.instance.getServer().setVisible(false); handler.removeCallbacks(refresh); }
    @Override protected void onDestroy() { handler.removeCallbacks(refresh); super.onDestroy(); }
}
