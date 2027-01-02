# Mixin 回退判定离线测试

使用 JDK 17、Node.js 22 或更高版本，以及已准备好的 Forge 1.20.1-47.4.32 安装。先按[开发说明](../../docs/DEVELOPMENT.md)准备待测的核心编译目录或 JAR。从仓库根目录执行以下任一命令。

```powershell
$forge = 'D:/Forge-1.20.1'
node test/mixin-policy/check.mjs $forge
node test/mixin-policy/check.mjs $forge build/regionforge-1.20.1-0.5.9-dev.jar
node test/mixin-policy/check.mjs $forge build/regionforge-1.20.1-0.5.9.jar
```

默认检查 `build/classes`。脚本校验本地 ASM、ASM Tree 和 Mixin 三个依赖的 SHA-256，只在系统临时目录编译测试类。独立 JVM 通过 `regionforge.bypass=true` 跳过 Forge 探测，直接调用待测制品的 `MixinPolicy.postApply`。类路径不含 Minecraft 和 FML，无需启动游戏或接受 EULA。

测试从制品读取各个处理方法的描述符，使用 ASM 构造调用方。每组先验证所有调用齐全时会保留既有接口并添加对应的保护标记，再逐个改变调用点。每个调用点有 13 个反例，覆盖缺失或重复调用、所属类错误、错误的调用方重载或方法名、处理方法名错误或近似、缺失声明、签名不匹配、静态与实例指令互换、抽象或原生声明、接口调用。移动灭火、速度系数、跳跃系数和活体流体判断各有两个调用点，少一次或多一次均须回退。

| 检查对象 | 保护标记 | 场景数 |
| --- | --- | ---: |
| ItemMergeMixin | ProtectedDrop | 92 |
| FallingPacketMixin | ProtectedFalling | 53 |
| GravityTickMixin | ProtectedGravity | 27 |
| ActorEntityMixin | ProtectedBody | 14 |
| ActorMotionMixin | ProtectedMotion | 131 |
| ActorMotionMixin | ProtectedJump | 27 |
| ActorPathMixin | ProtectedPath | 92 |
| ActorCollisionMixin | ProtectedCollision | 14 |
| ActorTravelMixin | ProtectedTravel | 105 |
| ActorTravelMixin | ProtectedClimb | 40 |
| ActorWorldMixin | ProtectedPassengers | 14 |

每份制品应通过 609 个场景，共 11 组、46 个调用点。起沙和落地分别校验，缺少某一组注入时只关闭对应的并行路径。寻路检查包括直接查询、两次流体查询和邻接方块、流体回调。模组服缺少寻路、攀爬或跳跃保护时，动物和村民留在世界所属线程，掉落物仍按自身检查调度。此测试只覆盖注入后的标记判定。实际 Mixin 竞争、回调线程和存档完整性另见[掉落物冲突实服测试](../drop-compat/README.md)。
