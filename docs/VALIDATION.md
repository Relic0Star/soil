# RegionForge 0.5.5 开发版验证进度

<!-- MEASUREMENTS_BEGIN -->

本地隔离服已核对 23 组定向用例，完整计划共 132 组。[查看每组结果](results/development-0.5.5.json)。

- 核心测试连续三轮各通过 16,804,379 项断言，5 个 Java API 示例编译通过。[独立时钟回归](../src/test/java/dev/regionforge/core/ClockDrainTest.java)还在 200 个独立 JVM 中分别通过 91 项检查。
- 复现了同步回调突破接收预算、无效维度影响下一项任务、提交遇到严重错误后留下未完成任务、重复通知覆盖首次结果。修复后故障任务不会再次提交。未处理部分恢复原顺序，已关闭的旧批次不能恢复。测试使用合成异常，运行环境本身发生故障时仍要检查存档和日志。
- 实服测试包括普通与独立任务、区域分合、跨维度、方块实体、断线重连、切换运行模式、模拟回调故障，以及空 Forge 和带额外模组的对照。另核对 640 个区块段、Forge 刷怪事件和 Create 与 ModernFix 的启动、保存和重启。
- [实体跟踪调用点](results/development-0.5.4.json)来自 0.5.4，[普通任务队列基准](results/mailbox-052-053.json)来自 0.5.2 和 0.5.3。二者不能推算本版在某一台服务器上的在线人数。

当前模组 SHA-256 为 `8303e4d42bb1e2f3378ffa5afa8dcf804bcde6b6a0318984ee3d56b271cf9403`。整套数据收集完毕后，可运行 `node tools/Results.mjs --check`。

<!-- MEASUREMENTS_END -->
