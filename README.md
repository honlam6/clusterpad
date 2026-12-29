<div align="center">

# ClusterPad

**宝骏悦也 Plus（SGMW E260S）组合仪表开源定制引擎与车机联动控制中心**

[![Release](https://img.shields.io/github/v/release/honlam6/ClusterPad?style=flat-square&color=2575fc)](https://github.com/honlam6/ClusterPad/releases/latest)
[![License: PolyForm Noncommercial](https://img.shields.io/badge/License-PolyForm%20Noncommercial%201.0.0-orange.svg?style=flat-square)](./LICENSE)
[![CI](https://img.shields.io/github/actions/workflow/status/honlam6/ClusterPad/release.yml?style=flat-square&label=CI%20%26%20Build)](https://github.com/honlam6/ClusterPad/actions)
[![Platform](https://img.shields.io/badge/Cluster-AMT630HV100%20%7C%20FreeRTOS%20%2B%20AWTK-0e9f6e?style=flat-square)](#-系统架构)
[![HeadUnit](https://img.shields.io/badge/HeadUnit-Android%209%20%7C%20Zero--Root%20FOTA-6366f1?style=flat-square)](#-快速上手)

*为 1280×480 全液晶仪表打造：统一导航卡（限速牌 + 红绿灯内嵌）· 原生左翼圆角歌词/行程电耗子页 · 640×352 高清投屏 · 硬件日夜同步 · 手机扫码控台*

</div>

---

> [!CAUTION]
> ## ⚠️ 免责声明与适用车型说明（必读 / Disclaimer）
>
> 1. **仅供个人学习与技术研究**：本项目采用 **PolyForm Noncommercial License 1.0.0**（非商业许可），**仅限个人学习、研究与非商业交流**，与上汽通用五菱（SGMW）及其关联方无任何官方隶属、授权或合作关系，禁止用于任何商业盈利、收费刷机或违规用途。
> 2. **仅在单一车型实车验证**：本项目目前**仅在「2024 款宝骏悦也 Plus 旗舰版（SGMW E260S）」**上完成完整实车测试与日常使用验证。**其他年份、配置、版本或同平台车型均未实测**，其仪表固件函数偏移、硬件屏幕及协议可能存在差异，**切勿盲目刷写！**
> 3. **刷写风险完全自负**：本项目涉及对原厂组合仪表固件（UPDF / ROMA）的逆向分析、资源替换、内存补丁及车机联动。刷写固件存在导致仪表黑屏、变砖、功能异常或影响原厂质保的风险；强制刷入（「坚持刷入」）仅在用户明确知悉风险后自行选择。**下载、编译、安装、使用或刷写本项目的全部技术、法律及行车安全风险均由用户自行承担，作者与贡献者不对任何直接或间接损失承担责任。**
> 4. **行车安全红线**：
>    - 刷写或回滚固件前，务必将车辆**停放于安全位置、挂入 P 挡、拉紧手刹并保持供电稳定**，提前准备**原厂备份与 FAT32 回滚 U 盘**；
>    - **严禁在车辆行驶过程中操作本软件、调整布局、刷写固件或观看投屏画面**，请始终遵守交通法规、专注安全驾驶。
> 5. **首次启动与每次刷写前均需勾选确认**：App 会在首次启动及每次刷写/回滚前弹出免责确认框，请认真阅读后再操作。

---

## ✨ 核心功能（App v4.9 / 内置固件 v4.3）

| 模块 | 能力亮点 |
| --- | --- |
| **🧭 统一导航卡 + 限速牌 + 红绿灯胶囊** | 导航卡下移至 **`y=96`** 彻底避开 `P R N D` 档位；内置高德被动 `JsonProtocolService` AIDL 桥接（零拉起）+ 无障碍读屏碎片合并；`NavLimitSign.png` 限速牌嵌于卡片右侧；红绿灯倒计时（`custom_dyn_1`）改用屏幕绝对坐标居中胶囊底板，告别悬浮错位。 |
| **📊 原生左翼子页（歌词 / 行程电耗 / 充电监控）** | Hook #4 原生 3/4/5 功能块轮转：第 4 块同步歌词 + 封面 + 进度条；第 5 块纯整数 5Hz 梯形积分实时行程/平均电耗/动能回收/峰值功率（40B `sub 28` 快照）；v4.3 为左右子页加上**圆角底卡（`round_radius=20`）**与 `Montserrat_Semi_Bold` 大字粗体，复杂壁纸下依然清晰。 |
| **🛠️ 全新深色座舱 UI & 5 步刷写中心** | 顶部升级为紧凑分段胶囊栏（`联动` / `外观` / `刷写` / `控台`）；刷写中心新增 **`v4.3 全功能版`** 状态卡、**5 步横向进度指示条**（`1 打包` → `2 体检` → `3 上传` → `4 校验` → `5 安装`）、等宽耗时/体积/SHA-256 摘要 readout 与 `116` 超时心跳提示。 |
| **🖥️ 多引擎后台投屏 & 流畅度优化** | 支持选择 **自动优选 / 高德离屏(后台) / 虚拟副屏(后台·实验) / 录屏高速(前台) / ADB 截图(兜底)**；高德 `AutoSimilarWidgetService` 与虚拟副屏 `VirtualDisplay` 可尝试真后台投屏不抢前台，`MediaProjection` 走 `640×352` GPU 硬件直缩（免 12MB 拷贝，上限提至 25fps）；内置 **「🧪 探测投屏」** 与分项耗时日志（`cap`/`enc`/`send` ms），方便实车测速分析。 |
| **🪟 画中画实时拖拽/缩放 + 零遮挡预设** | 可在车机左侧实时预览框中**直接拖动调整画中画位置（X/Y）**，并**拖动右下角 `↘` 手柄实时缩放尺寸（W/H）**；全部 5 套座舱预设已按 `driving_page.bin` 实测边界重排，避开 `MainGear` 与 `NomCar` 车模。 |
| **⚡ 上传壁纸实时热推预览（sub 26）** | 固件 **v3.9+** 新增 TCP `10004` `sub 26` 分片 JPEG 热推协议（`DrivingBg` 已改 `draw_type="scale"`，优先 `1280×480`，堆不足自动回退 `640×240`）；上传壁纸后秒推仪表内存预览，**免重刷 15MB 固件**。<br>*注意：仅内存生效，断电重启需重连 1–2s 补推；满意后建议在「刷写」重新打包刷写固定到仪表。* |
| **📐 完整素材尺寸与 30 层车灯坐标表** | 详见 [`ASSETS_SPEC.md`](./ASSETS_SPEC.md)，同时内置于车机「外观」弹窗与手机控台 `/api/assets/spec`，完整标明壁纸、徽章（收 `256×256` 自动合成 **`158×39` / `67×25`**）以及全部 30 层 `NomCar*.png` 原厂/定制 `(x, y)` 与 `light_shifts` 偏移量。 |
| **🌗 硬件级「跟随车机」日夜同步** | 仪表固件直接读取原厂日夜状态寄存器（`0x2207dfe0`），通过双向通道毫秒级通知车机，白天黑字 / 夜间白字与壁纸 100% 同步原厂仪表（已精简移除「紫夜」模式）。 |
| **🎨 分项素材打包 & 变更提醒** | 壁纸/图标/车模在「刷写」支持独立选择 **原厂 / 内置定制 / 我的自选**；上传、重置或修改素材后，车机与手机控台顶部会显示 **「有未刷写变更」** 醒目横幅并自动作废旧安装包。 |
| **📱 独立「控台」页签** | App 启动自动开启局域网手机控台（18080 端口），展示大号二维码与服务开关，支持**壁纸裁切热推、图标重置、30 层车模导入、主题套装导出/导入、素材规范查看、投屏探测、OTA 提取与日志过滤**（含 `MAPSURF`/`VDISP`/`WP_LIVE`/`CAST_PROBE`）。 |
| **🛡️ 真实车型探测 + 分层安全门禁** | 读取 `ro.product.*` 与仪表原始 `cmd 112` 十六进制/ASCII 版本响应，并校验固件 `HWID`；**硬门禁（绝不可绕过）**：车速 `> 0.5 m/s`、损坏/炸弹包、无效 UPDF 容器、三重 CRC 失败；**可二次确认「坚持刷入」**：车型/HWID/代码哈希/`mcuapp.bin`/模式/备份不匹配。 |
| **📦 一键 OTA 包提取 & 车型指纹** | 扫描常见目录及 `/cache`、`/otadata`、`/data/ota*`、`/data/fota`（含只读 `LocalAdb` 兜底），打包候选仪表 OTA 文件 + `getprop` + `cmd 112` + 诊断日志，可通过手机控台 `/api/ota/download` 下载；**默认不脱敏**，提供可选脱敏勾选框。 |
| **🔄 自动检测更新 & ADB 自升级** | 启动后静默检测（也可手动点击），校验 `SHA256SUMS.txt` 与 APK 签名一致后优先通过 `LocalAdb` 后台更新，失败回退系统安装器或手机控台下载。<br>*注：仓库若处于 **Private** 私有状态，可通过 Cloudflare Worker 更新代理或转为 **Public** 后生效（改名后可在 `⚙ 高级` 修改）。* |

---

## 🧭 适配与实测矩阵

| 车型 / 配置 | 仪表硬件 / 软件基准 | 实测状态 | 备注 |
| --- | --- | --- | --- |
| **2024 款宝骏悦也 Plus 旗舰版 (E260S)** | AMT630HV100 · FreeRTOS + AWTK (`1280×480`) | ✅ **已实车验证** | 日常使用稳定，App v4.9 配套全功能固件 v4.3（基于 v4.0 稳定底包重编，待实车复核刷写与圆角底卡） |
| 2024 款悦也 Plus 智尊版 / 其他配置 | 待验证 | ❓ **未实测** | 请先用 App 「控台」页「OTA 提取」获取指纹，欢迎提交 Issue / PR |
| 其他年份悦也 Plus / SGMW 同平台车型 | 待验证 | ❓ **未实测** | 严禁直接盲刷本项目二进制固件，欢迎协作适配 |

### 其他车型是否需要反编译？
- **纯资源换皮（`assets-only`）**：不需要反编译。只需提取对应车型的原厂 `instrument.zip` / `update.bin`，用 `repack.py` 直接解包/重打包 `UPDF v3 + ROMA` 资源与三重 CRC。
- **完整动态引擎（`full`）**：**不能直接往固件末尾追加代码**。必须反汇编该车型的 `app` 段，重新确认 3 个 Hook 注入点、外部符号地址、日夜寄存器（E260S 为 `0x2207dfe0`）以及末尾空闲 `0xFF` 空间后才可编译适配。

---

## 🆘 FAT32 U 盘官方回滚救砖教程（务必收藏）

如果刷写后出现异常、黑屏或想彻底恢复原厂，请按以下步骤操作：

1. 准备一个 **FAT32 格式** U 盘（建议 8–32 GB，单分区 MBR）。
2. 从 Release 下载 `udisk_rollback_V1.13.zip` 并解压，确认 U 盘**根目录**直接是 **`update/`** 文件夹：
   ```text
   U盘根目录/
   └── update/
       ├── instrument.zip
       ├── instrument.zip.md5      # 内容格式：<UPPERCASE_MD5>  instrument.zip
       ├── instrument_versions.txt # SW:V1.13
       ├── md5.txt                 # 内容格式：<UPPERCASE_MD5>
       └── update_config.txt
   ```
3. 车辆**安全停放、挂 P 挡、拉手刹**，将 U 盘插入车机数据 USB 口。
4. 在车机系统升级/工程模式中选择 **U 盘升级**，或等待系统弹出升级提示后确认。
5. 等待仪表刷写完成并自动重启（期间**切勿断电或拔出 U 盘**）；重启后即恢复原厂仪表系统。

---

## 🚀 快速上手

### 1. 下载正式版安装包
前往 [GitHub Releases](https://github.com/honlam6/ClusterPad/releases/latest) 下载由 GitHub Actions 自动编译并签名的正式包：
- `ClusterPad-v4.9-full.apk` — 车机端控制中心（v4.9，内置 **v4.3** 全功能固件与原厂参考镜像，已内置 `honlam6/ClusterPad` 自动更新源）
- `udisk_custom-v4.9.zip` — U 盘直刷完整版固件包（包含 `update/` 标准目录结构，内嵌 v4.3 固件）
- `udisk_rollback_V1.13.zip` — 原厂回滚救砖包（**建议随车 U 盘常备**）
- 其余可选产物：`firmware-full-v4.9.zip`（完整动态包）、`firmware-recovery-v4.9.zip`（恢复包）、`firmware-assets-v4.9.zip`（纯资源安全包）、`SHA256SUMS.txt`（校验表）

### 2. 高德地图车机版（Amap Auto）导航联动实测与解决方案
- **实测现象**：在 LingOS 车机系统上，高德车机版默认发送的标准导航广播 `AUTONAVI_STANDARD_BROADCAST_SEND` 会被系统权限策略拦截（logcat 报 `Permission Denial: not allowed to send broadcast AUTONAVI_STANDARD_BROADCAST_SEND, uid=10042`），导致仅依赖广播的第三方 App 无法获取导航转向/路名/红绿灯信息。
- **本项目已验证的解决方案（`AmapJsonAidlBridge.java`）**：
  1. **被动 AIDL 桥接**：以 `bindService(..., 0)`（**不使用 `BIND_AUTO_CREATE`**，绝不后台强制拉起高德）直连 `com.autonavi.amapauto` 的 `JsonProtocolService`。
  2. **注册回调接收实时推送**：仅通过 `tx2` 注册 `IJsonProtocolReceiveInterface` 回调，被动接收 `protocolId=30407`（`GuideInfoModel`：转向图标、距离、路名、剩余里程/时长、ETA、限速）和 `protocolId=80189`（红绿灯倒计时）。
  3. **禁止主动 `tx1` 轮询**：实测向 `JsonProtocolService` 主动发 `tx1` 请求会触发高德内部每 10 秒拉起一次 `MainMapActivity`，现已彻底移除主动轮询，改为纯被动等待推送。
  4. **多重兜底**：同时保留内置 `psmap` AIDL 回调（`com.sgmw.navigation.NavigationService`）与无障碍读屏碎片合并兜底，确保无论使用高德车机版还是原厂导航都能稳定上屏。

### 3. 四页签极简操作
1. **联动**：权限引导、座舱风格（`现代极简` / `全能融合` / `歌词剧场`）、多引擎投屏（自动优选/高德离屏/虚拟副屏/录屏高速/ADB截图）与 **「🧪 探测投屏」**、可折叠画中画微调（也可直接在左侧预览框拖动/缩放）、日期/歌词/原生功能块开关。
2. **外观**：白天/夜间壁纸裁剪上传（自动通过 `sub 26` 热推到仪表内存预览，建议满意后刷写固定）、模式图标替换与重置、30 层车模导入、**完整素材尺寸与 30 层车灯坐标参考表**（[`ASSETS_SPEC.md`](./ASSETS_SPEC.md)）。
3. **刷写**：**5 步横向进度条**（`1 打包` → `2 体检` → `3 上传` → `4 校验` → `5 安装`）、等宽耗时/体积/SHA-256 摘要、车型指纹与 `cmd 112` 探测、壁纸/图标/车模分项来源选择（**原厂 / 内置定制 / 我的自选**）、7 项安全体检、二次确认「坚持刷入」与 FAT32 回滚教程入口。
4. **控台**：常驻大号扫码二维码、控台地址复制与开关、**OTA 包提取 & 车型指纹**（含可选脱敏勾选）、内置官方源检测更新、免责/关于与回滚教程。

---

## 📱 手机控台 & 主题套装规范

扫描「控台」二维码进入 Web 控制台，包含三个页面：
1. **⚡ 遥控设置**：座舱风格、日夜配色、日期/歌词/字号/偏移、选择投屏 App、画中画尺寸/位置/透明度、推荐最佳布局。
2. **🎨 壁纸 / 图标 / 车模 & 套装**：1280×480 画布裁切上传、256×256 模式图标上传与重置、30 层车模 `.zip` 上传、主题套装打包导出/导入（兼容含子目录的 `.zip`）。
3. **📋 诊断日志 & 工具**：按模块（含 `OTA` / `UPDATE`）过滤日志、一键复制/下载 `.txt`、**OTA 提取扫描与下载**、已下载更新 APK 下载。

### 主题套装 `.zip` 标准目录结构（导入时强制校验）
```text
clusterpad_pack.zip
├── manifest.json             # 套装元信息（可选）
├── wallpapers/
│   ├── day.png               # 白天壁纸（自动严格规范为 1280×480 8-bit RGBA PNG）
│   └── night.png             # 夜间壁纸（自动严格规范为 1280×480 8-bit RGBA PNG）
├── icons/
│   ├── eco.png               # 经济模式图标（自动规范为 256×256 8-bit RGBA PNG）
│   ├── std.png               # 标准模式图标（自动规范为 256×256 8-bit RGBA PNG）
│   └── spt.png               # 运动模式图标（自动规范为 256×256 8-bit RGBA PNG）
└── nomcar/
    └── *.png                 # 30 层车模完整图层（按底包严格校验 30/30 尺寸一致）
```

---

## 🏗️ 系统架构

```text
┌──────────────────────────────────────┐         USB RNDIS (192.168.2.99 ↔ 192.168.2.100)
│     车机 Android 9 (ClusterPad v4.9) │
│  • 实时控制 / 日夜 / 歌词 / 导航      │ ══ TCP 10004 (双向控制 / sub25-28 / 心跳 / ACK) ════► ┌──────────────────────────────────┐
│  • 投屏 & 壁纸热推 (sub 26 WPLV)      │ ══ UDP 10005 (1360B 分片 + CRC32 + ACK/NACK) ══════════► │  组合仪表 AMT630HV100 (ARMv7)    │
│  • 手机控台 (HTTP 18080) & OTA 提取   │                                                           │  • FreeRTOS + AWTK + Vivante GPU │
│  • 7 项体检 + 分层强刷 + FOTA 引擎    │ ══ TCP 10003 (FOTA 升级 / 112 版本探测) ═══════════════► │  • 4-Hook 纯 C 主线程安全引擎     │
└──────────────────────────────────────┘                                                           │  • graphic_buffer_t 安全读写锁   │
                                                                                                   └──────────────────────────────────┘
```

### 仓库目录
- [`firmware/`](./firmware/) — 纯 C 仪表固件引擎（`cp_firmware.c`、`cp_trampoline.s`、`tjpgd_mini.h`）、静态链接器（`link_stub.py`）、主机端 ASan/UBSan/TSan 测试（`test_firmware_host.c`）、UPDF/ROMA 打包工具（`build_dynamic.py`）与标准化 U 盘包（`udisk_packages/`）。
- [`android-app/`](./android-app/) — 车机端零依赖原生 Android 工程（`src/com/clusterpad/`，Java 8 语法 / minSdk 28）、构建脚本（`build_apk.sh`）与 JVM 单元测试套件（`tests/`）。
- [`analysis/`](./analysis/) — 固件逆向分析笔记（`ANALYSIS.md`）与 Capstone 4-Hook 二进制安全校验脚本（`verify_stub.py`）。

---

## 🛠️ 本地构建与自动化测试

```bash
# 1. C 固件引擎主机端测试（ASan + UBSan + TSan）
clang -O1 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
clang -O1 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan

# 2. 交叉编译全部 ARMv7 固件变体（full / recovery / assets-only）并同步 Android 底包与 SHA-256 清单
python3 firmware/build_dynamic.py --mode=all

# 3. 验证 4-Hook 汇编与外部符号白名单（需安装 python3-capstone）
python3 analysis/verify_stub.py

# 4. 运行 Android 纯 Java + 协议/安全/排版/采样回归测试
bash android-app/tests/run_tests.sh

# 5. 构建车机端 APK
cd android-app && bash build_apk.sh
```

---

## 🤝 参与贡献

- 🐛 **反馈问题 / 提交新车型指纹**：请通过「控台 → OTA 包提取 & 车型指纹」或诊断日志导出压缩包/`.txt` 附在 Issue 中（**公开发布建议勾选脱敏**）。
- 🚗 **多车型适配 / 主题套装 / 新功能**：请阅读 [CONTRIBUTING.md](./CONTRIBUTING.md) 后提交 Pull Request。
- 📝 **文档同步约定**：每次重要变更后请同步更新 [HANDOVER.md](./HANDOVER.md)。

---

## 📄 开源协议

本项目采用 **[PolyForm Noncommercial License 1.0.0](./LICENSE)**（非商业许可协议，官方文本见 <https://polyformproject.org/licenses/noncommercial/1.0.0/>）。
仅限个人学习、技术研究与非商业用途，严禁用于任何商业盈利、收费刷机或未经授权的商业分发。
