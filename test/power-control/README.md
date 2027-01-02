# Forge 供电对照探针

此目录仅用于隔离测试。无 Soil 的对照服使用同一套供电、进度、库存读数和线缆放置命令。两个命令类直接取自本次构建已完成映射的 `regionforgeprobe.jar`。唯一另编译的类是注册入口 `PowerControl`。探针不会注册配方或改写机器逻辑。

Refined Storage 场景中，`rfnetwork reconnect` 让 Forge 测试玩家通过 `ItemStack.useOn` 在每台控制器下方各放回一根线缆。脚本同时检查物品消耗、坐标、连接状态和实际送货。用 `setblock` 放回线缆可能只恢复方块外形，无法验证玩家放置时的网络发现。

按[开发说明](../../docs/DEVELOPMENT.md#从空-forge-服务端编译)先生成 `fixture` 和安装工具。用 JDK 17 在仓库根目录执行。下面的 `$base` 指向已经验证的 Forge 1.20.1-47.4.32 安装。使用新的输出目录，避免把旧类文件带入对照。

```powershell
$base = 'D:/Forge-1.20.1'
$lang = Join-Path $base 'libraries/net/minecraftforge/javafmllanguage/1.20.1-47.4.32/javafmllanguage-1.20.1-47.4.32.jar'
$out = 'build/control'
New-Item -ItemType Directory -Path $out -ErrorAction Stop
javac -proc:none --release 17 -encoding UTF-8 -cp ('build/regionforgeprobe.jar' + [IO.Path]::PathSeparator + $lang) -d $out test/power-control/PowerControl.java
if ($LASTEXITCODE) { throw 'Control compilation failed' }
Push-Location $out
try {
    jar xf ../regionforgeprobe.jar dev/regionforgeprobe/MachinePowerProbe.class dev/regionforgeprobe/StorageNetworkProbe.class
    if ($LASTEXITCODE) { throw 'Probe extraction failed' }
} finally { Pop-Location }
jar --create --file build/rfpowercontrol.jar -C $out dev -C test/power-control META-INF
if ($LASTEXITCODE) { throw 'Control packaging failed' }
jar tf build/rfpowercontrol.jar
```

确认仅有上述三个类、清单和 `META-INF/mods.toml`。粉碎机、粉碎机接管道、存储网络三种场景在启动前通过 JDK 17 直接运行 `CheckCommands.java`，只读比对已安装的命令类与本次构建的探针。报告的 `commands` 字段保留两个类的 SHA-256，跨组比较时必须一致。不要把探针与 Soil 测试探针装入同一实例，两者使用相同包名。对照目录与不带探针的 Pipez 和 AE2 基准目录分开。

```powershell
node test/integration/prepare.mjs $base .work/v2-powerbase baseline
if ($LASTEXITCODE) { throw 'Fixture preparation failed' }
node test/integration/inventory-pack.mjs prepare-baseline .work/v2-powerbase
if ($LASTEXITCODE) { throw 'Mod verification failed' }
Copy-Item -LiteralPath build/rfpowercontrol.jar -Destination .work/v2-powerbase/mods/
```

仅在阅读并同意 Minecraft EULA 后，在此隔离目录中确认。按[断电与恢复测试](../../docs/DEVELOPMENT.md#工业模组断电堵塞和恢复)运行。脚本核对全部 16 个锁定模组、本地探针字节和实际加载名单。只有指定测试世界内的高权限测试命令可以供电。不要向生产服或发行包复制任何测试探针。
