# dsh-whale-widget

一个用于 Omalauncher 的 DSHarness GitHub Dark / ASCII 风整页 face。鲸娘会根据真实会话事件切换思考、敲代码、调度子代理、等待确认、完成、错误、压缩上下文和休息动画。

## 功能

- `page: -3` 的完整主页，支持选择、新建、发送和停止会话；新建时可浏览 DSH 主机目录并选择项目 `cwd`。
- 默认对话页提供用户气泡、助手正文、思考折叠、工具详情和错误提示；`session/follow` 实时显示正文/思考增量，工作台保留大幅动画、统计、待办和工作日志。
- 会话可导出为完整 Markdown，或包含子代理后代及附件的 ZIP；文件写入 Android `Download` 并打开系统分享面板。
- 通过 DSH Web API 读取 `session/list`、`session/projections` 和 `session/page`，经 `/api/remote.mux` 的 `session/follow` 接收对话增量，并经 `$events` 流接收真实确认和提问。
- 确认卡支持拒绝/允许本次；提问卡支持单选、多选、自填答案和拒绝回答。回执带当前连接的 `clientId`，不会只隐藏本地卡片。
- Android 语音输入、分档触感、消息复制/分享，以及完成、错误和待确认系统通知；通知可在工作台关闭。遵循系统省电模式降低帧率。
- 「应用」页搜索并启动真实 Android / Linux 软件，提供媒体、Wi-Fi、蓝牙、显示和声音控制。
- 「桌面」页打开本机终端、系统监控、文件管理器、配置编辑器和自定义命令。DSH 的远程 Computer Use 只支持 macOS 主机，Linux 页面不会伪装有点击或截图权限。
- 「设置」页通过官方 RPC 配置 OpenAI / Anthropic 兼容 Provider、协议、模型、上下文和输出上限；保存单个模型不会删除同 Provider 的其他模型或图像输入能力。API 令牌从密码输入框经证书指纹固定、每进程随机 Bearer 鉴权的本机 HTTPS 通道直达 DSH 凭据库，不进入 Owl 文件、暂存状态、命令行或日志。
- 「子代理」页显示当前会话的真实子会话，支持 continuable 子代理追问、停止、并发/嵌套限制、默认模型限制和新会话 Preset。按 Android 内存、CPU 和省电模式给出本机并发建议，但不限制远程桌面主机使用更高并发。
- Android 历史快照采用 2 秒轮询、单 flight 锁和 30 秒模型目录缓存；`session/follow` 只推送流式草稿，避免每个增量重发完整历史。WebSocket 使用 12 秒读取超时和 3 秒退避，避免假连接与紧密重连。凭据 HTTPS 服务只在设置页运行，TLS 握手和请求合计最多 2 个工作线程，超载连接直接关闭而不发送明文响应。
- 使用 DSH Go 鲸娘 `pack.json` 的统一 69×66 画布锚点和逐帧时长，支持随机待机、左右戳一戳、长按挠痒和完成彩蛋。
- GitHub Dark 配色、ASCII 海浪与终端字符、Zpix 中文像素字体、直角面板和阶梯波形。
- 21 组动画共 250 张 8 倍最近邻高清帧；安装时从固定上游提交生成，不直接再分发上游素材。
- 启动令牌只保存在本机权限为 `600` 的配置文件中；事件流不会把 Cookie 或 `clientId` 输出给 OWL。

## 安装

需要 Omalauncher 的 Arch Linux 环境：

```bash
pacman -S --needed python python-pillow openssl
git clone https://github.com/Mola-maker/dsh-whale-widget.git
cd dsh-whale-widget
python3 install.py
```

安装器会把 face、桥接器、字体和高清帧放入 `~/.config/omalauncher/widgets`。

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

- 顶部切换「对话 / 工作台 / 应用 / 桌面 / 子代理 / 设置」；「会话」用于选择和新建。新建按钮会浏览 DSH 主机的目录，可在面包屑、当前项目或子目录中选择 `cwd`；对话页可下拉刷新。点会话标题下的模型名称，可切换当前会话使用的提供商与模型。
- 会话标题栏的「导出」支持 Markdown 与 ZIP，使用最长 5 分钟的 Owl 长任务和原子临时文件；单个导出限制为 1 GiB，失败不会留下看似成功的截断文件。完成后文件位于 `/sdcard/Download` 并打开 Android 分享面板。
- 「设置 → API 配置」先填写 Provider、接口地址、协议和模型并保存，再粘贴令牌并按键盘回车直接加密保存。点已有 Provider 的 `edit` 可回填；协议文字可点击循环切换。
- 「子代理」显示当前会话的子会话。只有 `continuable` 类型能追加消息；并发和嵌套设置对新任务生效，模型限制作用于新建顶层会话。DSH 冷恢复会受运行树状态、持久化和并发容量影响，暂时不可用时页面会显示原因。
- 点按鲸娘左右两侧播放不同反应，长按播放挠痒动画。
- 点按思考或工具行展开详情；长按消息打开复制、分享、引用或编辑菜单。
- 草稿为空时点左侧圆点使用 Android 语音输入。生成中仍可发送，消息按 DSH 队列处理；「停止」中断当前轮次。
- 确认和提问来自 Host 的实时事件流。请求可能已被另一个客户端处理，此时重新打开或刷新会话即可。

## 环境与降级

- RPC 按当前安装的 DSH `0.2.2-rc.5` 校验；可选设置命名空间缺失时保留聊天功能并报告错误，不向旧版 DSH 盲目发送不兼容的子代理参数。
- 系统监控优先使用 `btop`，未安装时回退到 `top`。桌面按钮控制 Android 内的 Linux，不会误称为远程主机的点击权限。
- DSH Computer Use 目前仅支持 macOS；Windows/Linux 远程桌面点击不可用时，仍可使用本机终端和 GUI。
- 本机并发建议只是资源提示，DSH 在远程桌面运行时可在「子代理」手动设置更高上限。

## 检查

```bash
cd ~/.config/omalauncher/widgets
owl-check 80-dsh-whale.owl
```

预览写入 `.preview/80-dsh-whale.owl.png`。

## 文件

- `80-dsh-whale.owl`：像素风 face 与交互。
- `dsh-whale-bridge.py`：DSH 登录、会话读取、follow 流式草稿及 prompt/cancel/create 操作；目录选择、Markdown/ZIP 导出、Provider/子代理设置、子会话控制和证书固定的本机 HTTPS 凭据服务。
- `install.py`：下载官方素材、校验字体并生成高清帧。

## 许可与素材

本仓库代码使用 MIT 许可。鲸娘形象及图集来自 [DSH Go](https://github.com/ccch1mneyyy/dsh-Go) / DSH-TUI，不在本仓库 MIT 许可范围内；安装器从上游固定提交下载，使用时需遵守原作者的素材条款。

Zpix 字体由 SolidZORO 发布，安装器从 [官方 Release](https://github.com/SolidZORO/zpix-pixel-font/releases/tag/v3.1.11) 下载并校验 SHA-256。个人项目可免费使用；其他用途请查看其授权条款。
