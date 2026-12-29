# SoilPlaceholders 1.0.0

给支持 PlaceholderAPI 的插件显示玩家权限。服主决定允许展示哪些节点。插件在每次解析时调用 Soil 的在线权限接口，授权和撤销后会重新查询。它既不修改权限，也不发起跨端命令。

## 安装

1. 在安装 Soil 插件兼容层 0.1.5 的 Forge 1.20.1 测试服上停服并备份。另行取得 [PlaceholderAPI](https://github.com/PlaceholderAPI/PlaceholderAPI)，验证用版本为 2.11.6。
2. 将 PlaceholderAPI 的 JAR 和本包 `plugins/soilplaceholders-plugin.jar` 放入服务端的 `plugins/`。扩展由此插件自己注册，无需放进 `PlaceholderAPI/expansions/`。不要安装另一份使用 `soil` 标识的扩展。
3. 启动后查找 `Soil placeholders active`，然后停服。用 UTF-8 打开自动生成的 `plugins/SoilPlaceholders/permissions.properties`。每行写一个显示名和权限名称。下面第一行是默认示例，另两行需替换为你实际使用的节点。

```properties
where=soilwhere.position
build=examplemod.build
home=exampleplugin.home
```

4. 重启后，让一位非 OP 测试玩家上线。从控制台执行 `papi parse 玩家名 %soil_build%` 和 `soilplugins permission 玩家名 examplemod.build`，核对两个结果。再用权限管理器拒绝、撤销，分别复查。别名可以填写在 `config/soil-permissions.properties` 左侧配置的插件名。用 `soilplugins nodes` 确认对应 Forge 节点已解析。
5. 需要和 SoilWhere 一起演示时，另装 SoilWhere 的插件和模组。核对 `%soil_where%` 与 `/soilwhere` 的权限变化。占位符只回答权限问题，不能证明模组或指令已经安装。

## 返回规则

| 情况 | 结果 |
| --- | --- |
| 服务端线程解析在线玩家的已配置项目 | `true` 或 `false`，由 Soil 当前的有效判定给出 |
| 已配置项目遇到离线或空玩家、后台线程、插件停用、查询出错 | `false`。不会阻塞工作线程或使用过期授权 |
| 名称没有配置 | 扩展不解析。测试版 PlaceholderAPI 保留原始占位符 |

显示名须以小写英文字符开头，其余可用小写字母、数字、下划线或短横线，最多 32 个字符。权限名最多 192 个字符，须有至少两段，以点分隔，段内可用小写字母、数字、下划线和短横线。支持空行和以 `#` 开头的整行注释。最多 64 项，文件上限 16 KiB。重复显示名、通配符和非法配置会阻止插件启用，不会覆盖原文件。修改后需重启。

**只用于展示。** 例如异步聊天插件可能得到 `false`。请勿把显示结果当成放行凭据，敏感操作仍应在执行前调用当前玩家的权限接口。只列出愿意让其他可信插件查询和显示的节点。未注册权限可能采用 Bukkit 默认值，请在实际服中核对。

## 构建和移除

完整仓库的 `plugin-bridge/build.ps1` 与 `plugin-bridge/build.sh` 会编译这个可选插件。编译时单独校验 PlaceholderAPI 2.11.6，扩展 JAR 和空服均不内置第三方插件。源码位于 `plugin-bridge/examples/placeholders/`。移除时先停服，从 `plugins/` 移出 `soilplaceholders-plugin.jar`，保留配置备份。
