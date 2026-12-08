# 视频流推荐机制详解

> 对应代码：`src/fork/helpers/videofeed/VideoFeedEngine.kt`（扫描/候选池/发牌）、
> `VideoFeedSignals.kt`（冷却与去重时间戳）、`VideoFeedConfig.kt`（来源与筛选持久化）。
> 相册缩略图条在 `VideoFeedAlbum.kt` + `VideoFeedCell.kt`。
>
> 历史说明：早期版本有 RANDOM/ALGORITHM 双模式（ε-greedy + 行为信号打分），
> 已于本次重构移除，目前**只有随机模式**，本文档描述现行实现。

## 0. 总体架构：全量扫描 → 候选池 → 随机发牌 → 顺序消费

```
本地 DB (MediaDataController.loadMedia, messages_v2)
        │  按 dialog 轮询拉取视频页，直到所有源历史扫完
        ▼
   pool（候选池 LinkedHashMap，key=dialogId:msgId 去重）
        │  refill() 全池 shuffle 后"发牌"
        ▼
   feed（ArrayList，已确定顺序的播放队列）
        │  RecyclerView 从头消费
        ▼
   dropBefore() 丢弃已看项 → watched 标记 → 触发下一次 refill
```

数据源 100% 是本地 `messages_v2` 数据库，不走网络。

### 0.1 常量（`VideoFeedEngine.kt:47-52`）

| 常量 | 值 | 作用 |
|---|---|---|
| `PAGE_SIZE` | 30 | 每个 dialog 每次拉取的视频条数 |
| `MAX_PAGES_PER_REFILL` | 6 | 一次 `pumpPages` 最多向 6 个 dialog 发页请求 |
| `FEED_CHUNK` | 60 | 每次 refill 从池中取出 60 条进 feed |
| `REFILL_THRESHOLD` | 25 | feed 剩余 <25 条时触发 refill |
| `FIRST_DEAL_POOL` | 600 | 首次发牌的池子下限（达到即提前发牌） |
| `FIRST_DEAL_TIMEOUT_MS` | 8000 | 首次发牌的最长等待时间 |

### 0.2 全量扫描 `start()` / `pumpPages()`（L74-139）

- 遍历 `getAllDialogs()`，按来源配置过滤（`sourcesAll` = 所有群/频道，或 `selectedDialogIds`），排除无消息和加密会话；
- 每个 dialog 记录游标 `dialogCursors[id] = Int.MAX_VALUE`（从最新往旧翻页），**dialog 顺序整体 shuffle**；
- `pumpPages()` 用 `scanPos` 轮转扫描，每个 dialog 最多一个在途请求，调 `loadMedia(dialogId, 30, cursor, MEDIA_VIDEOS_ONLY)`；
- 每页回来后游标推进到本页最小 msgId，**已扫完的 dialog 从 `dialogCursors` 移除**——与旧版不同，扫描**不受 pool 大小限制，会持续翻页直到所有源历史耗尽**；
- `isScanning()` = 有在途请求或还有未扫完的源，Activity 据此区分"加载中"和"真的没有视频"。

### 0.3 过滤条件 `accepts()`（入池时执行一次）

| 条件 | 说明 |
|---|---|
| `mo.isVideo() && !mo.isRoundVideo()` | 仅普通视频 |
| 非 `TL_documentEncrypted` | 排除加密文档 |
| 时长区间 | `minDurationSec`/`maxDurationSec`，0 = 不限 |
| 文件大小 | `minSizeMb`/`maxSizeMb`，≤0 不限 |
| 方向 | ANY / PORTRAIT / LANDSCAPE，读 `documentAttributeVideo` |
| 冷却 | `cooldownMs`（默认 30 分钟）内展示过的 `dialogId:msgId` 拒绝 |
| 会话去重 | `watched` 中的 key 拒绝（见 0.5） |

### 0.4 首次发牌：三级触发（L112-128）

重构前的问题：要求"全部源扫完"才发牌 → 大库等待几十秒，且任一 `loadMedia` 卡住会永久挂起。现改为**三级触发，先到先得**：

| 条件 | 说明 |
|---|---|
| `drained` | 所有源历史扫完（pool 覆盖全部视频，随机最充分，首选） |
| `pool ≥ 600` | 池子够大提前发——600 条已跨所有源多个页面，随机性足够 |
| **8 秒超时** | `dealCheckRunnable` 每 500ms 自检，兜底防止请求卡死 |

扫描期间 Activity 显示加载圈（`isScanning()`），不再误显示"暂无视频"；后台继续扫完，pool 持续变大，每次 refill 都对**当前整个 pool**重洗——越刷越"全"。

### 0.5 发牌 `refill()` 与会话去重（L262-301）

1. `reset=true`（reshuffle/重新开始）时把 feed 里仍合规且**未看过**的项放回 pool；
2. pool 按 `getDialogId()` 分组 → **组间、组内全部 `shuffle(rng)`**（纯随机，无任何打分）；
3. **轮询发牌**：依次从每个 dialog 组头部取一条进 chunk 直到 60 条——来源高度混合，不会连续刷同一频道；
4. `watched` 集合：任何展示过的 `dialogId:msgId` 永久标记——`dropBefore` 丢弃时加入，`reshuffle`/`refill(reset)` 回池时跳过。**同一次观看会话内已看视频不会重复推荐**；
5. 跨会话去重靠 `VideoFeedSignals` 的 `seen_` 时间戳（冷却期内拒绝入池）。

### 0.6 消费侧

`feed` 头部顺序播放；`dropBefore(currentPosition - 2)` 丢弃已看项（加入 `watched`）并从 `inFeed` 移除；`onConsumed()` 在 feed <25 时再次 refill + 继续 pump 未扫完的源。

## 1. 相册缩略图条与跳转

- `VideoFeedAlbum.get()`：对 `grouped_id != 0` 的视频，**单条区间 SQL** 查 `messages_v2` 中 `mid ∈ [id-30, id+30]` 的消息（一次 storageQueue 任务，不再逐条 `getMessage` 阻塞——旧实现在全量扫描期间会排队几十秒，表现为"第一次不显示、划走再回来才有"）；
- 只保留 `isVideo() && !isRoundVideo()` 且 `grouped_id` 相同的兄弟，≥2 个才显示；
- 结果按 `account:dialogId:groupId` 缓存（仅正结果），LRU 上限 128；
- 点击/拖动缩略图 → `engine.jumpTo()`：目标已在 feed 则移到当前页之后，不在则插入当前页之后，**只滚一页**（修复了长距离 smoothScroll 的"大转盘"问题）；
- 非视频目标走 `onJump` 打开聊天定位（当前条带只含视频，此分支为兜底）。

## 2. 已知局限与可优化点

1. **首次等待**：大库首次打开最多等 ~8 秒（FIRST_DEAL_TIMEOUT）才开始播放，期间是加载圈；`drained`/`pool≥600` 命中时更早。
2. **内存**：pool 持有全部符合条件的 MessageObject，超大媒体库下内存占用高于旧版（旧版 pool 上限 ~300）。
3. **`seen_` 冷却是唯一跨会话记忆**：30 分钟内看过的不会再出现；更长的"不再推荐"需要重新引入持久化信号。
4. **无个性化**：纯随机，不区分来源质量；若需要"为你推荐"需重新设计打分（旧算法文档可从 git 历史找回）。
5. **相册探测依赖本地库**：兄弟消息不在 `messages_v2`（历史未同步）时条带不显示；可加 server 拉取兜底。
6. **`watched` 只在会话内**：`start()` 时清空；`reshuffle` 后已看项仍不回池，直到重新 start。
