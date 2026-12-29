# Soil 0.5.9 开发验证

[开发交接](PROGRESS.md)按构建列出已验证内容和剩余工作。公开发行版仍为 [v0.5.8](https://github.com/Relic0Star/soil/releases/tag/v0.5.8)。开发构建 O 的完整核心计划包含 147 组，另有 5 组附加验证。当前没有生成完整的 0.5.9 发布索引。

- **开发构建 J** 已核验当时的 145 组核心回归和 5 组附加验证。其中两组首次遇到公钥请求超时，复测通过。这些记录只适用于 J。

- [E5 的普通地形实测](SERVER-TESTING.md)和[离线图表](E5.html)使用开发构建 J。三轮 60 人长测从 32 轮研发对照中单独选出，校验命令为 `node tools/FieldResults.mjs --check`。
- [插件及模组互通](../plugin-bridge/INTEROP.md)单独验证。旧的[插件图表](PLUGINS.html)与 [0.1.4 摘要](../plugin-bridge/common-results.json)只覆盖各自记录的版本和场景。
- [0.5.8 核心图表](BENCHMARK.html)和[原始索引](results/v0.5.8/index.json)供查阅旧版结果。各场景负载不同，不能直接推算其他硬件或整合包的玩家容量。

<!-- MEASUREMENTS_BEGIN -->

## 当前构建

开发构建 O 已通过[25 组定向实服测试](results/v0.5.9-o.json)，包括 15 组存储、3 组方块页和 7 组 Forge 兼容场景。已完成的项目见[复核结果](PROGRESS.md#复核结果)。完整测量表需在发布前跑齐全部场景后另行生成。

<!-- MEASUREMENTS_END -->

## 如何复测

按[开发说明](DEVELOPMENT.md)使用独立的 Forge 测试目录。运行中用 `node tools/Results.mjs --partial .work r59o` 核对已完成记录。25 组快照归档后，`node tools/Results.mjs --check-snapshot` 固定核对 `docs/results/v0.5.9-o.json`。完整的 `node tools/Results.mjs --collect .work r59o` 还要求全部测试回执、场景参数和二进制摘要相符。生成完整结果后，才可用 `node tools/Results.mjs --check` 核验相应索引、图表和测量表。
