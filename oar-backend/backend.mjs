#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";
import readline from "node:readline/promises";
import { stdin, stdout } from "node:process";
import { defaultRuntimes, orient, promptAndWait } from "@botiverse/oar";
import { prepareHost } from "./host.mjs";

const { host: hostInfo, env: hostEnv } = await prepareHost();
const launchStatusPath = path.join(process.env.HOME || "/tmp", ".cache", "dsh-whale", "oar-launch.json");
const command = process.argv[2] ?? "list";
const runtimeId = process.argv[3] ?? "";

function emit(value) {
  stdout.write(`${JSON.stringify(value)}\n`);
}

function writeLaunchStatus(value) {
  fs.mkdirSync(path.dirname(launchStatusPath), { recursive: true, mode: 0o700 });
  const temporary = `${launchStatusPath}.${process.pid}.tmp`;
  fs.writeFileSync(temporary, `${JSON.stringify(value)}\n`, { mode: 0o600 });
  fs.renameSync(temporary, launchStatusPath);
}

function runtimeFor(id) {
  if (!id) throw new Error("请指定后端 ID");
  return defaultRuntimes.require(id);
}

function errorText(error) {
  return error instanceof Error ? error.message.split("\n")[0].slice(0, 240) : String(error).slice(0, 240);
}

function normalizeModel(model) {
  return {
    id: model.id,
    name: model.displayName ?? model.name ?? model.id,
    provider: model.provider?.id ?? "",
    providerName: model.provider?.displayName ?? model.provider?.id ?? "",
    default: model.default === true,
    disabled: model.disabled != null,
    disabledReason: model.disabled?.reason ?? "",
    efforts: model.effortLevels ?? [],
    defaultEffort: model.defaultEffort ?? "",
  };
}

function normalizeEntry(entry, runtime) {
  const probe = entry.installation ?? {};
  const installation = probe.kind === "ok" ? probe.value : { kind: probe.kind ?? "unknown" };
  const authProbe = entry.auth ?? {};
  const auth = authProbe.kind === "ok" ? authProbe.value : null;
  const modelProbe = entry.models ?? {};
  const models = modelProbe.kind === "ok" && Array.isArray(modelProbe.value) ? modelProbe.value.map(normalizeModel) : [];
  const capabilities = entry.sessionCapabilities ?? {};
  return {
    id: entry.id,
    name: entry.brand?.name ?? entry.id,
    installed: installation.kind === "available",
    status: installation.kind,
    version: installation.version ?? "",
    via: installation.via ?? "",
    reason: installation.reason ?? probe.error?.message ?? probe.reason ?? "",
    requiredVersion: installation.requiredVersion ?? runtime.minVersion ?? "",
    auth: auth?.kind ?? authProbe.kind ?? "unknown",
    authDetail: auth?.detail ?? "",
    configured: auth?.configured ?? [],
    models,
    modelStatus: modelProbe.kind ?? "not_requested",
    modelError: modelProbe.reason ?? modelProbe.detail ?? "",
    canInstall: typeof runtime.install === "function",
    canLogin: typeof runtime.login === "function" && installation.kind === "available",
    installLines: runtime.installLines ?? [],
    platforms: entry.verifiedPlatforms ?? [],
    platformReady: (entry.verifiedPlatforms ?? []).length === 0 ? null : (entry.verifiedPlatforms ?? []).includes(process.platform),
    osVerified: (entry.verifiedPlatforms ?? []).includes(process.platform),
    hostCompatible: installation.kind === "available",
    steer: capabilities.steer ?? null,
    images: capabilities.images ?? null,
    subagents: (capabilities.taskEventTypes ?? []).includes("agent"),
    mcp: capabilities.mcpTransports ?? [],
  };
}

async function scan(id = "", deep = false) {
  const runtimes = id ? [runtimeFor(id)] : defaultRuntimes.list();
  const report = await orient(defaultRuntimes, {
    runtimes: runtimes.map((runtime) => runtime.id),
    depth: deep ? "models" : "local",
    timeoutMs: deep ? 35000 : 20000,
    env: hostEnv,
  });
  const items = report.runtimes.map((entry) => normalizeEntry(entry, defaultRuntimes.require(entry.id)));
  items.sort((a, b) => Number(b.installed) - Number(a.installed) || a.name.localeCompare(b.name));
  return { ok: true, observedAt: report.observedAt, depth: report.depth, host: hostInfo, runtimes: items, count: items.length, installed: items.filter((item) => item.installed).length };
}

async function availableInstallation(runtime) {
  const installation = await runtime.installation?.();
  if (installation?.kind !== "available") {
    throw new Error(installation?.reason ?? `${runtime.brand?.name ?? runtime.id} 尚未安装或不受支持`);
  }
  return installation;
}

async function login() {
  const runtime = runtimeFor(runtimeId);
  if (typeof runtime.login !== "function") throw new Error("此后端没有 OAR 原生登录流程；请使用它自己的 Provider 设置");
  const installation = await availableInstallation(runtime);
  const rl = readline.createInterface({ input: stdin, output: stdout });
  const controller = new AbortController();
  const interrupt = () => controller.abort();
  process.once("SIGINT", interrupt);
  try {
    const result = await runtime.login(installation, {
      signal: controller.signal,
      onEvent(event) {
        if (event.kind === "auth_url") {
          stdout.write(`\n登录地址：${event.url}\n${event.instructions ?? ""}\n`);
        } else if (event.kind === "device_code") {
          stdout.write(`\n验证码：${event.userCode}\n验证地址：${event.verificationUri}\n`);
        } else if (event.kind === "info") {
          stdout.write(`\n${event.message ?? event.detail ?? ""}\n`);
        }
      },
      env: hostEnv,
      async prompt(request) {
        if (request.kind !== "manual_code") throw new Error(`不支持的登录输入：${request.kind}`);
        return await rl.question(`\n${request.message ?? "请粘贴登录代码"}：`);
      },
    }, { openBrowser: false });
    stdout.write(`\n登录结果：${result.kind}${result.detail ? ` · ${result.detail}` : ""}\n`);
    if (result.kind !== "logged_in") process.exitCode = 1;
  } finally {
    process.removeListener("SIGINT", interrupt);
    rl.close();
  }
}

async function install() {
  const runtime = runtimeFor(runtimeId);
  if (typeof runtime.install !== "function") throw new Error("OAR 不提供此后端安装器，请按厂商文档安装");
  const line = process.argv[4] || undefined;
  const plan = await runtime.installPlan(line ? { line } : {});
  for (const step of plan.steps ?? []) stdout.write(`将执行：${step.display ?? [step.command?.program, ...(step.command?.args ?? [])].filter(Boolean).join(" ")}\n`);
  if (plan.kind === "unsupported") throw new Error(plan.detail ?? plan.reason ?? "当前环境无法安装");
  stdout.write("正在使用厂商官方安装器，最多等待 10 分钟…\n");
  const result = await runtime.install({ ...(line ? { line } : {}), timeoutMs: 600000 });
  if (result.output) stdout.write(`${result.output}\n`);
  stdout.write(`安装结果：${result.kind}${result.detail ? ` · ${result.detail}` : ""}\n`);
  if (result.kind !== "installed" && result.kind !== "already_installed") process.exitCode = 1;
}

function printEvent(event) {
  switch (event.kind) {
    case "text_delta":
      if (event.agentPath?.length === 0) stdout.write(event.text ?? "");
      break;
    case "reasoning_delta":
      if (event.agentPath?.length === 0) stdout.write(`\x1b[2m${event.text ?? ""}\x1b[0m`);
      break;
    case "tool_call_started":
      stdout.write(`\n[工具] ${event.tool ?? event.name ?? "call"}\n`);
      break;
    case "tool_call_ended":
      stdout.write(`[工具结束] ${event.result?.isError || event.isError ? "失败" : "完成"}\n`);
      break;
    case "retry":
      stdout.write(`\n[重试] ${event.reason ?? ""}\n`);
      break;
    case "compaction_started":
      stdout.write("\n[正在压缩上下文]\n");
      break;
    case "compaction_ended":
      stdout.write("\n[上下文压缩完成]\n");
      break;
  }
}

async function probe() {
  const runtime = runtimeFor(runtimeId);
  const installation = await availableInstallation(runtime);
  const cwd = path.resolve(process.argv[4] || process.cwd());
  const started = Date.now();
  let session;
  let timer;
  const opening = runtime.session(installation, { cwd, env: hostEnv });
  const deadline = new Promise((_, reject) => {
    timer = setTimeout(() => reject(new Error("会话握手超过 90 秒")), 90000);
  });
  try {
    session = await Promise.race([opening, deadline]);
    emit({ ok: true, runtime: runtime.id, sessionId: session.id, elapsedMs: Date.now() - started, scope: "session_open_dispose_no_prompt" });
  } catch (error) {
    emit({ ok: false, runtime: runtime.id, elapsedMs: Date.now() - started, error: errorText(error), scope: "session_open_dispose_no_prompt" });
    process.exitCode = 1;
  } finally {
    clearTimeout(timer);
    if (session) await session.dispose();
    else void opening.then((lateSession) => lateSession.dispose()).catch(() => {});
  }
}

async function chat() {
  const runtime = runtimeFor(runtimeId);
  const installation = await availableInstallation(runtime);
  const model = process.argv[4] || undefined;
  const cwd = path.resolve(process.argv[5] || process.cwd());
  const request = Number(process.argv[6]) || 0;
  if (!fs.statSync(cwd, { throwIfNoEntry: false })?.isDirectory()) throw new Error(`项目目录不存在：${cwd}`);
  const launch = {
    phase: "starting",
    runtime: runtime.id,
    name: runtime.brand?.name ?? runtime.id,
    model: model ?? "",
    cwd,
    request,
    pid: process.pid,
    startedAt: Math.floor(Date.now() / 1000),
  };
  const updateLaunch = (patch) => {
    Object.assign(launch, patch, { updatedAt: Math.floor(Date.now() / 1000) });
    writeLaunchStatus(launch);
  };
  updateLaunch({ phase: "starting" });
  stdout.write(`正在通过 OAR 启动 ${runtime.brand?.name ?? runtime.id}…\n`);
  let session;
  try {
    session = await runtime.session(installation, { cwd, env: hostEnv, ...(model ? { model } : {}) });
  } catch (error) {
    updateLaunch({ phase: "failed", error: errorText(error) });
    throw error;
  }
  updateLaunch({ phase: "ready", sessionId: session.id, error: "" });
  const rl = readline.createInterface({ input: stdin, output: stdout });
  let disposed = false;
  const dispose = async () => {
    if (disposed) return;
    disposed = true;
    rl.close();
    await session.dispose();
  };
  const interrupt = () => {
    void Promise.resolve(session.abort?.()).finally(dispose);
  };
  process.once("SIGINT", interrupt);
  process.once("SIGTERM", interrupt);
  process.once("SIGHUP", interrupt);
  session.events(printEvent, { coalesceText: true });
  stdout.write(`会话：${session.id}\n目录：${cwd}\n输入 /quit 退出；Ctrl-C 停止当前会话。\n`);
  try {
    while (!disposed) {
      const text = (await rl.question("\nyou> ")).trim();
      if (!text) continue;
      if (text === "/quit" || text === "/exit") break;
      try {
        const result = await promptAndWait(session, text, { timeoutMs: 600000 });
        if ("outcome" in result) {
          stdout.write(`\n[轮次：${result.outcome.kind}]\n`);
          if (result.outcome.kind !== "completed") process.exitCode = 1;
        } else {
          stdout.write(`\n[输入：${result.kind}]\n`);
        }
      } catch (error) {
        stdout.write(`\n[错误] ${errorText(error)}\n`);
      }
    }
  } catch (error) {
    if (!disposed && error?.name !== "ERR_USE_AFTER_CLOSE" && error?.message !== "readline was closed") {
      updateLaunch({ phase: "failed", error: errorText(error) });
      throw error;
    }
  } finally {
    process.removeListener("SIGINT", interrupt);
    process.removeListener("SIGTERM", interrupt);
    process.removeListener("SIGHUP", interrupt);
    try {
      await dispose();
      if (launch.phase !== "failed") updateLaunch({ phase: "exited", endedAt: Math.floor(Date.now() / 1000) });
    } catch (error) {
      updateLaunch({ phase: "failed", error: errorText(error), endedAt: Math.floor(Date.now() / 1000) });
      throw error;
    }
  }
}

try {
  if (command === "list") {
    emit(await scan("", process.argv.includes("--deep")));
  } else if (command === "selfcheck") {
    const report = await scan(runtimeId, false);
    emit({
      ok: report.ok,
      scope: "local_only_no_auth_no_models",
      host: report.host,
      runtimes: report.runtimes.map((item) => ({
        id: item.id,
        name: item.name,
        installed: item.installed,
        status: item.status,
        version: item.version,
        via: item.via,
        reason: item.reason,
        osVerified: item.osVerified,
      })),
    });
  } else if (command === "inspect") {
    const report = await scan(runtimeId, true);
    emit({ ...report, runtime: report.runtimes[0] ?? null });
  } else if (command === "login") {
    await login();
  } else if (command === "install") {
    await install();
  } else if (command === "probe") {
    await probe();
  } else if (command === "chat") {
    await chat();
  } else {
    throw new Error("用法：list [--deep] | selfcheck [id] | inspect <id> | login <id> | install <id> [line] | probe <id> [cwd] | chat <id> [model] [cwd] [request]");
  }
} catch (error) {
  if (command === "list" || command === "selfcheck" || command === "inspect" || command === "probe") {
    emit({ ok: false, error: errorText(error), runtimes: [], count: 0, installed: 0 });
  } else {
    stdout.write(`错误：${errorText(error)}\n`);
    process.exitCode = 1;
  }
}
