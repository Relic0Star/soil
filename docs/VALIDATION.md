# RegionForge 0.5.6 开发版验证进度

<!-- MEASUREMENTS_BEGIN -->

隔离服已核对 27 组定向用例，完整计划共 132 组。[逐项结果和测试摘要校验值](results/development-0.5.6.json)。

- 核心测试连续三轮各通过 16,804,458 项断言。[工作线程状态测试](../src/test/java/dev/regionforge/core/WorkerScopeTest.java)在 200 个独立 JVM 中各通过 79 项检查，覆盖嵌套调用、异常退出和线程复用。
- 这次改动限制了并行任务临时状态的可见范围。只有正在执行对应任务的工作线程能读取该状态。嵌套调用结束后恢复外层状态，任务结束后清除引用。
- 实服验证覆盖区域分合、区块缓存、实体和方块任务、漏斗、重连、视野追踪、刷怪与运行模式切换。物理用例中 784 个下落方块全部落定，重启后水、材料和经验球数量保持一致。植物用例有 4,682 次生长前事件，其中 98 次取消，生长后事件 4,584 次。
- 另有空 Forge、额外模组与关闭并行功能的对照。这些是正确性测试。此前的[独立时钟回归](results/development-0.5.5.json)、[实体跟踪回归](results/development-0.5.4.json)和[普通任务队列基准](results/mailbox-052-053.json)都不能推算实际服务器的在线容量。

本版模组 SHA-256 为 `148ed68e385e9242bae9df60f779a10433eff36e6d3775a1b48d724741a82bff`。收集完整测试结果后可执行 `node tools/Results.mjs --check`。

<!-- MEASUREMENTS_END -->
