# Forge 模组接入指南

RegionForge 0.5.9 的公开入口是 `dev.regionforge.api.RegionScheduler` 和 `RegionTask`。目标环境为 Minecraft 1.20.1、Forge 47.4.32、Java 17 专用服。开发时使用 `build/regionforge-1.20.1-0.5.9-dev.jar`，运行时使用无 `-dev` 后缀的重映射成品。不要把 RegionForge 类打进另一个模组的 JAR。

## 与 Bukkit、Spigot 和 Paper 插件通信

安装[可选兼容层](../plugin-bridge/README.md)后，可通过 `dev.soil.api.Soil` 查询在线玩家权限、注册权限来源、收发请求和异步返回区域计算结果。使用 `compileOnly` 引用开发包。详见[权限配置和通信示例](../plugin-bridge/INTEROP.md)以及[可编译的两区域往返测试](../plugin-bridge/test-region/src/check/region/RegionRoundTrip.java)。在区域工作线程中不要直接调用 Bukkit 或访问世界。

## 选择调度方式

每个入口都返回 `RegionTask`。直接接收玩家、实体或方块实体实例的方法只能在服务端主线程调用，包括开发分支的 `planInventory` 和 `planEnergy`。以服务器和维度为参数的入口可从任意线程提交。空间坐标是**区块坐标**，从方块坐标转换可用 `x >> 4`、`z >> 4`，这样也能正确处理负数。

| 方法 | 输入目标 | 执行方式 |
| --- | --- | --- |
| `submit` | 维度、区块 X/Z | 后续服务端刻在主线程取快照，独立的连通区域可并行计算。所有计算完成后按入队次序尝试提交 |
| `submitEntity` | 维度、实体 UUID | 同上，取快照时确定所在区块 |
| `afterEntity` | 当前实体、延迟步数 | 到期后对同一实体实例回调一次，跨区块时跟随移动 |
| `simulateEntity` | 当前实体、步数、不可变初值、纯函数和提交回调 | 按当前区域推进，保留已经发布的状态。若传入服务端玩家，则执行玩家的会话检查 |
| `afterBlockEntity` | 已加载的方块实体、延迟步数 | 在原维度、原区块和原坐标上，只对原实例回调一次 |
| `simulateBlockEntity` | 已加载的方块实体、步数、不可变初值、纯函数和提交回调 | 区域线程只处理数据，服务端主线程重新验证目标后提交 |
| `planInventory` | 方块实体、面、纯函数和提交回调 | 按面读取库存，计算后逐槽复核物品和数量 |
| `planEnergy` | 方块实体、面、纯函数和提交回调 | 按面读取 Forge 能量能力，计算后复核提供者和四项读数 |
| `afterPlayer` | 当前 `ServerPlayer`、延迟步数 | 跟随当前玩家实例的区域时钟推进，到期后在主线程回调一次 |
| `simulatePlayer` | 当前 `ServerPlayer`、步数、初始状态、纯函数和提交回调 | 区域线程只处理不可变状态，提交时校验当前在线实例。跨区或跨维度保留有效进度 |
| `submitIndependent` | 维度、区块 X/Z | 主线程取一次快照，独立时钟执行一次纯计算，在之后的服务端刻尝试提交 |
| `submitIndependentEntity` | 维度、实体 UUID | 同上，提交时重新检查实体实例、维度和所在区块 |
| `simulate` | 维度、区块 X/Z、步数 | 取一次快照，每次本地时钟脉冲最多执行一步，最后一次性尝试提交。步数为 1 至 72,000，状态和结果使用同一种类型 |

普通任务在没有可分离工作、分析器活动、工作线程数为 1 或运行时 `off` 时可以在主线程计算。普通任务有批次屏障，不适合长时间运算。独立任务使用专门的工作线程，未启用时直接返回 `STOPPED`。`safe` 仍可接收独立的纯数据任务。

## 跟随玩家跨区

在 Forge 服务端线程拿到已登录的 `ServerPlayer` 后，可以安排一个游戏内提醒。使用 `current` 读取执行时的世界和位置，避免把最初维度中的可变对象带进回调。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class RegionReminder {
    static RegionTask remind(ServerPlayer player) {
        return RegionScheduler.afterPlayer(player, 40, current ->
            current.sendSystemMessage(Component.literal("当前维度 " +
                current.level().dimension().location())));
    }
}
```

延迟范围是 1 至 72,000 个区域脉冲。目标为每秒 20 步，区域繁忙、相邻单元互斥、区块暂时不可用或主线程繁忙都会推迟回调。该入口以玩家实例为界。传送和跨维度迁移保留已完成的步数，换实例、死亡或断线会使旧任务过期。连接已停止接收消息或已改绑到其他玩家对象时，即使在线名单尚未更新，也不会调用旧会话的回调。回调只处理本次任务，不能假定玩家仍在最初的方块或使用同一件物品。操作库存前要重新检查物品、权限、距离和区块。

Forge 1.20.1 的 `PlayerRespawnEvent` 触发时，新玩家可能已经登记，连接仍指向已移除的同账号旧实例。此时可以给新实例登记 `afterPlayer`、`simulatePlayer` 以及对应的 `afterEntity`、`simulateEntity` 任务。区域线程只处理纯计算。服务端线程确认原连接仍使用同一个网络监听器，且监听器已指向新实例后才会提交。若下一次服务端刻开始复查时仍未完成交接，原任务过期。旧实例的任务不会转给新实例。

玩家定时器只保留在内存中。服务器最多排队 8,192 个，每刻最多处理 512 个到期或失效的条目。单次延迟到期后，回调在服务端线程执行。模式 `off` 会终止等待中的任务，`safe` 保留这类任务。重启后不会补发，不能把它当成持久化交易队列。`regionforge player 玩家名` 显示最近一次绑定的信息，`playerTicks` 只反映区域脉冲数。

## 跨区时继续计算

例如，模组可以按玩家当前的区域时钟计算蓄力。下面的初始能量和每步增量都是数值。模拟期间玩家换维度时，已发布的步数跟随同一个实例。如果玩家退出后重新登录，旧任务无法向新连接提交。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class ChargeExample {
    record Charge(int energy, int gain) {
        Charge advance() { return new Charge(Math.min(1000, energy + gain), gain); }
    }

    static RegionTask start(ServerPlayer player) {
        return RegionScheduler.simulatePlayer(player, 80, new Charge(0, 4),
            Charge::advance, (current, charge) -> {
                current.sendSystemMessage(Component.literal("蓄力 " + charge.energy()));
            });
    }
}
```

1. 在主线程准备初始状态。只把数值或不可变值交给区域计算，避免通过闭包引用玩家、世界、物品栈、容器或模组的共享数据。
2. 单步计算应很短。跨区时旧归属下还在计算的一步可能作废并重算。不要在步骤内发包、计费、抽取物品或修改全局计数。调用次数可能多于最终接受的步数。
3. 最终提交在服务端主线程执行，最多一次。要操作物品或授予奖励，必须在提交回调里重新验证玩法条件。需要取消时调用 `RegionTask.cancel()`。不要在游戏线程阻塞等待结果。
4. 可提交 1 至 72,000 步。模拟中的玩家暂时找不到已加载区块时，进度暂停。服务器关闭、玩家换实例或任务完成时释放占用。相同的 UUID 无法继承先前会话的工作。

全服最多同时保留 512 个玩家模拟，与计时任务共用 8,192 个名额和每刻 512 次回调上限，并占用常驻时钟名额。检查 `playerSimulations`、`playerSimulated` 和 `playerSimErrors` 可分别看到未结束的模拟、成功提交数和计算异常数。`playerCallbackErrors` 单独统计玩家计时和模拟在主线程回调时发生的异常。`playerDelivered` 只统计真正开始执行的回调，包含其中抛出异常的回调。`safe` 允许纯数据计算，`off` 或关闭 `player-clocks` 会拒绝该入口。

主线程在检查在线玩家之前确定本轮玩家任务名单。检查玩家、查询区块或执行回调时登记的新任务留到后续轮次交付。同步重入分发逻辑不会提前调用下一项，也不会增加本轮配额。对同一玩家实例和连接嵌套登记时，任务共用会话时钟。登记结束前会再检查剩余名额，超限的请求返回 `OVERLOADED`。

`afterPlayer` 和 `simulatePlayer` 在查询区块后复核会话，最后直接读取玩家当前的区块坐标和世界，避免再次调用可能触发模组回调的位置查询。登记时无法确认有效会话或已加载的目标区块，返回 `UNLOADED`。交付前若位置变动使本次查询失效，但原会话仍有效，则暂缓交付，待重新绑定后再检查。失去原会话的旧任务返回 `STALE`。停用再开启不会恢复旧任务，停用时尚在登记或等待的任务返回 `STOPPED`，已经成功取消的仍返回 `CANCELLED`。玩家移动和最终回调仍由服务端线程处理。

## 跟随普通实体移动

普通实体可以在多次移动后继续已经开始的计算。下面的例子在区域线程上推进一个计数，到期后只有仍在地上的目标才会获得标签。若仅需等待，使用同一示例中的 `remind` 即可。示例特意保持计算简单，生产模组应先评估调度成本。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import net.minecraft.world.entity.Entity;

final class MovingEntityExample {
    record Charge(int units) {
        Charge step() { return new Charge(units + 2); }
    }

    static RegionTask charge(Entity target) {
        return RegionScheduler.simulateEntity(target, 60, new Charge(0),
            Charge::step, (current, state) -> {
                if (state.units() == 120 && current.onGround()) current.addTag("ready");
            });
    }

    static RegionTask remind(Entity target) {
        return RegionScheduler.afterEntity(target, 40, current -> current.addTag("checked"));
    }
}
```

- 两个方法都接受 1 至 72,000 步。提交时必须能找到存活的原实例和已加载区块，否则返回 `UNLOADED`。框架不会为了任务强制加载区块。
- 主线程每刻复查当前归属。已发布的状态随实例迁移，旧区域还没发布的计算可能重算。请保持单步操作无副作用，避免在闭包里持有世界对象。回调最多执行一次，使用回调收到的当前对象，并重新核对业务条件。
- 后续检查发现目标死亡、移除、卸载或 UUID 已映射到另一实例时，任务以 `STALE` 结束。换维度产生新实例也会中止旧任务。若希望在新实例上继续，请由模组保存业务状态并显式提交新任务。
- 普通实体的绑定还记录本次加入世界时的登记回调。原版跨区移动沿用该回调。同一刻移除后重新登记，即使对象、UUID 和位置都没变，旧绑定也会失效。没有有效登记时返回 `UNLOADED`。自行替换或复用登记回调的模组需要单独验证。
- 全服最多同时登记 512 个普通实体任务，还受全局常驻时钟容量约束。关闭 `entity-clocks` 只禁止普通实体入口。传入 `ServerPlayer` 会转给玩家接口，遵循 `player-clocks`、连接与重生规则。`safe` 可保留纯计算，`off` 和停服都会使待处理的任务失效。重启后不会重放。
- `submitIndependentEntity` 用于基于固定区块的快照，`simulateEntity` 用于跟随实例移动的状态。两者对跨区块移动的处理不同。完整测试见 `test/fixture/java/dev/regionforgeprobe/EntityJobProbe.java`。

## 在同一台机器上提交结果

已有 Forge 方块实体可直接使用这两个入口，无需继承新基类。以下示例在服务端主线程取出木桶第一格的数量。纯计算达到约定步数后，确认物品和数量仍然满足条件，才触发调用方传入的操作。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import java.util.function.Consumer;

final class BarrelJob {
    static RegionTask inspect(BarrelBlockEntity barrel, Consumer<BarrelBlockEntity> onReady) {
        var stack = barrel.getItem(0);
        if (!stack.is(Items.WHEAT)) throw new IllegalArgumentException("Expected wheat");
        int quantity = stack.getCount();
        return RegionScheduler.simulateBlockEntity(barrel, 40, 0,
            progress -> progress + quantity,
            (current, progress) -> {
                var now = current.getItem(0);
                if (now.is(Items.WHEAT) && now.getCount() == quantity && progress == 40 * quantity)
                    onReady.accept(current);
            });
    }

    static RegionTask later(BarrelBlockEntity barrel, Consumer<BarrelBlockEntity> action) {
        return RegionScheduler.afterBlockEntity(barrel, 20, action);
    }
}
```

- 在服务端主线程登记 1 至 72,000 步。登记时找不到已加载的原对象，返回 `UNLOADED`。之后每个服务端刻检查维度、区块对象、坐标以及方块实体映射中的实例。任一检查失败，返回 `STALE`。原地拆掉再放同类方块也不能接收旧结果。校验不会创建方块实体或强制载入区块。
- `afterBlockEntity`、`simulateBlockEntity`、库存和能源规划共用生命周期检查。执行 `BlockEntity.setRemoved()` 或 `onChunkUnloaded()` 的基类方法时，旧任务即失效。同一刻重新挂回原对象也需重新提交。模组覆写这两个方法且完全跳过基类时，框架只能依靠可观察到的实例、位置和卸载状态变化。
- 区域线程只运行传入的纯函数。模组原有的机器更新、能力系统、容器读写和完成回调仍在各自原有的线程边界内。只有显式提交的任务使用这一接口。机器库存可能在两个检查之间改变再恢复。若要求中途不能变更，调用方应另外记录并核对修订号。回调正常返回即视为 `COMMITTED`，即使业务条件不满足而跳过操作。
- 全服最多 512 个未完成的方块实体任务，与普通实体分别计数，共享独立时钟总容量。`safe` 和严格兼容策略允许此类纯计算。`block-entity-clocks=false`、`independent-tasks=false`、单工作线程或 `off` 会使其返回 `STOPPED`。重启不会重放挂起任务。
- 可参考 `BlockJobProbe.java` 与 `blockjobs.mjs` 中对 Create 创造马达和原版木桶的交叉验证。阻塞代码仅用于测试。

### 使用 Forge 物品能力规划一次整理

基于 0.5.9 的开发分支新增 `RegionScheduler.planInventory` 和 `InventorySnapshot`。需要使用包含该接口的开发包及运行包。已发布的 0.5.9 不含这个方法。模组主动登记后，只有计算函数会在区域时钟上执行。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import java.util.function.BiConsumer;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;

final class InventoryJob {
    static RegionTask count(BlockEntity machine, Direction face, BiConsumer<BlockEntity, Long> report) {
        return RegionScheduler.planInventory(machine, face, snapshot ->
            snapshot.slots().stream()
                .filter(slot -> slot.itemId().equals("minecraft:emerald"))
                .mapToLong(slot -> slot.count()).sum(), report);
    }
}
```

1. 在服务端主线程指定已加载的方块实体和非空的 `Direction`。框架读取这一面的 `ForgeCapabilities.ITEM_HANDLER`。找不到原对象或物品能力时返回 `UNLOADED`，不会改用无方向查询。开关和 512 个名额与方块实体任务共用。
2. 区域线程只得到不可修改的槽位列表。每槽含注册名 `itemId`、完整整数数量 `count`、处理器上限 `limit` 和局部编号 `variant`。空槽的名称为空串，数量和编号为 0。编号只在**同一次快照内**比较，按去掉顶层 `Count` 后的序列化内容分组，包含普通标签和已序列化的 `ForgeCaps`。编号相同不代表可以合并或插入。计算函数必须返回非空的独立数据。
3. 主线程在提交前复查原维度、区块、位置、实例、方块状态、能力有效性、同面处理器身份、槽数、限额、物品内容和数量。读完槽位后再次解析处理器，检测读取期间的更换。观察到失效时返回 `STALE`，不进入提交回调。框架本身不会模拟、插入或抽取物品。取消、停服和异常沿用下方任务约定。

读取槽位和解析能力可能同步触发模组代码。主线程会在这些回调之间检查任务和能力是否仍然有效。捕获期间关闭又重开时钟，旧请求返回 `STOPPED`。捕获期间能力失效返回 `UNLOADED`。最终校验期间取消或失效会阻止后续读取和提交。校验抛出严重错误时，框架先释放仍由该请求占用的名额并通知，再把原错误向上抛出。

单次至多接收 256 槽。按 `CompoundTag.sizeInBytes()` 估算的保留证据合计上限为 256 KiB，超限返回 `OVERLOADED`。这个值无法限制模组序列化时的临时分配。读取和序列化必须稳定且无副作用。每次查询都重建处理器的实现会保守地丢弃计划。调用方应控制登记频率，避免对同一机器每刻反复做大快照。

逐槽复核无法发现两次检查之间已发生又恢复的变化，也不会锁住网络库存。高风险操作还要在提交点核对业务修订号、权限、其他容器、能源、配方和未序列化状态。需要原子性时使用机器自己的事务接口。处理部分搬运时按实际余量结算，避免盲目重试。

例如，[库存余量测试](DEVELOPMENT.md#模组库存与跨区块管道)给已有 62 件物品的第一槽再插入同标签的 4 件。锁定版本的 Sophisticated Storage 木桶在模拟时返回 2 件，真正插入时会把这 2 件分配到第二槽，返回空栈。此时按模拟结果把 2 件退回来源就会复制物品。提交时应以真实调用的返回值为准。

可运行示例见 [木桶整理与并发冲突](../test/fixture/java/dev/regionforgeprobe/InventoryPlanProbe.java)、[失效与异常](../test/fixture/java/dev/regionforgeprobe/InventoryGuardProbe.java)以及[六种模组库存](../test/fixture/java/dev/regionforgeprobe/ModInventoryProbe.java)。所有写入均限定在测试服的专用世界内。

### 使用 Forge 能量能力规划供电

开发分支增加 `RegionScheduler.planEnergy` 和不可变的 `EnergySnapshot`，已发布的 0.5.9 不含这两个接口。下面的例子计算某一面可以考虑接收的 FE 上限，调用方提供主线程上的处理函数。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import java.util.function.BiConsumer;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;

final class EnergyJob {
    static RegionTask propose(BlockEntity machine, Direction face, int allowance,
                              BiConsumer<BlockEntity, Integer> onReady) {
        if (allowance < 0) throw new IllegalArgumentException("negative allowance");
        return RegionScheduler.planEnergy(machine, face, s -> {
            if (!s.canReceive() || s.stored() < 0 || s.capacity() < s.stored()) return 0;
            return Math.min(allowance, s.capacity() - s.stored());
        }, onReady);
    }
}
```

1. 主线程只查询指定面的 `ForgeCapabilities.ENERGY`，读取 `stored()`、`capacity()`、`canReceive()` 和 `canExtract()`。数值保持提供者返回的原值。读取期间能力消失、提供者被替换或目标卸载会使请求返回 `UNLOADED`。
2. 区域线程只计算不可变数据。不要捕获机器、能力、世界或可变库存。与库存规划共用方块实体任务的 512 个名额。在能力读取回调中再次请求规划会返回 `OVERLOADED`。时钟在读取中关闭又开启时，旧请求返回 `STOPPED`。
3. 主线程在提交前重新核对方块实例、状态、区块、同面存储对象和四项读数。新的能力包装可指向同一存储对象，原包装仍须有效。发现变化会返回 `STALE`。框架不会模拟、注入或抽取能量，也不会接管第三方机器的正常刻。

提供者的读取必须稳定且无副作用。四次读取不具备原子性，期间发生又恢复的变化可能无法检出。方向标志只说明接口是否支持接收或输出。提交时仍要验证权限、来源、目标和设备限速，按真实调用的返回值结算。需要原子转移时应使用设备自身提供的事务机制。可参考[受控失效用例](../test/fixture/java/dev/regionforgeprobe/EnergyPlanProbe.java)和[真实设备供电用例](../test/fixture/java/dev/regionforgeprobe/RealEnergyProbe.java)。

## 快照任务的三个回调

1. **capture** 在服务器主线程执行。只读取所需的最少数据，用不可变值、复制后的数组或仅由此任务拥有的数据表示快照。区块未加载时不会强制加载。
2. **compute 或 step** 只访问该快照。不要引用 `ServerLevel`、`Entity`、`ItemStack`、区块、能力对象、注册表中的可变对象或未同步的模组全局状态。不要读写游戏世界、发包、睡眠、等待其他任务或做阻塞 I/O。工作线程可能变化。即使某次计算最终串行执行，也遵守同一契约。
3. **commit** 回到服务器主线程。框架检查原维度及原区块对象。`submitEntity` 和 `submitIndependentEntity` 另外核对对象身份、实际 UUID、世界登记回调、移除状态和区块归属。索引与 UUID 不符或登记无效时，捕获返回 `UNLOADED`。捕获后更换登记，提交返回 `STALE`。模组仍需重新检查方块、库存、权限、位置精度、载入版本等业务条件。一直保持登记、期间移开又返回同一区块的实体可能通过框架的最终检查。

按 UUID 投递到玩家时，`submitEntity` 和 `submitIndependentEntity` 在服务端线程首次捕获时才确定目标。此前发生的重连可能匹配新会话。在线玩家一经捕获，任务就绑定该实例、连接和网络监听器。

模组可以在 `hasDisconnected()` 中移动玩家或切换连接。即便它返回 `false`，框架也会在进入 `capture` 和 `commit` 前分别核对在线名单、连接、监听器、实体登记和原区块对象，并直接读取玩家当前的世界和区块坐标。捕获前复核失败返回 `UNLOADED`，跳过捕获和计算。提交前复核失败返回 `STALE`，结果不会转交重连后的玩家。

Forge `FakePlayer` 按世界中的实体登记检查，即使同 UUID 的真人在线也不会改投真人。其他未登录的玩家型 NPC 必须在捕获和提交时都没有同 UUID 的在线玩家。需要从调用时就绑定实例的业务应使用 `afterPlayer`、`simulatePlayer` 或自行复核实例。

普通任务 `submit` 和 `submitEntity` 在一批开始时确定名单。本批取快照、计算、提交和同步完成回调中新增的普通任务都要等待后续批次。独立任务的提交回调早于普通批次，它提交的普通任务可以在同一刻处理。回调再次调用开刻入口不会提前处理它们。

只有一个任务、只有一个工作线程或批次开始时不允许并行，均跳过分组。可并行的批次取齐快照、完成分组后还会复核派发条件。若此时已切到 `off`，本批改在主线程串行计算，不重复取快照。两条路径都按入队顺序提交。

本地实验分支在分组时跳过已取消的任务。例如同一维度按每 4 个区块划分单元，区块 X 为 4、0、8 且 Z 相同的三个任务依次入队。最后一次取快照时若取消 X 为 4 的任务，其余两个单元便可并行计算。完成通知仍按原顺序交付。分组完成后才发生的取消不会重排这一批。

若普通任务执行期间关闭队列，已开始的回调可以结束。各执行线程发现关闭后不再启动余下的计算。当前批次的工作线程全部返回后，负责处理这批任务的线程会完成尚未提交的任务和排队中的任务。已成功取消的任务返回 `CANCELLED`，其余未开始提交的任务返回 `STOPPED`。即时拒绝和事后注册的完成回调仍可能运行在其他线程上。

独立任务的完成次序取决于实际计算进度。若写入有先后关系，使用版本号或在前一任务完成后再提交。不要在服务器线程上调用 `join()` 或 `get()`。

## 可编译示例

下面的服务端方法在独立线程计算实体与一个固定中心的水平距离。提交前再校验区块内坐标，只有仍满足条件时才加标签。实际项目中应让计算量足以抵消调度成本。

```java
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import java.util.UUID;

public final class DistanceExample {
    record Position(double x, double z) {}
    record Check(Position origin, boolean outside) {}

    public static RegionTask inspect(MinecraftServer server, UUID id) {
        return RegionScheduler.submitIndependentEntity(
            server, Level.OVERWORLD, id,
            e -> new Position(e.getX(), e.getZ()),
            p -> new Check(p, p.x() * p.x() + p.z() * p.z() > 1024.0 * 1024.0),
            (e, result) -> {
                if (result.outside() && e.getX() == result.origin().x()
                        && e.getZ() == result.origin().z()) {
                    e.addTag("outside_spawn_area");
                }
            });
    }
}
```

完整的普通任务和多步任务示例分别在 `test/fixture/java/dev/regionforgeprobe/Probe.java` 与 `ClockProbe.java`。后者故意阻塞测试线程以验证隔离，生产模组不要复制该阻塞逻辑。测试模组的依赖声明在 `test/fixture/resources/META-INF/mods.toml`。如果 RegionForge 是可选依赖，应将上述 API 的引用隔离在单独的接入类中，确认已加载后再使用。

## 结果和取消

对随玩家、实体和方块实体推进的模拟，即使主线程忙于保存，区域线程也会在领取下一步前直接检查取消标记。已经被领取的纯计算可以结束。取消不会中断线程。结果通知和目标检查仍由主线程处理，取消成功后不能阻塞主线程等待通知。

非异步的完成回调可以在主线程内联运行。关闭时，先停止独立时钟接收任务，再通知旧任务。若回调在这期间发起 `regionforge auto`、`safe` 或 `off`，命令返回 0，外层切换继续。模式切换中仍可查询已挂载引擎的状态。停服卸载引擎后，查询和模式命令直接返回 0。需要切换时请等当前命令执行完。并行维度批次从同步时钟和前置事件开始，到工作线程全部返回为止，也会拒绝模式切换，见[运行说明](OPERATIONS.md)。

停用独立时钟时，工作线程在领取下一项计算前检查本批是否已失效。已领取的纯计算可以自然结束，返回值不会写回世界。旧批次不能在重新启用后继续推进。有限步任务用同一份快照发布最后一步的值和解绑状态。

`ticket.cancel()` 返回 `true` 表示在框架开始最终处理前成功禁止提交。已开始的计算可继续完成。`ticket.result()` 返回只读的 `CompletionStage<RegionTask.Outcome>`。不对完成监听器的线程作假设，特别是即时拒绝和完成后才注册的监听器。游戏写入只放在 commit 中。

| 结果 | 意义 |
| --- | --- |
| `COMMITTED` | 框架通过最终检查并完成 commit。若 commit 自己因业务条件返回，框架同样视为正常完成 |
| `UNLOADED` | 捕获时维度、实体、区块或所选面的库存能力不可用 |
| `STALE` | 目标实例已失效，或固定区块快照在最终检查时已过期。跟随目标的任务允许同一实例跨区块移动 |
| `CANCELLED` | 取消成功。已领取的一步可结束，后续计算停止，提交回调不会执行 |
| `OVERLOADED` | 入口容量已满、库存快照超限或在读取库存时递归登记同类任务。先减小负载或拆分业务，避免原样重试超限快照 |
| `STOPPED` | 引擎不可用、服务器不匹配、独立入口已禁用，或关服时仍在排队 |

独立任务在每次处理前分别确定可接收和可完成的名单。同步回调提交的新任务要等下一次处理。主线程取快照或提交时遇到严重错误，会向调用方重抛原错误，任务的 `result()` 通常也会记录该错误。取快照时，若回调先停用独立任务，尚未领取提交权的任务会先以 `STOPPED` 结束。若取消已经成功，结果仍为 `CANCELLED`。进入提交回调的任务已领取提交权，此时再停用，回调抛出的错误仍由该任务的 `result()` 记录。若运行环境还能继续，未开始的任务保持在新提交的任务之前。关闭过的批次不会恢复，也不会重试已经开始的效果。不要依赖虚拟机出现致命故障后还能继续执行。

独立入口在捕获时发现的取消、目标缺失和可恢复异常也消耗完成名额。取消方只发送任务标记。主线程按标记定位并移除排队或已分批但尚未执行的任务，在调度锁外通知。即使邻区或同批前面的任务一直阻塞，这些取消也可逐轮交付。已经执行的一步可返回，期间仍保留单元互斥。后续步骤和写回都会停止。

主线程每刻先处理完成项，再接收新任务。每类上限为 512。正常情况下，独立入口以 2 毫秒为软目标，在每项返回后检查耗时，未处理的部分排回队首。两类都有积压时各至少推进一项。上一有效刻的工作时间超过 50 毫秒，或本刻到此处已用至少 40 毫秒时，每类最多处理 128 项，软目标缩短到 0.5 毫秒。连续超时会继续下调上限，耗时回落后逐步恢复。单个模组回调可能超过目标，框架不会中断它。积压时完成延迟可能增大，不能依赖固定刻数收到通知。

任务回调抛出 `Exception`、其他不属于 `Error` 的异常（包括直接抛出的 `Throwable`）、`AssertionError` 或 `LinkageError` 时，可通过该任务的 `result()` 取得异常。其余任务仍可提交，取消与关闭规则不变。服务端线程遇到其他 `Error` 时仍会向上抛出。框架不会重试部分执行的提交，也不会自动回滚模组已经写入的内容。

## 容量和诊断

独立时钟按需启动工作线程，数量以配置的并行度为限。在把计算交给单元或登记常驻状态之前，调度器先确认这次扩容成功。首次接收带取消凭据的常驻任务时，若还有线程名额，会尝试额外启动一条共享工作线程，供取消检查和其他工作使用。工作线程不继承提交者的 `InheritableThreadLocal`。请把计算所需的值放入不可变快照。线程启动失败时，本次计算不会留在后台等待下次启动。已经启动的线程可以继续处理其他任务。

带取消凭据的常驻模拟迁移时沿用原凭据。如果旧计算仍在执行，独立时钟会在现有线程池中每隔 50 毫秒检查一次取消标记。同一任务多次迁移只保留一项检查，即使目标单元正在等待邻区，它也不需要领取该单元的执行权。工作线程全部忙碌时，检查可能推迟。旧计算返回、暂停或解绑时会撤销检查。

检查到取消或旧计算返回时，可以释放已取消的常驻名额。取消不会中断执行中的计算。结果和通知仍由所属线程交付。没有在途计算的暂停任务仍要等所属线程清理。

常驻任务迁移时，若旧位置的计算尚未返回，目标单元不会只为它反复调度。同单元的其他就绪任务可以继续执行。旧结果丢弃后只唤醒最新绑定。若距上一步开始还不到 50 毫秒，只等剩余时间，不为这次等待计轮或占用邻区。其间迁入更早到期的任务可提前唤醒，普通单元周期仍按原计划执行。

区域交出执行权时，如果下一轮已经到期且仍有可执行任务，就直接登记等待刚获准的邻区。该邻区完成或被撤销时，调度器重新核对其他邻区。冲突计数可能因此更早增加。尚未到期的区域保留原来的唤醒时间。轮到已排队的单元时，如果只剩仍在旧位置计算或尚未到期的迁入任务，调度器把执行机会交给后面的单元，不计一次完成。

普通入口容量为 8,192 个排队任务，每刻最多取 512 个。独立入口最多保留 8,192 个等待捕获、执行或交付的任务，每刻分别最多接收 512 个和处理 512 个完成项。主线程领取完成项时先释放名额，再执行提交和通知。提交回调可以申请下一个任务，但不能在同一轮取快照。需向外抛出的严重捕获错误会立即通知，可能超出当轮完成配额。

内置熔炉及掉落物搜索也使用独立入口。每个活跃单元的目标周期为 50 毫秒，每次先推进该单元的常驻时钟，再处理至多 256 个普通独立任务。常驻状态全服另限 8,192 个，其中最多 4,096 个营火。相邻单元包含斜角，不能同时执行。与运行中或已获准单元发生冲突时，等待者只登记一次。释放后按原登记顺序检查能否运行。仍被其他邻区挡住时转交给该邻区，无需定时轮询。若已等满 50 毫秒并累计至少两次受阻转交，可暂缓相邻的新任务。转给运行中的邻区会计数。若前后两个邻区彼此不相邻，转给已预留但还未取得线程的邻区也计数。互相相邻的邻区依次获得预留时不增加该计数。该单元获准运行、解绑或移走最后一个任务时撤销暂缓。否则单次 50 毫秒超时任务会释放等待者，线程池饱和时超时任务本身也可能推迟。工作线程被占满时，远区也会等待。该调度器不提供持久化队列、固定时延或跨重启恢复保证。

`regionforge status` 中的 `modPending`、`modCommitted`、`modSkipped`、`modRejected`、`modErrors` 对应普通入口，`clockPending`、`clockSteps`、`clockSkipped`、`clockRejected`、`clockErrors` 对应独立时钟。`regionforge regions` 可查看单元位置和耗时。接入纯数据任务不要求把模组加入 `trusted-mods`。

在 `regionforge regions` 的 `cadence=independent-simulation` 段，指标只统计独立时钟实际完成的轮次。一个轮次可以推进多个任务。它们不能代表整服 TPS、玩家体验或一个区域的全部游戏逻辑。

- `cellTPS` 统计最近一秒完成的轮次，最高显示 20。活跃单元不足一秒时 `cellWarmup=true`，预热或已退出时显示 -1。预热后整秒没有完成时显示 0。
- `cellMSPT` 是窗口内每轮平均执行毫秒数，排队和未完成轮次不计入，没有样本时显示 -1。`cellSamples` 与 `cellWindowMS` 给出样本数和窗口长度。`cellActive=false` 表示单元已空闲，有样本时窗口冻结在最后一次完成时。`cellActive=true` 表示单元仍有工作或绑定。迁入的任务即使仍在旧位置计算，也计入目标的 `queued`，并不表示占用了目标的工作线程。
- `cellBusyMS` 为当前轮已执行的毫秒数。`cellParked=true` 表示正在等待相邻单元，`cellWaitMS` 为该次等待时长。工作线程池繁忙不一定产生邻区等待。
- `cellDraining=true` 表示此位置仍有停用前的计算在返回途中。重新绑定的任务不能和它重叠。旧轮不计入新单元的 `ticks`、`cellSamples` 和 `cellBusyMS`。新绑定不继承旧轮的截止时间。旧轮返回时，已到期且可执行的新任务立即争取首轮。如果邻区已获准先运行，单元会当场排入等待队列。
