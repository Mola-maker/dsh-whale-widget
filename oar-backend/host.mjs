import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import process from "node:process";
import { randomUUID } from "node:crypto";
import { pathToFileURL } from "node:url";

const fallbackTempDir = path.join(os.homedir(), ".cache", "dsh-whale", "tmp");

async function isDirectory(directory) {
  try {
    return (await fs.promises.stat(directory)).isDirectory();
  } catch {
    return false;
  }
}

async function preparePath() {
  const current = (process.env.PATH ?? "").split(path.delimiter);
  const candidates = [
    path.dirname(process.execPath),
    path.join(os.homedir(), ".local", "bin"),
    path.join(os.homedir(), ".local", "share", "mise", "shims"),
    "/usr/local/bin",
    "/usr/bin",
    "/bin",
  ];
  const available = [];
  for (const candidate of candidates) {
    if (await isDirectory(candidate)) available.push(candidate);
  }
  const entries = [];
  const seen = new Set();
  for (const entry of [...current, ...available]) {
    if (!entry || seen.has(entry)) continue;
    seen.add(entry);
    entries.push(entry);
  }
  const value = entries.join(path.delimiter);
  process.env.PATH = value;
  const ok = entries.some((entry) => entry.length > 0);
  return {
    value,
    check: {
      ok,
      detail: ok ? `PATH 已就绪，共 ${entries.length} 项` : "PATH 没有可用目录",
    },
  };
}

function isNativeTempPath(candidate) {
  if (!path.isAbsolute(candidate)) return false;
  const resolved = path.resolve(candidate);
  return resolved !== "/sdcard" && !resolved.startsWith("/sdcard/");
}

async function removeProbeFile(file) {
  try {
    await fs.promises.unlink(file);
  } catch (error) {
    if (error?.code !== "ENOENT") return false;
  }
  return true;
}

async function verifyTempDirectory(directory) {
  const id = randomUUID();
  const source = path.join(directory, `.host-${id}-source`);
  const renamed = path.join(directory, `.host-${id}-renamed`);
  const link = path.join(directory, `.host-${id}-link`);
  let handle;
  let symlinkSupported = true;
  try {
    handle = await fs.promises.open(source, "wx", 0o600);
    await handle.writeFile("dsh-whale", "utf8");
    await handle.close();
    handle = undefined;
    await fs.promises.rename(source, renamed);
    try {
      await fs.promises.symlink(path.basename(renamed), link);
      if (await fs.promises.readFile(link, "utf8") !== "dsh-whale") symlinkSupported = false;
    } catch {
      symlinkSupported = false;
    }
    return { symlinkSupported };
  } finally {
    if (handle) await handle.close().catch(() => {});
    await Promise.all([source, renamed, link].map(removeProbeFile));
  }
}

async function hasNativeTempParent(candidate) {
  let parent = path.dirname(candidate);
  while (true) {
    try {
      return isNativeTempPath(await fs.promises.realpath(parent));
    } catch (error) {
      if (error?.code !== "ENOENT") return false;
      const next = path.dirname(parent);
      if (next === parent) return false;
      parent = next;
    }
  }
}

async function validateTempDirectory(directory, fallback) {
  if (!isNativeTempPath(directory) || !await hasNativeTempParent(directory)) return { ok: false };
  try {
    await fs.promises.mkdir(directory, { recursive: true, mode: 0o700 });
    let stats = await fs.promises.lstat(directory);
    if (!stats.isDirectory() || stats.isSymbolicLink()) return { ok: false };
    if (typeof process.getuid === "function" && stats.uid !== process.getuid()) return { ok: false };
    const realDirectory = await fs.promises.realpath(directory);
    if (!isNativeTempPath(realDirectory)) return { ok: false };
    if (fallback) {
      await fs.promises.chmod(directory, 0o700);
      stats = await fs.promises.lstat(directory);
    }
    if ((stats.mode & 0o7777) !== 0o700) return { ok: false };
    await fs.promises.access(directory, fs.constants.W_OK | fs.constants.X_OK);
    const probe = await verifyTempDirectory(directory);
    return { ok: true, ...probe };
  } catch {
    return { ok: false };
  }
}

async function prepareTemp() {
  const configured = process.env.TMPDIR ?? "";
  const current = configured.trim() ? configured : "";
  const warnings = [];
  let directory = current || fallbackTempDir;
  let result = current ? await validateTempDirectory(current, false) : { ok: false };
  if (!result.ok) {
    if (current) warnings.push("当前 TMPDIR 不符合私有原生目录要求，已尝试回退目录");
    directory = fallbackTempDir;
    result = await validateTempDirectory(directory, true);
  }
  if (result.ok && result.symlinkSupported === false) {
    warnings.push("临时目录不支持符号链接，相关功能将降级");
  }
  if (!result.ok) warnings.push("私有临时目录验证失败");
  process.env.TMPDIR = directory;
  process.env.OAR_FALLBACK_TEMP_DIR = directory;
  return {
    directory,
    warnings,
    check: {
      ok: result.ok === true,
      detail: result.ok ? "创建、写入和原子重命名验证通过" : "私有临时目录不可用",
    },
  };
}

async function checkLoopbackIpv4() {
  const server = net.createServer();
  const peers = new Set();
  let client;
  server.on("connection", (peer) => {
    peers.add(peer);
    peer.on("close", () => peers.delete(peer));
    peer.on("error", () => {});
  });
  server.on("error", () => {});
  try {
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("回环监听超时")), 3000);
      const onError = (error) => {
        clearTimeout(timer);
        reject(error);
      };
      server.once("error", onError);
      server.listen(0, "127.0.0.1", () => {
        clearTimeout(timer);
        server.off("error", onError);
        resolve();
      });
    });
    const address = server.address();
    if (!address || typeof address === "string") throw new Error("回环地址无效");
    client = net.createConnection({ host: "127.0.0.1", port: address.port });
    client.on("error", () => {});
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("回环连接超时")), 3000);
      const onError = (error) => {
        clearTimeout(timer);
        client.off("connect", onConnect);
        reject(error);
      };
      const onConnect = () => {
        clearTimeout(timer);
        client.off("error", onError);
        resolve();
      };
      client.once("error", onError);
      client.once("connect", onConnect);
    });
    return { ok: true, detail: "IPv4 回环监听、连接与关闭验证通过" };
  } catch {
    return { ok: false, detail: "IPv4 回环监听或连接不可用" };
  } finally {
    client?.destroy();
    for (const peer of peers) peer.destroy();
    if (server.listening) {
      await new Promise((resolve) => {
        const timer = setTimeout(resolve, 3000);
        server.close(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
  }
}

async function readProcStatus() {
  try {
    return await fs.promises.readFile("/proc/self/status", "utf8");
  } catch {
    return "";
  }
}

async function checkProcfs() {
  try {
    const value = await fs.promises.readFile("/proc/self/stat", "utf8");
    if (!value.trim()) throw new Error("procfs 内容为空");
    return { ok: true, detail: "/proc/self/stat 可读" };
  } catch {
    return { ok: false, detail: "/proc/self/stat 不可读" };
  }
}

function statusNumber(status, name) {
  const match = status.match(new RegExp(`^${name}:\\s*(\\d+)$`, "m"));
  return match ? Number(match[1]) : 0;
}

export async function prepareHost() {
  const pathResult = await preparePath();
  const tempResult = await prepareTemp();
  const [loopbackIpv4, procfs, procStatus] = await Promise.all([
    checkLoopbackIpv4(),
    checkProcfs(),
    readProcStatus(),
  ]);
  const kernel = os.release();
  const androidKernel = /android/i.test(kernel);
  const prootLikely = androidKernel && (
    statusNumber(procStatus, "TracerPid") !== 0
    || statusNumber(procStatus, "NoNewPrivs") !== 0
    || statusNumber(procStatus, "Seccomp") !== 0
  );
  const warnings = [...tempResult.warnings];
  if (!pathResult.check.ok) warnings.push("PATH 基本可用性检查失败");
  if (!loopbackIpv4.ok) warnings.push("IPv4 回环不可用；不需要网络的后端仍可运行");
  if (!procfs.ok) warnings.push("procfs 不可用；进程相关信息将降级");
  if (prootLikely) warnings.push("检测到可能的 proot 环境，此结果仅为推断");
  const host = {
    ok: pathResult.check.ok && tempResult.check.ok,
    platform: process.platform,
    arch: process.arch,
    kernel,
    node: process.version,
    androidKernel,
    prootLikely,
    tempDir: tempResult.directory,
    checks: {
      path: pathResult.check,
      temp: tempResult.check,
      loopbackIpv4,
      procfs,
    },
    warnings,
  };
  return {
    host,
    env: {
      TMPDIR: tempResult.directory,
      OAR_FALLBACK_TEMP_DIR: tempResult.directory,
      PATH: pathResult.value,
    },
  };
}

const invokedPath = process.argv[1] ? pathToFileURL(path.resolve(process.argv[1])).href : "";
if (invokedPath === import.meta.url) {
  if (process.argv[2] !== "--check") {
    process.stdout.write(`${JSON.stringify({ ok: false, error: "仅支持 --check 参数" })}\n`);
    process.exitCode = 1;
  } else {
    try {
      const { host } = await prepareHost();
      process.stdout.write(`${JSON.stringify({ ok: true, host })}\n`);
      if (!host.ok) process.exitCode = 1;
    } catch {
      process.stdout.write(`${JSON.stringify({ ok: false, error: "主机环境检查失败" })}\n`);
      process.exitCode = 1;
    }
  }
}
