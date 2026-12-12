# dsh-whale-widget

一个用于 Omalauncher 的 DSHarness 像素风整页 face。鲸娘会根据真实会话事件切换思考、敲代码、调度子代理、等待确认、完成、错误、压缩上下文和休息动画。

## 功能

- `page: -3` 的完整主页，支持选择、新建、发送和停止会话。
- 通过 DSH Web API 读取 `session/list`、`session/projections` 和 `session/page`。
- 显示模型、工作目录、Token、轮次、步骤、待办及真实工具事件。
- Zpix 中文像素字体、直角面板、扫描线、像素网格和阶梯波形。
- 141 张 8 倍最近邻高清帧；安装时生成，不直接再分发上游素材。
- 启动令牌只保存在本机权限为 `600` 的配置文件中。

## 安装

需要 Omalauncher 的 Arch Linux 环境：

```bash
pacman -S --needed python python-pillow
git clone https://github.com/Mola-maker/dsh-whale-widget.git
cd dsh-whale-widget
python3 install.py
```

安装器会把 face、桥接器、字体和高清帧放入 `~/.config/omalauncher/widgets`。

## 连接 DSHarness

安装并启动官方 DSH：

```bash
npm install -g @deepseek-ai/dsh
dsh web --no-open
```

复制 `dsh web` 输出的完整地址（包括 `token`），写入 `~/.config/dsh-whale/config.json`：

```json
{"launchUrl":"http://127.0.0.1:3080/?token=..."}
```

```bash
chmod 700 ~/.config/dsh-whale
chmod 600 ~/.config/dsh-whale/config.json
```

模型提供方还需在 DSH 的 Models 页面配置，例如 `DEEPSEEK_API_KEY`。没有模型凭据时，页面仍能显示真实会话和错误事件，但模型生成不会运行。

## 检查

```bash
cd ~/.config/omalauncher/widgets
owl-check 80-dsh-whale.owl
```

预览写入 `.preview/80-dsh-whale.owl.png`。

## 文件

- `80-dsh-whale.owl`：像素风 face 与交互。
- `dsh-whale-bridge.py`：DSH 登录、会话读取及 prompt/cancel/create 操作。
- `install.py`：下载官方素材、校验字体并生成高清帧。

## 许可与素材

本仓库代码使用 MIT 许可。鲸娘形象及图集来自 [DSH Go](https://github.com/ccch1mneyyy/dsh-Go) / DSH-TUI，不在本仓库 MIT 许可范围内；安装器从上游固定提交下载，使用时需遵守原作者的素材条款。

Zpix 字体由 SolidZORO 发布，安装器从 [官方 Release](https://github.com/SolidZORO/zpix-pixel-font/releases/tag/v3.1.11) 下载并校验 SHA-256。个人项目可免费使用；其他用途请查看其授权条款。
