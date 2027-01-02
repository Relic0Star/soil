# Forge 区块读取回归

本目录只用于测试。交付包和默认测试集都不包含这些模组。所有命令从仓库根目录运行，使用 JDK 17、Node.js 和已校验的 Minecraft 1.20.1 / Forge 47.4.32 安装目录。将下方 `<Forge>` 换成含 `libraries` 的目录。

## 离线检查

完成项目构建后执行以下命令。第二条可单独检查打包后的服务端模组。

```text
node test/read-compat/check.mjs policy <Forge>
node test/read-compat/check.mjs policy <Forge> build/regionforge-1.20.1-0.5.9.jar
```

检查程序在临时目录中编译，从 `build/local-srg.jar` 读取字节码。它模拟 Mixin 0.8.5 在调用处生成的参数保存和跳转，调用真实的 `MixinPolicy.postApply`，不初始化游戏。38 个案例覆盖原始代码、调试信息、无关方法、替换供应器、读回调、分支目标、异常处理区间和方法签名等变化。

## 准备独立测试服

```text
node test/read-compat/check.mjs prepare <Forge>
```

每次都新建 `.work/read-compat-<随机串>`，输出目录记为 `<组目录>`。其中三个独立目录均保留 `eula=false`，包含 `.regionforge-test-only` 标记。准备命令不会启动服务器，也不复制已有世界。若只想编译三个测试 JAR，可将 `prepare` 换为 `build`。

## 运行和核对

阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，仅在要运行的新测试目录中设置 `eula=true`。以下命令依次在回环地址启动三个测试服，每组均正常保存、停服、重启并再测一次。最后一个参数可改为单个组名。重跑请重新准备目录，以保留已有结果。

```text
node test/read-compat/check.mjs run <组目录> all
```

每个模组都会观察一次写入。测试使用 `test-results` 内独立的区域文件，通过原版 `ChunkStorage` 写入 NBT，刷盘关闭后换一个存储实例读取。测试回调只修改探针持有的区块位置对应的带标记数据。各组使用严格兼容模式，未放行任何第三方模组。

| 组名 | 额外的读取注入 | 期望读回的 test_result | 读取回调次数 | parallelReads | chunkDecodes |
| --- | --- | --- | --- | --- | --- |
| `control` | 无 | `original` | 0 | true | 大于 0 |
| `supplier` | `IOWorker.m_223494_` 返回前 | `supplier` | 1 | false | 0 |
| `storage` | `RegionFileStorage.m_63706_` 返回前 | `storage` | 1 | false | 0 |

三组均要求 `writes=1`、`wrongThread=0`、`decodeErrors=0` 和 `independent=true`。其中 `wrongThread` 只统计在 Soil 解码线程上发生的读取回调。读取路径被修改时，服务端保留原版 I/O 任务，关闭并行区块解码及其依赖的预处理。单独修改写入方法仍允许并行解码。

结果位于 `<组目录>/<组名>/test-results/rf-read-<组名>.json`，同目录有两次运行的完整日志。每个 JSON 记录测试模组摘要、配置与两次读取结果。

完成三组后可执行 `node test/read-compat/check.mjs record <组目录>`，核对测试目录内的 JAR 摘要与本次构建，写入全新的 `docs/results/v0.5.9/reads-modified.json`。该文件不包含控制台、地址或存档。核心回归索引生成后，`node test/read-compat/check.mjs check` 仅使用公开结果复核六次启动及核心摘要。
