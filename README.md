# Oleda Lite（欧乐达轻量版）源码

Minecraft Fabric 纯客户端模组 **Oleda Lite**（mod id `oleda`，当前源码版本 `1.13.141-lite`）的公开源代码。

## 目录

- [`1.21.11/`](1.21.11/) — Minecraft 1.21.11（Java 21）
- [`26.2/`](26.2/) — Minecraft 26.2（Java 25）
- [`26.3/`](26.3/) — Minecraft 26.3（Java 25）

三个目录都是独立可构建的 Gradle 工程，分别对应三个游戏版本。各工程使用同一份 Lite 逻辑，仅保留版本相关的接口适配与构建配置差异。

## 构建

进入目标版本目录后执行：

```bash
./gradlew build
```

测试：

```bash
./gradlew test
```

Lite 去掉了内置的第三方 Xaero 地图 jar（`libs/*.jar` 不随源码分发），构建前需自行把以下文件放进对应目录的 `libs/`：

| 版本 | 需要放入 `libs/` 的文件 |
|---|---|
| 1.21.11 | `xaerominimap-26.4.2.jar`、`xaeroworldmap-1.44.2.jar` |
| 26.2 / 26.3 | `xaerominimap-fabric-26.2-26.4.2.jar`、`xaeroworldmap-fabric-26.2-1.44.2.jar` |

> 这些 Xaero 依赖是官方发布的 Fabric 构建，仅作为编译依赖使用，不包含在本仓库中。

## 说明

- 本仓库是 Lite 轻量版源码：保留本地飞行、GTA 转场、`/xtp`、结构索引与 `/xfind` 等；不含标准版的选点界面、设置界面、Modern UI / Arc3D 等模块。
- 仓库不包含构建产物、运行日志、IDE/Gradle 缓存，也不包含加密运行数据包 `worldgen.xfg`、`waypoints.bin`、`waypoints.meta.json` 及其密钥；这些文件本就在发布构建的 `processResources` 中排除，运行时数据由服务器会话按授权下发。测试中需要真实数据包的用例在数据包或密钥缺失时会自动跳过。
- 许可证（来自 `fabric.mod.json`）：`CC0-1.0 AND LGPL-3.0-or-later AND BSD-3-Clause`。第三方组件与字体的许可证见各版本目录下的 `src/main/resources/META-INF/licenses/`、`src/main/resources/BARITONE-LICENSE-LGPL3`、`src/main/resources/assets/oleda/font/` 及相关文件。
- 问题反馈与发布信息请以项目维护者发布为准。
