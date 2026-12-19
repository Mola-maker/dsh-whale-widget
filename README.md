# dsh-whale-widget

一个用于 Omalauncher 的 DSHarness GitHub Dark / ASCII 风整页 face。鲸娘会根据真实会话事件切换思考、敲代码、调度子代理、等待确认、完成、错误、压缩上下文和休息动画。

## 功能

- `page: -3` 的完整主页，支持选择、新建、发送和停止会话；新建时可浏览 DSH 主机目录并选择项目 `cwd`。
- 默认对话页提供用户气泡、助手正文、思考折叠、工具详情和错误提示；`session/follow` 实时显示正文/思考增量，工作台保留大幅动画、统计、待办和工作日志。
- 会话可导出为完整 Markdown，或包含子代理后代及附件的 ZIP；文件写入 Android `Download` 并打开系统分享面板。
- 通过 DSH Web API 读取 `session/list`、`session/projections` 和 `session/page`，经 `/api/remote.mux` 的 `session/follow` 接收对话增量，并经 `$events` 流接收真实确认和提问。
- 确认卡支持拒绝/允许本次；提问卡支持单选、多选、自填答案和拒绝回答。回执带当前连接的 `clientId`，不会只隐藏本地卡片。
- Android 语音输入、分档触感、消息复制/分享，以及完成、错误和待确认系统通知；通知可在工作台关闭。遵循系统省电模式降低帧率。
- 「手机」页通过原创原生 APK 提供 Android 11+ 编号控件树、本机中文 OCR、按需截图、按 ID/文字/坐标点按与长按、四向滚动、Unicode 输入与提交、返回/主页/最近任务/通知栏、列表收集和人工接管。系统工具包括应用列表与启动、URL、闹钟、计时器、日程、拨号、短信草稿、分享、导航、系统设置、通知、剪贴板、只读日历和诊断。
- 连续 `run` 支持最多 30 步、字面选择器、条件等待、后置检查、可选目标和参数化技能；原生「本轮允许」仅对当前随机任务、同一应用和同类主屏动作有效。Android Shell 可选 App、Shizuku/Sui、Root 或自连 ADB，返回真实 UID、退出码、超时和截断状态，每条命令仍逐次审批。
- Root/Shizuku/ADB 可为 APK 授予 `WRITE_SECURE_SETTINGS`，在用户主动开启后自动恢复本 APK 的无障碍服务并保留其他服务；失败指数退避到 10 分钟。Android 14+ 可通过特权 `app_process` 创建真实后台 Display，以 `b编号` 截图、本机 OCR、文字定位、坐标手势、输入和系统键操作，绝不回退到主屏。
- 固定 SelfCheck Activity 通过真实无障碍执行点击、Unicode 输入、滚动、截图和 OCR，并逐项报告 passed/failed/unknown。手机技能支持脱敏自动草稿、30 天过期、Markdown 导入、审阅收下、文档参考、JSON 回放、手动停用和最近五次结果自动停用。
- 灵动岛/实时活动由真实 Action 事件驱动，无空闲轮询；通知可暂停、继续、停止或打开 APK。Android 16/API 36+ 在系统接口与用户授权可用时请求 Live Update，HyperOS 仅在焦点协议明确允许时附加模板；其他环境降级为标准活动通知，悬浮条始终可独立使用。
- APK 主界面、自检页和悬浮条统一为深海像素卡片；原创 Canvas 大肥鱼按真实服务状态播放待机、工作、待审批、暂停和休息动画，仅页面可见时以 8fps 更新。原生像素按钮具备按压回弹、高光、边框、状态色、成功闪光与轻触感，不额外捆绑字体或位图资源。
- APK 仅监听 `127.0.0.1:38742`，使用随机 256 位配对令牌；变更操作只能在带防截屏的原生界面批准，60 秒过期，模型无法通过 HTTP 自行批准。可选悬浮条提供暂停、继续和停止，「不碰」名单拒绝指定应用的屏幕动作。
- 「应用」页搜索并启动真实 Android / Linux 软件，提供媒体、Wi-Fi、蓝牙、显示和声音控制。
- 「桌面」页打开本机终端、系统监控、文件管理器、配置编辑器和自定义命令。DSH 的远程 Computer Use 只支持 macOS 主机，Linux 页面不会伪装有点击或截图权限。
- 「设置」页通过 Apache-2.0 的 [OAR](https://github.com/botiverse/oar) 统一检测 Agent 后端的真实安装、版本、平台与会话能力，支持搜索、筛选、模型选择、官方安装器、原生登录和一键启动。公共适配层补齐 Omalauncher 精简 PATH，使用 Linux 私有临时目录并检测 proot、IPv4 回环和 `/proc`；CLI 可用、平台经上游验证和真实会话就绪分别显示。DSH 继续使用现有 Owl 对话；其他后端明确在新终端打开 OAR 会话，不伪装成已切入 DSH 对话。
- 「设置」页通过官方 RPC 配置 OpenAI / Anthropic 兼容 Provider、协议、模型、上下文和输出上限；保存单个模型不会删除同 Provider 的其他模型或图像输入能力。API 令牌从密码输入框经证书指纹固定、每进程随机 Bearer 鉴权的本机 HTTPS 通道直达 DSH 凭据库，不进入 Owl 文件、暂存状态、命令行或日志。
- 「子代理」页显示当前会话的真实子会话，支持 continuable 子代理追问、停止、并发/嵌套限制、默认模型限制和新会话 Preset。按 Android 内存、CPU 和省电模式给出本机并发建议，但不限制远程桌面主机使用更高并发。
- Android 历史快照采用 2 秒轮询、单 flight 锁和 30 秒模型目录缓存；`session/follow` 只推送流式草稿，避免每个增量重发完整历史。WebSocket 使用 12 秒读取超时和 3 秒退避，避免假连接与紧密重连。凭据/配对 HTTPS 服务只在设置或手机控制页运行，TLS 握手和请求合计最多 2 个工作线程，超载连接直接关闭而不发送明文响应。
- 使用 DSH Go 鲸娘 `pack.json` 的统一 69×66 画布锚点和逐帧时长，支持随机待机、左右戳一戳、长按挠痒和完成彩蛋。
- GitHub Dark 配色、ASCII 海浪与终端字符、Zpix 中文像素字体和统一触控按钮系统。原创像素深海背景保持文字对比度；规划、编码、研究、审查四类子代理各有 8 帧派生鲸鱼动画，角色与运行状态来自真实 DSH 子会话。
- 21 组动画共 250 张 8 倍最近邻高清帧；安装时从固定上游提交生成，不直接再分发上游素材。
- 启动令牌只保存在本机权限为 `600` 的配置文件中；事件流不会把 Cookie 或 `clientId` 输出给 OWL。

## 安装

需要 Omalauncher 的 Arch Linux 环境，以及 Node.js 24+ 和 npm（DSH 与 OAR 后端管理器使用）：

```bash
pacman -S --needed python python-pillow openssl
git clone https://github.com/Mola-maker/dsh-whale-widget.git
cd dsh-whale-widget
python3 install.py
```

安装器会把 face、桥接器、手机审批策略、字体、高清帧和固定版本的 OAR 后端管理器放入 `~/.config/omalauncher/widgets`。OAR 依赖通过 `npm ci` 安装到 `.dsh-whale/oar`，不会修改各 Agent 后端自己的凭据或全局配置。

### 构建并配对手机控制 APK

也可以直接从 [GitHub Releases](https://github.com/Mola-maker/dsh-whale-widget/releases) 下载已签名的控制 APK，无需本机构建 Android 工程。

需要 JDK 17、Android SDK Platform 35。普通 x86_64 Linux 可直接构建；APK 本身与 CPU 架构无关：

```bash
cd android-controller
./gradlew assembleDebug
cd ..
python3 install.py --apk android-controller/app/build/outputs/apk/debug/app-debug.apk
```

APK 会复制到 `/sdcard/Download/dsh-whale-controller.apk`。用 Android 文件管理器安装并打开「大肥鱼控制桥」，允许通知，开启「大肥鱼控制桥」无障碍服务，再点「启动控制服务」。Android 13+ 侧载应用若显示「受限设置」，需先在系统「应用信息 → 更多」允许受限设置。构建产物不提交到 Git。

1. 在 APK 点「生成 / 轮换配对令牌」并复制。
2. 在 face 的「手机」页粘贴到密码输入框，回车配对。Python 将令牌写入权限 `600` 的 `~/.config/dsh-whale/controller.json`，不进入 Owl、persist 或命令行。
3. 回到手机页开启预览、本机 OCR、暂停、诊断或人工接管，也可提交点按、滑动、文本和导航请求。到 APK 核对完整动作并点「允许一次」；连续计划可额外选「本轮允许」。Widget 与模型请求都不能绕过首次原生审批。
4. 文本可写入指定或当前聚焦的可编辑控件；密码字段默认交还用户。文字已写入但提交不支持时会明确报告，不能重放整个输入。锁屏、`FLAG_SECURE`、系统设置、安装器、控制 APK 自身和「不碰」名单受到限制或明确拒绝。
5. 需要悬浮条时在 APK 主动授权并开启；需要日历时单独授予只读权限。Shell 默认关闭，命令限 2048 UTF-8 字节、100–60000 ms、64 KiB 输出。选择 Shizuku/Sui 后需授予其权限；Root 由 Root 管理器确认；自连 ADB 在无线调试中输入六位配对码与配对端口（可自动发现），再连接不同的连接端口。配对码不保存，ADB 私钥仅存 APK 私有目录。
6. 自动恢复无障碍需先选择 Root/Shizuku/ADB 后端，再点「授权并开启自动恢复无障碍」。后台屏在 Android 14+ 使用同一后端，先通过 `open(app, background:true)` 打开包名，再用 `screen(background:true)` 获取 OCR 与 `b编号`。后台树是 OCR 文字而非完整无障碍树，`gone`、输入回读和应用前台证明不会被伪造。
7. 「紧急停止手机控制」关闭原生服务并取消未执行操作；已完成的点击和文本无法撤销。紧急停止在 DSH 断线时也可用，重新控制前需在 APK 主动启动服务。

远程 DSH 主机不能访问手机的回环地址，工具会明确拒绝；不要把 APK 改绑 `0.0.0.0` 或暴露到局域网。Android 10 及以下不支持本方案的截图，本 APK 最低要求 Android 11。

### 将手机工具接入 DSH MCP

在所用 profile 的 `cordis.patch.yml` 顶层数组追加以下配置；路径按实际安装位置调整。它使用 DSH 0.2.2-rc.5 自带的 `@deepseek-ai/dsh-mcp-client`，无需另装依赖：

```yaml
- insert:
    - id: dsh-whale-phone-mcp
      name: "@deepseek-ai/dsh-mcp-client"
      config:
        serverName: phone
        transport: stdio
        command: python3
        args: [/root/.config/omalauncher/widgets/dsh-whale-bridge.py, mcp-server]
        env:
          DSH_WHALE_NATIVE_CONFIG: /root/.config/dsh-whale/controller.json
        startupTimeoutMs: 15000
        toolCallTimeoutMs: 600000
        closeTimeoutMs: 5000
        failOnStartupError: false
        reconnect: {enabled: true, initialDelayMs: 500, maxDelayMs: 30000, maxAttempts: 10}
    - id: dsh-whale-phone-policy
      name: /root/.config/omalauncher/widgets/dsh-whale-phone-policy.mjs
```

重启 DSH Host 后提供 `apps/open/intent/calendar_list/notify/clipboard/screen/collect/tap/type/scroll/key/tap_xy/run/handoff/android_shell/diagnostics/status/stop`，并保留 `swipe/text` 兼容接口。除状态与紧急停止外，工具先经过 DSH 单次审批，再由 APK 对设备变更逐步审批。请使用允许询问审批的 preset；`danger-full-access` 的 `approval: never` 会拒绝询问，并非自动放行。当前 Step 5 配置仅声明文本输入，因此 MCP 的 `screen` 返回脱敏节点树和截图路径，不把图片强行塞进纯文本模型上下文。

「手机 → PHONE SKILLS」可开关自动起草、从 `/sdcard/Documents` 或 `/sdcard/Download` 导入 UTF-8 `.md`、审阅并收下/拒绝草稿，以及停用/启用技能。五节标题支持中英文；`步骤`中可附带 ```json 代码块提供 1..30 步回放。文本参数使用 `{{参数名}}`，再通过 `run(skill, params)` 调用。纯文档技能只作为模型操作参考。未收下的草稿不能执行，任何技能都不会绕过审批。存储仍兼容旧的 `~/.config/dsh-whale/phone-skills.json` 映射格式。OCR 使用 ML Kit 本机中文识别，识别结果可能发给当前模型；SDK 的隐私及使用统计以 Google ML Kit 条款为准。

## 连接 DSHarness

安装并启动官方 DSH：

```bash
npm install -g @deepseek-ai/dsh
dsh --profile web --no-open
```

复制 `dsh web` 输出的完整地址（包括 `token`），写入 `~/.config/dsh-whale/config.json`：

```json
{"launchUrl":"http://127.0.0.1:3080/?token=..."}
```

```bash
chmod 700 ~/.config/dsh-whale
chmod 600 ~/.config/dsh-whale/config.json
```

模型提供方可直接在 face 的「设置」页配置，也可在 DSH 的 Models 页面管理。Provider 保存到当前 DSH profile；令牌通过密码输入框和本机 HTTPS 凭据通道写入，Owl 用自签名证书的 SHA-256 指纹固定该通道，并用设置进程每次启动生成的随机 Bearer 令牌鉴权。远程 DSH 与远程 Provider 都必须使用 HTTPS，明文 HTTP 只允许 `localhost`、`127.0.0.1` 或 `::1`。没有模型凭据时，页面仍能显示真实会话和错误事件，但模型生成不会运行。

快照、模型目录、Cookie 和 TLS 私钥均只写入权限为 `600` 的本机文件；快照锁避免慢主机上的重复并发请求。证书通过 OpenSSL 配置文件生成，不依赖较新的 `req -addext` 参数。

## 使用

- 顶部切换「手机 / 对话 / 工作台 / 应用 / 桌面 / 子代理 / 设置」；「会话」用于选择和新建。新建按钮会浏览 DSH 主机的目录，可在面包屑、当前项目或子目录中选择 `cwd`；对话页可下拉刷新。点会话标题下的模型名称，可切换当前会话使用的提供商与模型。
- 会话标题栏的「导出」支持 Markdown 与 ZIP，使用最长 5 分钟的 Owl 长任务和原子临时文件；单个导出限制为 1 GiB，失败不会留下看似成功的截断文件。完成后文件位于 `/sdcard/Download` 并打开 Android 分享面板。
- 「设置 → 后端」默认只列本机已安装后端，可切换全部或搜索。点卡片读取 OAR 的真实能力与模型目录；支持的后端可通过厂商官方安装器安装，或通过原生流程登录。登录在终端显示设备码或授权 URL，由用户在 Android 浏览器完成，OAR 管理器不转存凭据。DSH 可一键启动并自动安全更新本机连接配置；非 DSH 后端启动的是独立 OAR 终端会话。界面通过原子状态文件区分正在握手、已就绪、启动失败和已退出，不把打开终端当作会话成功。DSH 断线时设置、应用和桌面入口仍可使用。
- 「设置 → API 配置」先填写 Provider、接口地址、协议和模型并保存，再粘贴令牌并按键盘回车直接加密保存。点已有 Provider 的 `edit` 可回填；协议文字可点击循环切换。
- 「子代理」显示当前会话的子会话。只有 `continuable` 类型能追加消息；并发和嵌套设置对新任务生效，模型限制作用于新建顶层会话。DSH 冷恢复会受运行树状态、持久化和并发容量影响，暂时不可用时页面会显示原因。
- 点按鲸娘左右两侧播放不同反应，长按播放挠痒动画。
- 点按思考或工具行展开详情；长按消息打开复制、分享、引用或编辑菜单。
- 草稿为空时点左侧圆点使用 Android 语音输入。生成中仍可发送，消息按 DSH 队列处理；「停止」中断当前轮次。
- 确认和提问来自 Host 的实时事件流。请求可能已被另一个客户端处理，此时重新打开或刷新会话即可。

## 环境与降级

- OAR 管理器启动时保留并补齐 PATH（Node 当前目录、`~/.local/bin` 和 mise shims），默认使用权限 `700` 的 `~/.cache/dsh-whale/tmp` 作为私有临时目录，不把 FIFO、锁、配置或令牌放到 `/sdcard`。`selfcheck` 不读取账号和模型；`probe <id>` 只做真实会话打开/关闭，不发送提示词或请求模型。IPv4 回环和 `/proc` 检查是独立能力，不会因其中一项失败而全局禁用 Pi 等不需要它的后端。
- OAR 的 `available` 只说明本机安装探测通过，不代表已登录、模型请求或工具调用成功；上游平台列表只覆盖 OS，不代表 ARM64/proot 已认证。未安装后端的 ARM64 厂商包、浏览器 OAuth 回跳和各后端嵌套 sandbox 仍需逐项实测。Antigravity/Claude 本机若经过代理守卫，还依赖相应网络接口，适配层不会绕过守卫。
- 非 DSH 会话由打开它的 Omalauncher 终端窗口拥有；`/quit`、Ctrl-C、SIGHUP/SIGTERM 会清理 OAR 会话。这里不是 systemd 服务，不能承诺终端或 proot 被杀后继续存活；当前每次按钮操作都创建新会话，不冒充 attach/resume。
- RPC 按当前安装的 DSH `0.2.2-rc.5` 校验；可选设置命名空间缺失时保留聊天功能并报告错误，不向旧版 DSH 盲目发送不兼容的子代理参数。
- 系统监控优先使用 `btop`，未安装时回退到 `top`。桌面按钮控制 Android 内的 Linux，不会误称为远程主机的点击权限。
- DSH Computer Use 目前仅支持 macOS；Windows/Linux 远程桌面点击不可用时，仍可使用本机终端和 GUI。
- 本机并发建议只是资源提示，DSH 在远程桌面运行时可在「子代理」手动设置更高上限。
- Shizuku/Sui、Root 和自连 ADB 需要相应服务、系统授权或无线调试；不可用时会明确报错，不自动切换后端重放。后台屏需要 Android 14+，其实现依赖特权 `app_process` 和 Android 内部 `ActivityThread`，OEM 限制或未来系统变化可能造成兼容差异；自检中的未运行/失败项目不会算通过。自动恢复只在 APK 进程仍存活时工作，系统强制停止后必须手动重新打开。
- 后台读屏目前是截图+OCR，不等同完整无障碍控件树；后台输入的文字读回和应用前台证据有限。独立快速操作模型、厂商灵动岛、OEM 实时活动和上游完整云端评测不在本驱动内。核心主屏与系统工具不依赖这些可选后端。

## 检查

```bash
cd ~/.config/omalauncher/widgets
owl-check 80-dsh-whale.owl
```

预览写入 `.preview/80-dsh-whale.owl.png`。

## 文件

- `80-dsh-whale.owl`：像素风 face 与交互。
- `dsh-whale-bridge.py`：DSH 登录、会话读取、follow 流式草稿及 prompt/cancel/create 操作；目录选择、Markdown/ZIP 导出、Provider/子代理设置、子会话控制和证书固定的本机 HTTPS 凭据服务。
- `install.py`：下载官方素材、校验字体并生成高清帧，调用角色素材生成器，可将已构建 APK 复制到 Android Download。
- `make_agent_art.py`：原创生成深海背景与 planner/coder/researcher/reviewer 四套 8 帧透明像素动画及 `agent-art.json`。
- `oar-backend/`：固定 `@botiverse/oar` 版本的 Node.js 后端管理器；使用 OAR 统一 API 做本地/账号/模型检测、官方安装、原生登录与真实终端会话，不读取或转存各后端令牌。`host.mjs` 负责 Omalauncher PATH、私有临时目录、proot/回环/`/proc` 自检；`backend.mjs` 另提供无账号/模型读取的 `selfcheck` 与无提示词的 `probe` 会话握手。
- `android-controller/`：Java 原生控制 APK、前台服务与悬浮条、无障碍/OCR/系统 Intent、Root/Shizuku/ADB Shell、后台 Display、自检和原生审批界面；包含 Gradle Wrapper。依赖包括 ML Kit、Shizuku（MIT）、libadb-android（Apache-2.0 选项，传递 spake2-android LGPL-3.0）、Conscrypt（Apache-2.0）和 BouncyCastle（MIT）。
- `dsh-whale-phone-policy.mjs`：只约束 `mcp__phone__*` 的 DSH 单次审批策略。

## 许可与素材

本仓库代码使用 MIT 许可。鲸娘形象及图集来自 [DSH Go](https://github.com/ccch1mneyyy/dsh-Go) / DSH-TUI，不在本仓库 MIT 许可范围内；安装器从上游固定提交下载，使用时需遵守原作者的素材条款。

Zpix 字体由 SolidZORO 发布，安装器从 [官方 Release](https://github.com/SolidZORO/zpix-pixel-font/releases/tag/v3.1.11) 下载并校验 SHA-256。个人项目可免费使用；其他用途请查看其授权条款。
