# 测试与验证说明

本文档面向测试人员与开发者，说明 `WeAllGonnaDie` 的自动化测试、专用服务器冒烟脚本与开发环境手动验证方式。

## 环境准备

- Java `25` 及以上（运行 Gradle 或脚本前确保 `JAVA_HOME` 或 `PATH` 指向 Java `25`）
- 专用服务器冒烟脚本需要类 Unix 环境（含 `bash`、`setsid`、`grep`、`pgrep`）

## 构建与自动化 GameTest

在项目根目录执行：

```bash
./gradlew build
```

该命令会依次完成主源码、开发源码与测试源码的编译，自动运行无头 Fabric GameTest，并在全部通过后生成 `build/libs/weallgonnadie-1.0.0.jar`。如果仅需执行 GameTest，可运行：

```bash
./gradlew runGameTest
```

测试类位于 `src/gametest/java/dev/laffey/weallgonnadie/gametest/WeAllGonnaDieGameTests.java`，共包含 `24` 个自定义测试方法，覆盖以下场景：

| 分组 | 覆盖内容 |
| --- | --- |
| 默认配置 | 默认启用且模式为 `death_link`，消息广播默认开启 |
| 连坐死亡模式 | 生存玩家联动死亡、包含冒险模式、豁免创造与旁观模式、无视队友不死图腾且不消耗图腾、受害者自身触发不死图腾时不联动死亡、非致命伤害与生命恢复互不影响 |
| 共享血条模式 | 伤害同步且无递归、药水治疗与食物自然恢复同步、忽略伤害吸收值、受害者触发不死图腾时全员同步至 `1.0` 且存活、致命伤害无视队友不死图腾、豁免创造与旁观模式、新加入玩家同步、切回参与模式同步、全体死亡后分批重生同步、不同最大生命上限裁切安全 |
| 模式切换与禁用 | 从连坐死亡切换至共享血条时按最低生命值统一、关闭模组后两种模式均不干涉 |
| 定制死亡消息 | 连坐死亡模式下摔落死因与生物击杀死因均包含触发玩家与具体死因，且触发者自身保持原版消息；共享血条模式下熔岩死因显示共享血条归零说明、触发玩家与具体死因 |
| 配置与命令 | 合法配置重载、损坏配置文件备份为 `.broken` 并保留内存快照、`/weallgonnadie` 各子命令端到端验证 |

## 专用服务器冒烟验证

项目提供双轮专用服务器冒烟与持久化验证脚本 `scripts/verify-server.sh`。脚本按 `WEALLGONNADIE_JAVA_HOME`、`JAVA_HOME`、`PATH` 的顺序查找 Java `25` 及以上运行时：

```bash
bash scripts/verify-server.sh
```

验证流程分为两轮：

1. **第一轮（全新世界与默认配置）**：清理 `run/world`、`run/config/weallgonnadie.json` 及 `.broken` 备份后启动专用服务器，确认日志输出 `WeAllGonnaDie initialized` 且无 Mixin 或异常报错；执行 `weallgonnadie status` 验证默认 `death_link` 状态；依次切换模式为 `shared_health`、关闭 `broadcastMessages` 并再次查询状态后正常停服。
2. **第二轮（配置持久化验证）**：保留世界与配置重启服务器，确认启动日志正常且无异常；执行 `weallgonnadie status` 验证重启后仍保持 `mode=shared_health` 与 `broadcastMessages=false`；随后正常停服并确认无残留服务器进程。

全部通过时脚本输出 `verify-server: PASS` 并以退出码 `0` 结束。

## 开发环境手动验证

运行开发客户端进入单人世界时，`weallgonnadie-dev` 模块会自动在玩家附近生成 `BotAlice`、`BotBob`、`BotCharlie` 三名测试机器人，并提供无需操作员权限的 `/bot` 命令：

| 命令 | 说明 |
| --- | --- |
| `/bot list` | 列出在线测试机器人、游戏模式、当前生命值与存活状态 |
| `/bot spawn <名称> [模式]` | 生成指定名称与游戏模式的测试机器人（默认为生存模式） |
| `/bot remove <名称>` | 移除指定测试机器人 |
| `/bot gamemode <名称> <模式>` | 切换测试机器人游戏模式 |
| `/bot damage <名称> <数值>` | 对测试机器人造成指定伤害 |
| `/bot heal <名称> <数值>` | 治疗测试机器人指定生命值 |
| `/bot kill <名称>` | 直接击杀测试机器人 |
| `/bot respawn <名称>` | 重生已死亡的测试机器人 |

常用手动检查项：

1. 默认模式下执行 `/bot damage BotAlice 6`，确认其他机器人和玩家生命值不变；执行 `/bot kill BotAlice`，确认生存与冒险模式成员一同死亡。
2. 将某机器人切换为创造模式或旁观模式后重复上述步骤，确认其不受影响且自身死亡不波及他人。
3. 执行 `/weallgonnadie mode shared_health` 后，使用 `/bot damage` 与 `/bot heal` 验证全员生命值同步增减，并验证重生后的生命值同步逻辑。

## 发布包检查

构建完成后，可通过以下命令确认正式 JAR 不包含测试与开发调试代码：

```bash
jar tf build/libs/weallgonnadie-1.0.0.jar
```

输出中应仅包含 `dev/laffey/weallgonnadie/` 下的主模组类与 `mixin/` 类、`fabric.mod.json`、`weallgonnadie.mixins.json` 及许可证文件，不应出现 `dev/laffey/weallgonnadie/dev/` 或 `dev/laffey/weallgonnadie/gametest/`。
