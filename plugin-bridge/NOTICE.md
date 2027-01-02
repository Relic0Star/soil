# 依赖与分发边界

本目录提供 Soil 自有的桥接、构建和测试源码。源码、桥接安装器和开发 API 均不打包 Minecraft、Forge、Bukkit、Spigot、Paper、WorldEdit 或其他第三方插件的发行 JAR。相关项目保留各自的许可、商标和支持政策。兼容性记录只代表此版本的本地测试结果。

GitHub 空服包只包含服务端和待启用的兼容模块。启动器只准备 Forge 及运行库，不下载第三方插件。仅当服主已在 `plugins/` 提供原件后才启用桥接。LuckPerms Bukkit 5.5.103 的自动翻译适配只对校验过的原件生效，磁盘上的插件文件保持不变。

本地开发包可选安装器的 `--essentials` 和 `--common` 仅在服主选择后下载指定公开原件，清单见 [public-plugins.lock](public-plugins.lock)。常用插件的其他测试版本见 [test/common-plugins.json](test/common-plugins.json)。AuthMe 的运行库独立存放，两个版本分别见 [5.7.0 清单](runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock)与 [6.1.0 Spigot Legacy 清单](runtime-resources/META-INF/soil-profiles/authme-6.1.0-spigot-legacy.lock)。每一条均列出文件名、摘要和下载地址。

[EssentialsX 2.21.2](https://github.com/EssentialsX/Essentials/releases/tag/2.21.2)、[AuthMe](https://github.com/AuthMe/AuthMeReloaded) 和 [CMILib](https://www.zrips.net/cmilib/) 均由各自上游发行。CMILib 适配器及 EssentialsX 2.20.1 与 2.21.2 的兼容调整仅用于校验过的原件，不改变磁盘文件，不提供上游支持承诺。[CMI 与 CMIEInjector 隔离测试](CMI.md)使用服主自备原件。公开包、源码包及安装器均不提供或下载这两个插件。

| 输入 | 用途与来源 |
| --- | --- |
| [Forge 47.4.32](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.1.html) | 使用用户本地安装的 1.20.1 专用服务端、官方映射和 ForgeAutoRenamingTool，与主项目共用构建环境 |
| [Paper API](https://github.com/PaperMC/Paper)、[Spigot API](https://hub.spigotmc.org/stash/projects/SPIGOT/repos/bukkit/browse) | Paper API 为桥接运行环境提供 1.20.1 接口，Spigot API 用于编译测试插件。源码中少量同名兼容类是本项目的适配实现 |
| [Adventure](https://github.com/PaperMC/adventure)、[BungeeCord Chat](https://github.com/SpigotMC/BungeeCord)、[SnakeYAML](https://bitbucket.org/snakeyaml/snakeyaml)、JSON Simple 和注解等 | 按 [dependencies.lock](dependencies.lock) 锁定文件、摘要和来源。`runtime` 条目供安装器单独解析，`test` 条目只在构建和验证使用 |
| [WorldEdit](https://github.com/EngineHub/WorldEdit) | 构建脚本获取原版 7.2.20 JAR 作为可选适配器的编译输入。安装器不会将插件放到用户目录，运行时通过插件公开的适配器入口加载 Soil 代码 |
| [LuckPerms](https://github.com/LuckPerms/LuckPerms)（[Forge 5.4.102](https://modrinth.com/plugin/luckperms/version/AudvOzqV) 与 Bukkit 5.5.103 分开验证）、[Vault](https://github.com/MilkBowl/Vault)、[PlaceholderAPI](https://github.com/PlaceholderAPI/PlaceholderAPI)、[Player 扩展](https://api.extendedclip.com/expansions/player/)、[CustomJoinAndQuitMessages](https://modrinth.com/plugin/1ywOweL3)、[EssentialsX](https://github.com/EssentialsX/Essentials/releases/tag/2.20.1) | PlaceholderAPI 2.11.6 同时用于编译可选的 SoilPlaceholders，编译后依然独立安装。其余依赖按测试组合选择。原始文件地址与 SHA-256 见 [test/plugins.json](test/plugins.json) |
| [minecraft-protocol](https://github.com/PrismarineJS/node-minecraft-protocol) | 仅用于隔离测试客户端。npm 依赖沿用 [主项目锁文件](../test/integration/package-lock.json) |

目标服需要可用的依赖网络源或已核验的本地缓存。第三方插件首次启动可能自行下载运行库、进行更新检查或启用统计。桥接安装器校验自己安装的运行库和预设插件。测试脚本另校验所选插件的原始 JAR，无法代替对插件内部获取资源的审查。准备离线服时应先检查插件本身的要求。
