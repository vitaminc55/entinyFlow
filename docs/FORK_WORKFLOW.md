# entinyFlow 开发流程

本项目是 entinyGram/android 的 fork。上游链路：

```
stock Telegram (TelegramMessenger/Telegram-Android)
    ↑ inugram 补丁
inugram (teidesu/inugram)
    ↑ entinyGram 补丁
entinyGram/android          ← origin remote，上游
    ↑ 我们的提交
vitaminc55/entinyFlow       ← mine remote，本仓库
```

## 仓库结构

| 目录 | 作用 | 能否手改 |
| --- | --- | --- |
| `src/fork/` | 我们的 Kotlin 代码（视频流、设置页等），symlink 进 `worktree/` | ✅ 直接改 |
| `src/res/` | fork 资源（`strings_inu.xml` 等 10 种语言） | ✅ 直接改 |
| `worktree/` | 补丁栈 git 检出（branch `inugram`，一个补丁一个 commit）+ 本地构建目录 | ✅ 改 stock 代码在这里改 |
| `worktree-pluginless/` | 无插件版独立构建检出 | 由 `cargo entiny setup` 生成 |
| `patches/` + `patches.toml` | 补丁栈导出物（700+ 个 `.patch`） | ❌ 只由 `cargo entiny export` 生成，禁止手改 |
| `tools/entiny/` | Rust 工具链，`cargo entiny <命令>` | ✅ |

remotes：`origin` = `https://github.com/entinyGram/android`，`mine` = `git@github_vitaminc55:vitaminc55/entinyFlow.git`。本地工作分支 `entinyflow` 跟踪 `mine/main`。

## 日常开发

### 1. 写代码

- **改自己的功能** → 直接改 `src/fork/`、`src/res/`。
- **要改 stock/inugram 代码** → 在 `worktree/` 里改，`git add` 指定路径后 `git commit`。补丁 commit message 是大写开头、句号结尾的英文祁使句（与仓库 commit 的 `[area]` 格式不同）。

### 2. 导出补丁（仅在动了 `worktree/` 里的 stock 代码时）

```bash
cargo entiny patch entiny/<名字>.patch   # 给 commit 命名归档
cargo entiny export                       # 重新生成 patches/ + patches.toml
```

### 3. 推送前检查

```bash
cargo entiny checker
cargo entiny check-translations
cargo entiny lint-patches
cargo entiny export --check
```

用户可见的改动要同步：`FEATURES.md` 加一行（下一个空闲 `FE`/`FI` id），`changelogs/unreleased.md` 加中英两条（该文件被 gitignore，是草稿）。

### 4. 本地编译验证（约 10 分钟增量）

```bash
cargo entiny gradle TMessagesProj_App:assembleDebug
adb install worktree-pluginless/TMessagesProj_App/build/outputs/apk/debug/app.apk
```

### 5. 提交与推送

```bash
git commit    # [area] 小写主题 + "- " 片段列表，见 AGENTS.md
git push mine entinyflow:main
```

git 每个变更动作都需要明确批准；push 是单独的批准。

## 上游更新

### A. entinyGram/android 前进（常规）

```bash
git fetch origin
git merge origin/main
# 解冲突：上游优先；我们的 entiny/* 补丁和 src/fork 保留
# 注意删掉上游带进来的 changelogs/、还原我们的 FEATURES.md
cargo entiny export && cargo entiny checker && cargo entiny check-translations && cargo entiny lint-patches
git commit "[merge] sync entinygram"
```

详见 `docs/skills/merge/SKILL.md`。

### B. stock Telegram 发新版（重量级，跟着 entinyGram 走）

```bash
cargo entiny rebase <新 stock 提交>
# 逐个解补丁冲突 → cargo entiny export → cargo entiny setup 重建 worktree
```

详见 `docs/skills/rebase/SKILL.md`。一般等 entinyGram 自己 rebase 完、merge 进 main 后我们走 A 即可。

## 出正式包（GitHub Actions）

Actions → **Build APK** → Run workflow：

| 输入 | 说明 |
| --- | --- |
| `mode` | `release`（仅 GitHub Release）/ `release+tg`（还发 TG 频道，需 TG secrets） |
| `build_arm7` | 附带 32 位 APK（旧设备） |
| `build_plugins` | 附带带插件版 APK |
| `prerelease` | 预发布：不进 GitHub Release，只走 CI 频道 |

流水线：`cargo entiny setup --ci` 全新检出 → 打补丁 → Gradle release 构建 → apksigner 签名 → GitHub Release。首次约 50 分钟，之后有 ccache/Gradle 缓存会快一些。

产物名 `entinyflow-<abi>-<版本>-<日期码>.apk`；版本号 = UTC 日期 + `INU_DAY_STATE`/`INU_TRACK_STATE` 仓库变量自动递增。

已配置：secrets `GOOGLE_SERVICES_JSON`、`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_PASSWORD`；environment `signing`。Telegram 频道 secrets 未配置——upload 步骤会自动跳过。

## 本地 keystore 与签名

- `entinyflow-release.keystore`（仓库根目录，已 gitignore）：release 签名私钥，**务必备份**，丢了无法以同签名更新。
- `KEYSTORE_PASSWORD` = `KEY_PASSWORD`（生成时设定的随机串，见会话记录/密码管理器）。
- CI 用 `apksigner --ks-type PKCS12 --ks-key-alias mrtv`。

## 注意点

- 应用内"检查更新"默认关闭：`UpdateHelper.kt` 仍指向上游 `@entinyGramCI` 频道，自建频道前不要开（会推送包名不同的 entinyGram APK）。要开需：建 bot+频道 → 配 TG secrets/vars → 改 `USERNAME`/`CHANGELOG_URL`。
- `main` 分支是旧基线的历史存档，不再开发；所有工作在 `entinyflow` 分支。
- entinyGram 品牌残留：`ua.entaytion.entinygram` 账号类型、`entaytion.is-a.dev` 链接、plugin market 官方前缀等是功能性/上游引用，保持不变。
