# Forge 模组接入指南

RegionForge 0.5.6 的公开入口是 `dev.regionforge.api.RegionScheduler` 和 `RegionTask`。目标环境为 Minecraft 1.20.1、Forge 47.4.32、Java 17 专用服。开发时使用 `build/regionforge-1.20.1-0.5.6-dev.jar`，运行时使用无 `-dev` 后缀的重映射成品。不要把 RegionForge 类打进另一个模组的 JAR。

## 与 Bukkit、Spigot 和 Paper 插件通信

安装[可选兼容层](../plugin-bridge/README.md)后，可通过 `dev.soil.api.Soil` 查询在线玩家权限、注册权限来源、收发请求和异步返回区域计算结果。使用 `compileOnly` 引用开发包。详见[权限配置和通信示例](../plugin-bridge/INTEROP.md)以及[可编译的两区域往返测试](../plugin-bridge/test-region/src/check/region/RegionRoundTrip.java)。在区域工作线程中不要直接调用 Bukkit 或访问世界。

## 选择调度方式

每个入口都返回 `RegionTask`。`afterPlayer`、`simulatePlayer`、`afterEntity`、`simulateEntity`、`afterBlockEntity` 和 `simulateBlockEntity` 只接受服务端主线程调用。其他入口可从任意线程提交。空间坐标是**区块坐标**，从方块坐标转换可用 `x >> 4`、`z >> 4`，这样也能正确处理负数。

| 方法 | 输入目标 | 执行方式 |
| --- | --- | --- |
| `submit` | 维度、区块 X/Z | 后续服务端刻在主线程取快照，独立的连通区域可并行计算。所有计算完成后按入队次序尝试提交 |
| `submitEntity` | 维度、实体 UUID | 同上，取快照时确定所在区块 |
| `afterEntity` | 当前实体、延迟步数 | 到期后对同一实体实例回调一次，跨区块时跟随移动 |
| `simulateEntity` | 当前实体、步数、不可变初值、纯函数和提交回调 | 按当前区域推进，保留已经发布的状态。若传入服务端玩家，则执行玩家的会话检查 |
| `afterBlockEntity` | 已加载的方块实体、延迟步数 | 在原维度、原区块和原坐标上，只对原实例回调一次 |
| `simulateBlockEntity` | 已加载的方块实体、步数、不可变初值、纯函数和提交回调 | 区域线程只处理数据，服务端主线程重新验证目标后提交 |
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

延迟范围是 1 至 72,000 个区域脉冲。目标为每秒 20 步，区域繁忙、相邻单元互斥、区块暂时不可用或主线程繁忙都会推迟回调。该入口以玩家实例为界。传送和跨维度迁移保留已完成的步数，换实例、死亡或断线会使旧任务过期。回调只处理本次任务，不能假定玩家仍在最初的方块或使用同一件物品。操作库存前要重新检查物品、权限、距离和区块。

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
- 区域线程只运行传入的纯函数。模组原有的机器更新、能力系统、容器读写和完成回调仍在各自原有的线程边界内。只有显式提交的任务使用这一接口。机器库存可能在两个检查之间改变再恢复。若要求中途不能变更，调用方应另外记录并核对修订号。回调正常返回即视为 `COMMITTED`，即使业务条件不满足而跳过操作。
- 全服最多 512 个未完成的方块实体任务，与普通实体分别计数，共享独立时钟总容量。`safe` 和严格兼容策略允许此类纯计算。`block-entity-clocks=false`、`independent-tasks=false`、单工作线程或 `off` 会使其返回 `STOPPED`。重启不会重放挂起任务。
- 可参考 `BlockJobProbe.java` 与 `blockjobs.mjs` 中对 Create 创造马达和原版木桶的交叉验证。阻塞代码仅用于测试。

## 快照任务的三个回调

1. **capture** 在服务器主线程执行。只读取所需的最少数据，用不可变值、复制后的数组或仅由此任务拥有的数据表示快照。区块未加载时不会强制加载。
2. **compute 或 step** 只访问该快照。不要引用 `ServerLevel`、`Entity`、`ItemStack`、区块、能力对象、注册表中的可变对象或未同步的模组全局状态。不要读写游戏世界、发包、睡眠、等待其他任务或做阻塞 I/O。工作线程可能变化。即使某次计算最终串行执行，也遵守同一契约。
3. **commit** 回到服务器主线程。框架检查原维度及原区块对象。实体任务另外检查对象身份、UUID、移除状态和区块归属。模组仍需重新检查方块、库存、权限、位置精度、载入版本等业务条件。期间移开又返回同一区块的实体可能通过框架的最终检查。

普通任务 `submit` 和 `submitEntity` 在一批开始时确定名单。取快照、计算、提交和同步完成回调中新增的普通任务都要等待后续批次。只有一个任务、只有一个工作线程或未启用并行时，跳过区域分组，仍先取齐快照，再进行计算，最后按入队顺序提交。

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

非异步的完成回调可以在主线程内联运行。关闭时，先停止独立时钟接收任务，再通知旧任务。若回调在这期间发起 `regionforge auto`、`safe` 或 `off`，命令返回 0，外层切换继续。状态查询仍可使用。需要切换时请等当前命令执行完。

停用独立时钟时，工作线程在领取下一项计算前检查本批是否已失效。已领取的纯计算可以自然结束，返回值不会写回世界。旧批次不能在重新启用后继续推进。有限步任务用同一份快照发布最后一步的值和解绑状态。

`ticket.cancel()` 返回 `true` 表示在框架开始最终处理前成功禁止提交。已开始的计算可继续完成。`ticket.result()` 返回只读的 `CompletionStage<RegionTask.Outcome>`。不对完成监听器的线程作假设，特别是即时拒绝和完成后才注册的监听器。游戏写入只放在 commit 中。

| 结果 | 意义 |
| --- | --- |
| `COMMITTED` | 框架通过最终检查并完成 commit。若 commit 自己因业务条件返回，框架同样视为正常完成 |
| `UNLOADED` | 捕获时维度、实体或区块不可用 |
| `STALE` | 目标实例已失效，或固定区块快照在最终检查时已过期。跟随目标的任务允许同一实例跨区块移动 |
| `CANCELLED` | 取消成功。已领取的一步可结束，后续计算停止，提交回调不会执行 |
| `OVERLOADED` | 入口容量已满，应减小负载或限速后重试 |
| `STOPPED` | 引擎不可用、服务器不匹配、独立入口已禁用，或关服时仍在排队 |

独立任务在每次处理前分别确定可接收和可完成的名单。同步回调提交的新任务要等下一次处理。主线程取快照或提交时，如遇到需要向上抛出的严重错误，当前任务的完成通知仍会记录错误。若运行环境还能继续，未开始的任务保持在新提交的任务之前。关闭过的批次不会恢复，也不会重试已经开始的效果。不要依赖虚拟机出现致命故障后还能继续执行。

任务回调抛出 `RuntimeException`、`AssertionError` 或 `LinkageError` 时，可通过该任务的 `result()` 取得异常。其余任务仍可提交，取消与关闭规则不变。框架不会重试部分执行的提交，也不会自动回滚模组已经写入的内容。

## 容量和诊断

普通入口容量为 8,192 个排队任务，每刻最多取 512 个。独立入口限制为 8,192 个未结束任务，每刻分别最多接收 512 个和处理 512 个完成项。内置熔炉及掉落物搜索也使用独立入口。每个活跃单元的目标周期为 50 毫秒，每次先推进该单元的常驻时钟，再处理至多 256 个普通独立任务。常驻状态全服另限 8,192 个，其中最多 4,096 个营火。相邻单元包含斜角，不能同时执行。与运行中或已获准单元发生冲突时，等待者只登记一次。释放后按原登记顺序检查能否运行。仍被其他邻区挡住时转交给该邻区，无需定时轮询。若已等满 50 毫秒并至少两次转给运行中的邻区，可暂缓相邻的新任务，让现有任务有机会同时退出。该单元获准运行、解绑或移走最后一个任务时撤销暂缓。否则单次 50 毫秒超时任务会释放等待者，线程池饱和时超时任务本身也可能推迟。工作线程被占满时，远区也会等待。该调度器不提供持久化队列、固定时延或跨重启恢复保证。

`regionforge status` 中的 `modPending`、`modCommitted`、`modSkipped`、`modRejected`、`modErrors` 对应普通入口，`clockPending`、`clockSteps`、`clockSkipped`、`clockRejected`、`clockErrors` 对应独立时钟。`regionforge regions` 可查看单元位置和耗时。接入纯数据任务不要求把模组加入 `trusted-mods`。
