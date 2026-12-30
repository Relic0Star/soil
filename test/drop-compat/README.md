# 掉落物摩擦重定向冲突测试

这个额外的 Forge 测试模组以优先级 1200 接管 `ItemEntity.tick` 中的 `BlockState.getFriction`，高于 Soil 的 900。它计数后转发原始调用。另一个注入点在每次掉落物 tick 开始时核对线程，避免只验证到摩擦回调本身。

测试独立于常规核心回归和发行包。请勿把测试模组放入正式服务器，也不要把此处的测试权限配置用于其他模组。

## 准备与运行

从仓库根目录执行。需要 JDK 17、Node.js 22 或更高版本，以及一份已校验的 Minecraft 1.20.1 / Forge 47.4.32 安装。按[开发说明](../../docs/DEVELOPMENT.md)准备好 `build/` 中的 Soil、安装工具和 `regionforgeprobe.jar`，并确保现有存档审计能够加载 `prismarine-nbt`。以下步骤只编译额外的测试模组。

```powershell
$forge = 'D:/Forge-1.20.1'
node test/drop-compat/check.mjs build $forge
```

将输出的 JAR 路径填入 `$jar`，保留同目录下的校验文件。每次编译使用新的 `.work/drop-compat-*` 目录。测试目录必须尚不存在。

```powershell
$jar = '.work/drop-compat-XXXXXX/soildropcompat.jar'
$test = '.work/drop-compat-server-01'
node test/drop-compat/check.mjs prepare $forge $test $jar
```

新副本保留 `eula=false`。阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，在该副本的 `eula.txt` 中确认。实服测试只绑定本机回环地址，使用随机端口。每次运行使用新的小写编号。

```powershell
node test/drop-compat/check.mjs run $test check01
```

## 通过条件

- 两次启动都必须报告 `Item movement hooks unavailable`。抢占摩擦调用的模组必须实际收到回调。掉落物 tick、摩擦、流体和自定义物品回调均在世界所属线程执行。区域掉落物计数与独立合并计数均为零。
- 四个围栏各有 24 只动物。检查 Forge 事件的实际并发、跨区块移动、每只动物每 tick 恰好一次回调，以及无同区重叠。冲突模式将动物和物品分置在前后两排区块，重启时先加载动物，避免物品把连续的动物批次拆散。
- 流体回调还会缩短苹果寿命、临时替换一部分栈。核对过期事件、流体属性和堆叠上限查询都在世界所属线程。原版合并方法必须成对进入和返回。计时后临时挂载的物品乘客必须在世界所属线程执行更新，测试结束后移除。
- 普通合并仍把 64 个苹果合成 32 堆。重启后的物品年龄必须继续增长。停服后额外核对存档中 96 只动物、32 堆苹果、4 个流体中的苹果和 1 个自定义物品，共 133 个不同的实体 UUID。

完整控制台记录、常规实服结果、Anvil 审计和附加摘要均位于副本的 `test-results/`。示例摘要为 `rf-live-check01-drop-compat.json`。只有最后的附加摘要通过才代表本次冲突测试通过。这个场景只验证指定调用点被更高优先级的重定向占用时的行为。

## 复核已记录的结果

对照 [0.5.9 冲突测试摘要](../../docs/results/v0.5.9/drop-conflict.json) 的 `sha256` 可确认三份 JAR 的版本。该次首启与重启的 `wrongOwner` 和 `regionalDropTicks` 均为 0，动物事件并发峰值 `overlap` 均为 4，存档 `unique` 为 133。复测时采样时长和回调总数可能变化，请按上述通过条件核对。
