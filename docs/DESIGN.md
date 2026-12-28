# 架构设计说明

本文档面向开发者与维护者，说明 `WeAllGonnaDie` 的目录结构、模块职责、生命值同步机制与关键注入点。

## 运行形态

- 加载器与版本：Fabric，兼容 Minecraft `26.4` 及以上版本、Java `25` 及以上。
- 部署范围：`fabric.mod.json` 声明 `"environment": "*"`，仅注册服务端与通用 `main` 入口，不拆分客户端源码集。原版客户端可直接连接安装本模组的服务器。
- 源码集划分：
  - `src/main`：正式发布的模组代码、Mixin 与资源文件。
  - `src/gametest`：基于 Fabric GameTest 的自动化测试（模组标识 `weallgonnadie-gametest`），不打入发布包。
  - `src/dev`：仅挂载于开发客户端运行的测试机器人辅助模块（模组标识 `weallgonnadie-dev`），不打入发布包。

## 目录结构

```text
WeAllGonnaDie/
├── build.gradle
├── gradle.properties
├── settings.gradle
├── scripts/
│   └── verify-server.sh
├── src/
│   ├── main/
│   │   ├── java/dev/laffey/weallgonnadie/
│   │   │   ├── WeAllGonnaDie.java
│   │   │   ├── LinkMode.java
│   │   │   ├── WeAllGonnaDieConfig.java
│   │   │   ├── WeAllGonnaDieManager.java
│   │   │   ├── WeAllGonnaDieCommand.java
│   │   │   └── mixin/
│   │   │       ├── LivingEntityMixin.java
│   │   │       ├── PlayerListMixin.java
│   │   │       ├── ServerPlayerGameModeMixin.java
│   │   │       ├── ServerPlayerMixin.java
│   │   │       └── CombatTrackerMixin.java
│   │   └── resources/
│   │       ├── fabric.mod.json
│   │       └── weallgonnadie.mixins.json
│   ├── gametest/
│   │   ├── java/dev/laffey/weallgonnadie/gametest/
│   │   │   └── WeAllGonnaDieGameTests.java
│   │   └── resources/fabric.mod.json
│   └── dev/
│       ├── java/dev/laffey/weallgonnadie/dev/
│       │   ├── WeAllGonnaDieDev.java
│       │   ├── FakeConnection.java
│       │   ├── FakeBotManager.java
│       │   └── BotCommand.java
│       └── resources/fabric.mod.json
└── docs/
    ├── DESIGN.md
    └── TESTING.md
```

## 核心模块职责

| 类名 | 职责 |
| --- | --- |
| `WeAllGonnaDie` | 模组入口。按顺序执行配置加载、管理器初始化与命令注册，并输出启动日志 `WeAllGonnaDie initialized`。 |
| `LinkMode` | 定义工作模式枚举：`DEATH_LINK`（`death_link`，连坐死亡）与 `SHARED_HEALTH`（`shared_health`，共享血条）。 |
| `WeAllGonnaDieConfig` | 管理 `config/weallgonnadie.json` 的读取、类型校验、快照发布与原子写入。加载前使用 `JsonParser` 检查顶层对象与各字段类型；校验失败或解析异常时，将原文件移至 `config/weallgonnadie.json.broken`，保留内存快照并写回有效配置。写入时先落盘到 `.tmp` 临时文件，再执行原子替换（不支持原子移动时回退为常规替换）。 |
| `WeAllGonnaDieManager` | 核心状态机。负责参与资格判断、共享生命值维护、防递归传播、死亡联动，以及玩家进出、重生、模式切换、配置变更时的状态同步。 |
| `WeAllGonnaDieCommand` | 注册需要 `LEVEL_GAMEMASTERS`（等级 `2`）权限的 `/weallgonnadie` 命令树，包括 `status`、`mode`、`set enabled`、`set broadcastMessages`、`reload`。 |

## 核心机制

### 参与资格

仅在线且未断开连接、同时游戏模式为 `GameType.SURVIVAL` 或 `GameType.ADVENTURE` 的玩家计为参与玩家。`CREATIVE` 与 `SPECTATOR` 玩家在两种模式下均被排除在外。

### 生命值变化监听与共享同步

在共享血条模式下，系统维护当前权威共享生命值 `sharedHealth` 与单调递增的版本号 `poolVersion`：

1. **嵌套帧与重入保护**：`beginHealthWatch` 与 `endHealthWatch` 在 `ThreadLocal` 栈中记录每次伤害或治疗调用前的玩家生命值、`poolVersion` 与监听标记，并通过 `IN_FLIGHT_COUNTS` 记录每位玩家当前嵌套层数。只有该玩家最外层监听帧结束时才计算净变化量并传播，避免嵌套调用重复计账。
2. **传播保护**：修改其他玩家生命值或触发联动死亡期间将 `propagating` 置为 `true`，确保不会反向触发二次监听或无限递归。
3. **只同步红心与不死图腾保命**：由于仅比对调用前后的 `getHealth()` 差值，完全被护盾或伤害吸收值抵消的伤害差值为 `0`，不会同步到队友；若玩家受致命伤害但自身触发不死图腾保命，调用返回时其生命值为 `1.0`，系统据此将共享生命值与队友同步至 `1.0` 并保持存活。
4. **上限裁切与受击动画**：同步给其他玩家时，目标生命值限制在 `[0.01, other.getMaxHealth()]` 范围内，避免因最大生命上限不同导致提前死亡。向生命值降低的其他玩家发送 `ClientboundHurtAnimationPacket` 以提示受击反馈。
5. **并发共享值变更**：若某玩家在监听帧执行期间其他玩家修改了 `sharedHealth`（`poolVersion` 发生变化），该玩家最外层帧退出时会同时校准自身生命值。
6. **嵌套致命归零**：若净变化量使 `sharedHealth <= 0`，清空共享生命值并调用 `killAllParticipating(..., includeVictim = true)` 对全体参与玩家执行联动致死。

### 死亡联动与定制死亡消息

无论处于哪种模式，当一名参与玩家触发死亡流程且不处于 `propagating` 状态时：

1. 在 `ServerPlayer.die` 入口处（`beforePlayerDie`）提前捕获触发者的原版死亡消息组件（保留触发玩家名称、具体死因与客户端多语言翻译键），暂存于 `PENDING_DEATH_CAUSES`；在 `die` 返回时清理该记录，避免死亡被取消时残留。
2. 触发 `ServerLivingEntityEvents.AFTER_DEATH` 后，清空 `sharedHealth`，并在 `propagating = true` 保护下记录 `activeLinkedDeathTrigger`、`activeLinkedDeathCause` 与当前模式 `activeLinkedDeathMode`。
3. 遍历在线玩家列表快照，对所有其他存活的参与玩家调用 `other.kill(other.level())`。`LivingEntity.kill` 内部使用带 `BYPASSES_INVULNERABILITY` 标签的 `genericKill` 伤害源，因此天然绕过不死图腾、伤害吸收值与护甲减伤。
4. 联动致死期间，被联动玩家的 `CombatTracker.getDeathMessage` 被替换为包含当前模式说明、触发玩家与原版死因组件的定制消息（触发者自身仍保留原版死因消息）。
5. 联动死亡结束后清理上述上下文状态；若实际波及至少一名其他玩家且 `broadcastMessages` 为 `true`，向全服广播包含起因组件的提示消息。

### 生命周期同步

- **玩家加入**：共享血条模式下，若已有其他存活参与玩家，将新玩家同步至当前共享生命值（若共享值尚为空，先取现有参与玩家最低生命值）；否则以新玩家生命值初始化共享值。
- **玩家离开**：清理该玩家的 `IN_FLIGHT_COUNTS` 记录；若已无其他存活参与玩家，清空共享生命值。
- **玩家重生**：共享血条模式下，若已有其他存活参与玩家，将重生玩家同步至当前共享生命值；否则（例如全体死亡后首位重生），以重生玩家生命值重建共享值。
- **游戏模式切换**：共享血条模式下，从豁免模式切换至参与模式且存活时，按加入逻辑同步；从参与模式切换至豁免模式且再无存活参与玩家时，清空共享生命值。
- **配置变更或重载**：关闭模组或切至连坐死亡模式时清空共享生命值；启用并处于共享血条模式时，取全体存活参与玩家中的最低生命值作为新的共享值并统一同步。

## 事件与 Mixin 清单

### Fabric API 事件

| 事件 | 处理逻辑 |
| --- | --- |
| `ServerLivingEntityEvents.AFTER_DEATH` | 调用 `WeAllGonnaDieManager.onPlayerDeath` 触发死亡联动 |
| `ServerPlayerEvents.AFTER_RESPAWN` | 调用 `WeAllGonnaDieManager.onPlayerRespawn` 同步重生玩家或重建共享值 |
| `ServerLifecycleEvents.SERVER_STOPPED` | 调用 `WeAllGonnaDieManager.resetRuntimeState` 清理运行时状态 |
| `CommandRegistrationCallback.EVENT` | 注册 `/weallgonnadie` 命令树 |

### Mixin 注入点

| Mixin 类 | 目标方法 | 注入位置 | 用途 |
| --- | --- | --- | --- |
| `LivingEntityMixin` | `hurtServer`、`heal`、`healNaturally` | `HEAD`、`RETURN` | 在目标为 `ServerPlayer` 时成对调用 `beginHealthWatch` / `endHealthWatch`（Minecraft `26.4` 中食物自然回血直接调用 `healNaturally`，不经过 `heal`） |
| `PlayerListMixin` | `placeNewPlayer`、`remove` | `TAIL` | 调用 `onPlayerJoin` / `onPlayerLeave` |
| `ServerPlayerGameModeMixin` | `changeGameModeForPlayer` | `HEAD`、`RETURN` | 通过 `ThreadLocal` 栈保存原模式，在返回值表示模式已变更时调用 `onGameModeChanged` |
| `ServerPlayerMixin` | `die` | `HEAD`、`RETURN` | 在死亡入口捕获原版死因消息，并在返回时清理暂存记录 |
| `CombatTrackerMixin` | `getDeathMessage` | `HEAD`（可取消） | 在联动死亡传播期间，将其他参与玩家的死亡消息替换为包含触发者与起因的定制消息 |
