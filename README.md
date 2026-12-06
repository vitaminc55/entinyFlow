<p align="center">
  <img src="assets/banner.svg" width="100%" alt="entinyFlow" />
</p>

# entinyFlow

基于官方 Telegram 与 Inugram 的独立补丁集，为重度用户而生的 Android 客户端。

[下载](https://github.com/vitaminc55/entinyFlow/releases) · [官网](https://entaytion.is-a.dev/entinygram) · [频道](https://t.me/entinyGram) · [捐赠](https://entaytion.is-a.dev/donate)

## 为什么选择 entinyFlow

大多数 fork 只加一两个小功能。entinyFlow 是一整套**深度定制的使用体验**——所有功能都在 **设置 → entinyFlow** 中分组管理，完整列表见 [FEATURES.md](FEATURES.md)。

### 核心优势

- **隐私保护**：幽灵模式（已读不回执、隐藏在线与正在输入）、已删除消息自动归档、编辑历史可回溯、自毁媒体保存、通话强制走 Telegram 服务器中继隐藏 IP
- **解除限制**：受保护频道的转发/复制/保存一键解锁、设备伪装、受限内容导出、本地反应与本地高级功能
- **entinyFlow 视频流**：抖音式全屏竖滑视频流，自动从你加入的群组和频道混合推荐，可自选来源并按时长、横竖屏、文件大小筛选，支持随机与"为你推荐"两种模式
- **翻译与 AI**：整段对话免费翻译（Google/DeepL/自建 LLM）、语音转文字、自带 AI 服务商卡片管理
- **界面定制**：iOS 风格设计、液态玻璃、悬浮胶囊底栏、Material 3 播放器、全套主题与聊天外观调节
- **插件系统**：内置 QuickJS 插件引擎，支持自定义菜单动作、页面、API 调用，可从插件目录安装或用 SDK 自行开发
- **频道聚合 Feed**：把所有订阅频道合并成一条时间线，支持分类筛选

### 不只是功能堆叠

- 所有新功能默认关闭或保守默认，随时可在设置中还原官方行为
- 补丁化架构：fork 代码独立于上游，每次同步官方更新都不丢功能
- 定期跟进 Telegram 官方版本，享受官方更新的同时保留全部定制

## 文档

| 文档 | 内容 |
| --- | --- |
| [全部功能](FEATURES.md) | 每一项功能的详细说明 |
| [已移除功能](docs/removed.md) | 移除过什么、为什么移除 |
| [构建指南](https://entaytion.is-a.dev/entinygram/build) | 环境准备、编译与签名 |
| [插件 SDK](sdk/docs/README.md) | 插件 API 与开发指南 |
| [文档索引](docs/README.md) | 贡献者指南 |

## 快速开始

正式签名的 APK 在 [Releases](https://github.com/vitaminc55/entinyFlow/releases) 页面直接下载。

```sh
git clone https://github.com/vitaminc55/entinyFlow.git entinyFlow
cd entinyFlow
cargo entiny setup
```

本地构建需要 Git 与 Rust（`cargo entiny` 工具链）。`cargo entiny setup` 会检出上游并按补丁栈准备 `worktree/` 构建目录；在其中修改后用 `cargo entiny export` 重新导出 `patches/`。补丁工作流详见 [patches skill](docs/skills/patches/SKILL.md)。

## 致谢

entinyFlow 基于 [inugram](https://github.com/teidesu/inugram)（[teidesu](https://github.com/teidesu)）与官方 [Telegram for Android](https://github.com/TelegramMessenger/Telegram-Android)。各功能的灵感来源已标注在 [FEATURES.md](FEATURES.md) 中。

## 许可证

补丁集与 fork 代码采用 [MIT 许可证](LICENSE)。构建产物包含 Telegram for Android（GPL-2.0-or-later）及其他第三方组件，遵循其各自许可证。
