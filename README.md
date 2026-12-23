# JinkraLittleSkin

离线服皮肤兜底：正版玩家加载正版皮肤，非正版按同名加载 LittleSkin 皮肤。

## 要求

Paper 1.21 以上（Leaf、Purpur 等同系核心也可以），并装有 [SkinsRestorer](https://modrinth.com/plugin/skinsrestorer)。

## 说明

离线模式的服务器经常给玩家套上默认皮肤或别人的皮肤。装上它以后，玩家只要没用 `/skin` 设置过皮肤，进服后就会：

1. 直连 Mojang 判断是不是正版。
2. 是正版，换上正版皮肤；不是正版，按同名去 [LittleSkin](https://littleskin.cn) 查，查到就换上。

- 查到过的皮肤存在 `plugins/JinkraLittleSkin/skins.json`，Mojang 连不上时照样能用。
- 查不到会一直重试，直到玩家离开。开服一分钟后会提前查好来过的和白名单里的玩家。
- 不写进玩家的皮肤设置，玩家随时可以用 `/skin` 改成别的。
- 没有配置文件，也没有命令。

## 安装

从 [Releases](https://github.com/Jinkra/JinkraLittleSkin/releases) 下载 `JinkraLittleSkin.jar`，放进服务器的 `plugins` 文件夹，重启。

旧名 SlattLittleSkin。换的时候删掉旧 jar，**不要两个一起装**。以前存下的皮肤会自动接着用。

## 编译

需要 JDK 25 以上。把依赖放进 `libs` 文件夹：

- `libraries`：启动过一次的 Paper 或 Leaf 1.21.11 服务端生成的依赖文件夹，整个复制过来
- `SkinsRestorer.jar`

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1 -Jdk "JDK 所在的文件夹"
```

成品是 `dist\JinkraLittleSkin.jar`。

## 其他插件

[JinkraTune](https://github.com/Jinkra/JinkraTune)、[JinkraTabSlim](https://github.com/Jinkra/JinkraTabSlim)、[JinkraConsole](https://github.com/Jinkra/JinkraConsole)、烟花秀 [JinkraFireworks](https://github.com/Jinkra/jinkra-firework)

© Made by [Jinkra](https://jinkra.slatt.cn)
