# NoteBlock Machine

**把 `.nbs` 谱子一键铺成 Minecraft 里真正能演奏的红石音乐机。**

上传一个 Note Block Studio 的谱子，选好形状和起点，一键在游戏里铺出
音符盒 / 中继器 / 红石灯组成的电路——拉一下拉杆，整首曲子自己响。

> 不是 `/playsound`，是真的红石电路。断开区块加载它就停，红石粉断了它就不响。

![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-green)
![Fabric](https://img.shields.io/badge/Loader-Fabric-blue)
![License](https://img.shields.io/badge/License-MIT-yellow)
![Size](https://img.shields.io/badge/jar-102_KB-brightgreen)

**[B 站演示视频](https://www.bilibili.com/video/BV1y41yzaE15/)**

![面板](docs/panel.png)

---

## 它解决什么问题

红石音乐圈一直有个断层：

- 会写谱的人在 **Note Block Studio** 里编好曲子，导出 `.nbs`
- 想在游戏里听到，得**手工一格一格摆**几万个方块
- 摆错一格，整条链路就哑了

这个模组把中间那段自动化了。

**NBS 解析和布局引擎全部打包在 jar 里，纯 Java 实现——不用装 Python、不用外部程序、不联网。**

---

## 功能

### 三种形状

| 形状 | 布局 | 适合 |
|---|---|---|
| **U 形** | 同层蛇形折返，折叠成方块 | 展厅、录屏，站中间不动就能听全 |
| **直线** | 一条长走廊 | 沉浸感最强，走多远听多远，时间 = 空间 |
| **立体** | 向上叠层 | 占地最小（层间红石可能断链，优先前两种） |

### 音色自动分区

单音色只有 25 个半音（note 0~24），而一首钢琴曲常跨 30+ 个半音。
硬折叠会毁掉旋律轮廓，所以按音高自动挑「装得下且最亮」的音色接力：

```
高音区  bell（金块）       MIDI 78~102
中音区  pling（萤石）      MIDI 54~78
低音区  bass（木板）       MIDI 30~54
```

### 三声部

| slot | 位置 | 内容 |
|---|---|---|
| 0 | 导体 −Z 侧 | 旋律（每 tick 最高音） |
| 1 | 导体 +Z 侧 | 低音（每 tick 最低音） |
| 2 | 导体正上方 | 底鼓（谱子里有 basedrum 时） |

### 幽灵预览

选好起点和朝向后，机器位置会浮出**半透明的真实方块模型**——
提前看清长什么样、材料够不够、会不会超出声音传播半径。

只渲染「外壳」（至少一面朝空气的方块），3 万方块的机器渲染量降到 20~30%。

### 游戏内文件浏览器

不用手敲路径。自绘的文件浏览器，可以浏览目录，也能**一键搜索本机所有 `.nbs`**
（扫 Downloads / Desktop / Music / Documents 等，深度 4 层）。

> 为什么不用系统文件对话框：Minecraft 用 LWJGL 管窗口，
> AWT 的模态对话框在多数系统上抢不到焦点，独显全屏下甚至完全不显示。

---

## 安装

**前置**：Minecraft **1.21.1** + Fabric Loader 0.16+ + Fabric API

### 下载

| 渠道 | 地址 |
|---|---|
| **GitHub** | [nbm-1.0.0.jar](https://github.com/gtdp-05/NBM-NoteBlockMachine/releases/download/v1.0.0/nbm-1.0.0.jar) |
| **国内（蓝奏云）** | [jellycat.lanzoum.com/b0md0pmxg](https://jellycat.lanzoum.com/b0md0pmxg)　密码 `0000` |

### 安装

```
.minecraft/mods/
└── nbm-1.0.0.jar
```

就这一步。首次启动会自动把示例曲目释放到 `config/noteblockmusic/`（不覆盖已有文件）。

---

## 用法

### 1. 弄一个 .nbs

[noteblock.world](https://noteblock.world) —— 官方社区，海量成品（需要登录下载）。

**注意选 `.nbs` 不是 `.mid`**——MIDI 通常小得多，编曲也简化了。

### 2. 加载并转换

按 `N` 打开面板：

```
┌──────────────────┬─────────────────────────────┐
│ 曲目              │ [形状：U]      [鼓：关]      │
│  ▸ FlowerAuto     │ [密度 −] 密度 56 [密度 ＋]   │
│  ▸ 新加载的歌_u    │                             │
│                  │ 尺寸  57 × 2 × 47            │
│ [加载 .nbs 文件…] │ 最远  37 格  ✅              │
│ [重新转换]        │ 站位  东 28、南 23           │
│                  │                             │
│                  │ 用料                         │
│                  │ [音符盒]×444  [中继器]×314   │
├──────────────────┴─────────────────────────────┤
│       [试摆]      [建造]      [打开文件夹]      │
└────────────────────────────────────────────────┘
```

点 **「加载 .nbs 文件…」** → 文件浏览器里选谱子 → 自动完成：

```
复制到 config/noteblockmusic/  →  转换  →  列表刷新并选中新文件
```

改了形状/密度/鼓之后点 **「重新转换」**，不用重新选文件。

### 3. 摆

![幽灵预览](docs/preview.png)

点「试摆」回到游戏：

| 操作 | 效果 |
|---|---|
| 右键一个方块 | 定起点（亮青框标记，机器压在它上方） |
| 右键相邻方块 | 定朝向（红条指出方向） |
| `↑` | 在「朝向 / 密度」之间切换 |
| `← →` | 调整当前项 |
| `↓` | 确认建造 |
| `Esc` | 退出 |

确认后机器直接铺下去，**拉起点那根拉杆就开始播放**。

---

## 一些实现细节

### 中继器朝向

`facing` 是**从输出侧指向输入侧**，也就是背对输出。

```java
往 +X 输出 -> facing=west
往 -X 输出 -> facing=east
```

（Wiki: *"The direction from the output side to the input side"*）

### 折返用红石粉，不用中继器

红石粉 0 延迟，中继器每格 +0.1 秒。用中继器折返会把整首曲子拖慢。
超过 12 格才补一个中继器补强信号。

### 音符盒能当导体

音符盒是实心方块，被中继器强充能后能把充能转交给下一个中继器，
所以可以直接串在主干上，Z 宽度只有 1。

但**红石粉不能连被充能的导体**——它只认红石粉和红石电源（中继器/火把/拉杆）。
所以折返处必须让红石粉直接接中继器的输出端。

### NBS 格式的四个坑

写解析器时踩的，每个都能让整个文件错位：

| 坑 | 真相 |
|---|---|
| **小端序** | Java 的 `DataInputStream` 是大端。`1678 = 0x068E` 会被读成 `36358 = 0x8E06` |
| **嵌套跳跃流** | 不是平铺循环，是外层 jump 给 tick、内层 jump 给 layer 的双层结构 |
| **v4+ 音符 8 字节** | `inst / key / vel / pan / short pitch`，pitch 是 2 字节不是 1 字节 |
| **`loop_start` 从 v4 就有** | 按 v6 判断会漏读 2 字节，后面全部错位 |

### .nbm 格式

gzip + JSON，解析只要 30 行：

```json
{
  "format": "nbm/1",
  "mc": "1.21.1",
  "name": "song",
  "size": [57, 2, 47],
  "origin": [0, 1, 0],
  "palette": ["minecraft:note_block[instrument=pling,note=12,powered=false]", "..."],
  "data": [x, y, z, paletteIndex, ...],
  "notes": 444,
  "tickLen": 576
}
```

`data` 扁平，按 **Y → Z → X** 排序——保证先摆下层，
避免红石粉更新顺序错乱导致链路断。

`origin[1]` 是元件层高度，放置时让机器对齐玩家脚下。

### 48 格传播半径

音符盒声音最远传 48 格。机器越大，站中心听不全的概率越高：

```
中心到最远角 = sqrt((X/2)² + (Z/2)²)   ≤ 48 才能站中心听全
```

面板上的「最远 XX 格」就是算这个，超了标红。折得越「方」越省半径。

---

## 命令

```
/nbm list                        列出所有 .nbm
/nbm place <文件> [rot] [x y z]  直接铺设
/nbm preview <文件> [rot]        报尺寸/方块数
/nbm undo                        撤销上一次铺设
/nbm unforce                     取消自动加的区块强制加载
/nbmp <文件> [rot]               命令行版预览
/nbmp off                        关闭预览
```

`rot` = 0/1/2/3 → 0°/90°/180°/270°

---

## 代码结构

| 类 | 作用 |
|---|---|
| `NbsParser` | NBS 二进制解析（小端、嵌套跳跃流） |
| `Layout` | 布局引擎：中继器链、U 形折返、音色分区、三种模式 |
| `NbsConverter` | NBS → .nbm 完整流程 |
| `NbmData` | 读 .nbm，解析 blockstate |
| `Placer` | 服务端铺设：分批（8192/tick）+ 静默 + 区块强制加载 + 撤销 |
| `GhostModel` | 预览：外壳计算 + 方块模型渲染 |
| `PreviewController` | 三步交互状态机（选点 → 定朝向 → 调参） |
| `NbmScreen` | 图形面板 |
| `FileBrowserScreen` | 游戏内文件浏览器 + 本机搜索 |
| `SampleInstaller` | 首次启动释放内置示例 |
| `SelfTest` | 脱离游戏的自测入口 |

改布局算法后不用开游戏：

```bash
java -cp nbm-1.0.0.jar dev.nbm.SelfTest "song.nbs" out/
```

输出会打印解析统计、三种形状的生成结果、以及 .nbm 回读校验。

---

## 已知限制

- **只有 1.21.1** —— 音符盒参数和渲染 API 每个版本都在变
- **单音色 25 个半音** —— 跨音区处音色会突变，这是物理限制
- **声音传 48 格** —— 机器太大站中心听不全，面板会提示
- **立体模式层间可能断链** —— 优先用 U 形或直线
- **只吃 .nbs** —— MIDI 还没接进 Java 版（可以先在 NBS 里导入 MIDI 再导出）

---

## 致谢

- [OpenNBS / NoteBlockStudio](https://github.com/OpenNBS/NoteBlockStudio) —— NBS 格式的规范来源
- [OpenNBS / pynbs](https://github.com/OpenNBS/pynbs) —— 早期原型用它验证过格式理解
- [noteblock.world](https://noteblock.world) —— 谱子社区，示例曲目来自这里

## License

MIT
