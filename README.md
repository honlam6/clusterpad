<div align="center">

# ClusterPad

**宝骏悦也 Plus（SGMW E260S）组合仪表开源定制引擎与车机联动控制中心**

[![Release](https://img.shields.io/github/v/release/honlam6/clusterpad?style=flat-square&color=2575fc)](https://github.com/honlam6/clusterpad/releases/latest)
[![License: PolyForm Noncommercial](https://img.shields.io/badge/License-PolyForm%20Noncommercial%201.0.0-orange.svg?style=flat-square)](./LICENSE)
[![CI](https://img.shields.io/github/actions/workflow/status/honlam6/clusterpad/release.yml?style=flat-square&label=CI%20%26%20Build)](https://github.com/honlam6/clusterpad/actions)
[![Platform](https://img.shields.io/badge/Cluster-AMT630HV100%20%7C%20FreeRTOS%20%2B%20AWTK-0e9f6e?style=flat-square)](#-系统架构)
[![HeadUnit](https://img.shields.io/badge/HeadUnit-Android%209%20%7C%20Zero--Root%20FOTA-6366f1?style=flat-square)](#-快速上手)

*为 1280×480 全液晶仪表打造：v6.8 极致瘦身（APK ≈ 0.63MB）宿主端单源渲染 + 仪表硬件 MFC JPEG 解码 · 8 套原创旗舰风格 · 5 层壁纸光学合成 · 11 个可调控件自由拖放 · 30 层车模灯位像素对齐 · 全量警示灯/胎压温度 · WP7 原生 4:2:2/4:4:4 JPEG 编码 · 车模壁纸免重刷秒生效*

</div>

---

## 🖼️ v6.0 单源渲染效果与 8 套原创旗舰风格（1280×480）

> 预览图与真机渲染 **100% 同源**（`ClusterRenderEngine` + `ClusterStyle` 通过 AWT/Android 双后端共用同一套绘制代码）。

| **Horizon Pro · 星际视界（夜 / 昼）** | **Taycan Chrono · 泰坎双环（夜 / 昼）** |
| :---: | :---: |
| ![Horizon Pro Night](./docs/previews/v6/v6_horizon_pro_night.png) | ![Taycan Chrono Night](./docs/previews/v6/v6_taycan_chrono_night.png) |
| **Aurora Wing · 极光翼境（夜 / 昼）** | **Vinyl Stage · 黑胶剧场（夜 / 昼）** |
| ![Aurora Wing Night](./docs/previews/v6/v6_aurora_wing_night.png) | ![Vinyl Stage Night](./docs/previews/v6/v6_vinyl_stage_night.png) |
| **Cyber Track · 赛道竞速（夜 / 昼）** | **Minimalist Zen · 极简禅意（夜 / 昼）** |
| ![Cyber Track Night](./docs/previews/v6/v6_cyber_track_night.png) | ![Minimalist Zen Night](./docs/previews/v6/v6_minimalist_zen_night.png) |
| **Aero HUD · 战机平显（夜 / 昼）** | **Retro Pixel · 复古电玩（夜 / 昼）** |
| ![Aero HUD Night](./docs/previews/v6/v6_aero_hud_night.png) | ![Retro Pixel Night](./docs/previews/v6/v6_retro_pixel_night.png) |

全部 16 张昼/夜预览图见 [`docs/previews/v6/`](./docs/previews/v6/)（含壁纸光学管线示例 `v6_horizon_pro_wallpaper_demo.png`）。

---

> [!CAUTION]
> ## ⚠️ 免责声明与适用车型说明（必读 / Disclaimer）
>
> 1. **仅供个人学习与技术研究**：本项目采用 **PolyForm Noncommercial License 1.0.0**（非商业许可），**仅限个人学习、研究与非商业交流**，与上汽通用五菱（SGMW）及其关联方无任何官方隶属、授权或合作关系，禁止用于任何商业盈利、收费刷机或违规用途。
> 2. **仅在单一车型实车验证**：本项目目前**仅在「2024 款宝骏悦也 Plus 旗舰版（SGMW E260S）」**上完成完整实车测试与日常使用验证。**其他年份、配置、版本或同平台车型均未实测**，其仪表固件函数偏移、硬件屏幕及协议可能存在差异，**切勿盲目刷写！**
> 3. **刷写风险完全自负**：本项目涉及对原厂组合仪表固件（UPDF / ROMA）的逆向分析、内存补丁及车机联动。刷写固件存在导致仪表黑屏、变砖、功能异常或影响原厂质保的风险；强制刷入（「坚持刷入」）仅在用户明确知悉风险后自行选择。**下载、编译、安装、使用或刷写本项目的全部技术、法律及行车安全风险均由用户自行承担，作者与贡献者不对任何直接或间接损失承担责任。**
> 4. **行车安全红线**：
>    - 刷写或回滚固件前，务必将车辆**停放于安全位置、挂入 P 挡、拉紧手刹并保持供电稳定**，提前准备**原厂备份与 FAT32 回滚 U 盘**；
>    - **严禁在车辆行驶过程中操作本软件、调整布局、刷写固件或观看投屏画面**，请始终遵守交通法规、专注安全驾驶。
> 5. **首次启动与每次刷写前均需勾选确认**：App 会在首次启动及每次刷写/回滚前弹出免责确认框，请认真阅读后再操作。

---

## ✨ 核心功能（App v6.8 / 硬解显示引擎固件 v5.0）

| 模块 | 能力亮点 |
| --- | --- |
| **🚀 v5.0 宿主端全帧渲染 + 硬件 JPEG 解码** | 彻底告别盲调 AWTK 像素坐标！车机 Android `Canvas` 全帧渲染 `1280×480`（含静态背景层缓存与零拷贝 JPEG 推流），仪表 AMT630HV100 仅运行 **`3.7 KB` 极简双钩固件**调用硬件 `mfc_jpegdec` 直推 LCD Layer 0（关闭原厂 Layer 1），零 ROMA/AWTK 改动、默认首帧直进 v5。 |
| **🎨 8 套原创旗舰风格 + 11 个可调控件自由调布局** | 内置 **星际视界 / 泰坎双环 / 极光翼境 / 黑胶剧场 / 赛道竞速 / 极简禅意 / 战机平显 / 复古电玩** 8 套单源渲染风格（含旋转黑胶、7 段数码管、合成波网格、战术平显）与昼夜双配色；点「✏ 调布局」可拖拽/缩放 11 个控件，车机与手机控台动态读取同一风格注册表。 |
| **🚗 30 层车模 + 5 层壁纸光学管线（免重刷秒生效）** | 严格按 [`AssetSpec.java`](./android-app/src/com/clusterpad/AssetSpec.java) 坐标贴合四门/尾门/近远光/刹车/倒车/后雾/转向灯；自定义壁纸经 **Cover 裁剪 → 景深虚化 → 智能亮度压暗 → 渐晕/护眼带 → 自适应毛玻璃卡片** 5 层合成，支持压暗/虚化/卡片浓度实时微调与一键恢复默认（严格槽位隔离、绝不串图）。 |
| **🚦 全量原厂车况与 40+ 警示灯解码** | 固件经 TCP `10004` 以 20Hz 透传 `pkt10[112] + pkt11[56]` 原始车况，完整解码 40+ 故障/指示灯、13 路车门/灯具、四轮胎压温度、档位/驾驶模式、`+102.0 kW` 功率偏移与时钟（详见 [`docs/e260s_signal_map.md`](./docs/e260s_signal_map.md)）。 |
| **🧭 高德 / 车机导航 + 红绿灯 + 256×256 高清音乐** | 完整保留高德被动 `JsonProtocolService` AIDL（30407 + 80189，零拉起）、内置 `psmap` AIDL、无障碍碎片合并与规划页过滤；实时歌名、歌手、**256×256 ARGB_8888 高清不蒙雾专辑封面**、歌词三行与 `mm:ss` 播放进度同步。 |
| **🛡️ 分层安全门禁 + 原厂一键切回** | 车机 App / 手机控台一键切换原厂界面、原厂 FOTA 升级自动让权；保留全部 `SafetyGuard` 硬门禁（车速 `> 0.5 m/s`、炸弹包、UPDF、三重 CRC）与 FAT32 U 盘回滚包。 |
| **🪶 极致瘦身 + 固件云端按需下载（v6.2）** | APK 从 40.7MB 瘦身至 **约 0.63MB**（不再内置 15~20MB 固件包）；首次刷写 v5.0 / 恢复原厂时按 **Gitee Release → Worker → GitHub 镜像** 按需下载 `cluster_ICsystem_v5.zip` / `udisk_rollback_V1.13.zip`，强制 `SHA256SUMS.txt` 完整 SHA-256 + `SafetyGuard` 全套硬门禁体检；本地缓存 `fw_cache` 与 `/otadata` 原厂包优先复用；保留「手动选择本地升级包 / 导入原厂备份」离线兜底。 |
| **🔄 国内 Gitee 自动更新通道（v6.1）** | App 更新检查按 **Gitee Releases → Cloudflare Worker → GitHub + 国内镜像** 三级容错，下载强制 SHA-256 与签名校验；CI 在打 tag 后自动生成分类中文更新日志、同步代码/Tag 到 Gitee 并上传 APK 与 `SHA256SUMS.txt`。 |
| **📱 手机扫码控台 & 一键 OTA 提取** | 局域网 18080 端口手机控台（毛玻璃 SPA）支持 4fps 实时预览、8 套风格网格、原厂/v5 切换、3 种投屏形态、带**仪表安全区辅助线**的壁纸裁切、光学微调滑块、30 层车模、v5 链路诊断与 OTA/日志导出。 |
| **🧭 驾驶模式 & 开机/唤醒恢复（v6.1）** | 按实车遥测 ASCII 定义正确解码标准/ECO/ECO+/SPORT 驾驶模式并驱动全风格语义配色；开机/休眠唤醒自动刷新首帧并重检导航绑定；导航待机极简「巡航中」显示；充电状态需插枪或负功率确认，杜绝驻车误报。 |
| **⚡ 极致性能 & WP7 原生 JPEG** | 事件驱动渲染循环 + 场景指纹跳过静态重绘、投屏零逐像素循环（`copyPixelsFromBuffer` + Skia 单次缩放）、每帧零 Shader 分配、停止投屏释放 15~30MB 大位图；可选原生 `libcp_jpeg.so` 支持 4:2:2 / 4:4:4 编码（失败自动回退 Q92 4:2:0）。 |

---

## 🧭 适配与实测矩阵

| 车型 / 配置 | 仪表硬件 / 软件基准 | 实测状态 | 备注 |
| --- | --- | --- | --- |
| **2024 款宝骏悦也 Plus 旗舰版 (E260S)** | AMT630HV100 · FreeRTOS + AWTK (`1280×480`) | ✅ **已实车验证** | App v5.0 + 硬解引擎固件 v5.0 实车无闪烁稳定运行 |
| 2024 款悦也 Plus 智尊版 / 其他配置 | 待验证 | ❓ **未实测** | 请先用 App 「控台」页「OTA 提取」获取指纹，欢迎提交 Issue / PR |
| 其他年份悦也 Plus / SGMW 同平台车型 | 待验证 | ❓ **未实测** | 严禁直接盲刷本项目二进制固件，欢迎协作适配 |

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

> **识别不到回滚包排查**：① 确认已解压且没有多套一层 `udisk_rollback_V1.13/update/`（必须是 `U盘根目录/update/`），U 盘为单分区 MBR + FAT32；② 若仪表当前版本号仍显示 `V1.13`（v5.0 不改原厂版本号），普通离线升级可能跳过同版本号，可优先在 App 内点「恢复原厂」或「手动选择本地升级包」（支持直接选择 `udisk_rollback_V1.13.zip` 自动解压校验）。

---

## 🚀 快速上手（v5.0 三步即用）

### 1. 下载正式版安装包
前往 [GitHub Releases](https://github.com/honlam6/clusterpad/releases/latest) 下载由 GitHub Actions 自动编译并正式签名的发布包：
- `ClusterPad-v5.0-full.apk` — 车机端控制中心（v5.0，内置 **v5.0 硬解显示引擎固件** 与原厂参考镜像）
- `firmware-v5-v5.0.zip` — v5.0 硬解显示引擎刷机包（单刷一次即可，今后换样式/车模/壁纸无需再刷）
- `udisk_custom-v5.0.zip` — U 盘直刷 v5.0 固件包（标准 `update/` 目录结构）
- `udisk_rollback_V1.13.zip` — 原厂回滚救砖包（**建议随车 U 盘常备**）
- `firmware-full-v5.0.zip` / `firmware-recovery-v5.0.zip` / `firmware-assets-v5.0.zip` — 兼容旧版 v4 架构的完整 / 恢复 / 纯资源固件包
- `SHA256SUMS.txt` — 全部发布产物校验表

### 2. 三步启用 v5.0 仪表
1. 车机安装 `ClusterPad-v5.0-full.apk`，阅读并同意免责声明，授予通知监听权限。
2. 驻车挂 P 档拉手刹，进入 **「刷写」** 页签，点击 **`① 打包并体检 v5.0 硬解引擎固件`** → 勾选确认 → 点击 **`③ 开始刷写到仪表`**。
3. 刷写完成后仪表重启，保持本 App 在车机运行，3 秒内自动切入 v5.0 旗舰仪表（顶部状态胶囊显示绿色 `● v5.0 仪表已接管 · xx fps`）；随时在左侧预览下方一键切换 4 套风格、昼夜、副卡或拖拽调整 11 个控件（背景层除外）。

### 3. 高德地图车机版（Amap Auto）导航联动说明
- LingOS 拦截 `AUTONAVI_STANDARD_BROADCAST_SEND` 广播；本项目通过 `AmapJsonAidlBridge` 以 `bindService(..., 0)` 被动注册 `tx2` 回调接收 `30407`（引导）与 `80189`（红绿灯），绝不主动拉起高德，同时保留内置 `psmap` AIDL 与无障碍读屏兜底。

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
│   车机 Android 9 (ClusterPad v5.0)   │
│  • 1280×480 Canvas 全帧渲染          │ ══ TCP 10004 (CPV5 控制 / 204B 遥测 / 心跳 / ACK) ═══► ┌──────────────────────────────────┐
│  • 投屏画中画合入宿主 Canvas          │ ══ TCP 10006 (CPV5 1280×480 Baseline JPEG 帧流) ══════► │  组合仪表 AMT630HV100 (ARMv7)    │
│  • 手机控台 (HTTP 18080) & OTA 提取   │                                                           │  • FreeRTOS + AWTK + Vivante GPU │
│  • 7 项体检 + 分层强刷 + FOTA 引擎    │ ══ TCP 10003 (FOTA 升级 / 112 版本探测) ═══════════════► │  • 2-Hook 极简硬解显示引擎        │
└──────────────────────────────────────┘                                                           │  • MFC 硬件 JPEG 解码 → LCD L0   │
                                                                                                   └──────────────────────────────────┘
```

### 仓库目录
- [`firmware/`](./firmware/) — 纯 C 仪表固件引擎：v5.0 硬解显示引擎（`cp_v5_firmware.c`、`cp_v5_trampoline.s`、`cp_v5.ld`、`e260s_v5_syms.h`）、兼容旧版 v4 动态引擎（`cp_firmware.c`、`cp_trampoline.s`、`tjpgd_mini.h`）、静态链接器（`link_stub.py`）、主机端 ASan/UBSan/TSan 测试（`test_v5_host.c`、`test_firmware_host.c`）、UPDF/ROMA 打包工具（`build_v5.py`、`build_dynamic.py`）、逆向笔记（`ANALYSIS.md`）与标准化 U 盘包（`udisk_packages/`）。
- [`android-app/`](./android-app/) — 车机端零依赖原生 Android 工程（`src/com/clusterpad/`，含 `ClusterRenderEngine`、`Cpv5Transport`、`VehicleSignals` 等，Java 8 语法 / minSdk 28）、构建脚本（`build_apk.sh`）与 JVM 单元测试套件（`tests/`）。
- [`analysis/`](./analysis/) — 固件逆向分析脚本与 Capstone Hook 二进制安全校验脚本（`verify_stub.py`、`verify_e260s_v5_symbols.py`）。
- [`docs/`](./docs/) — v5.0 预览图（`previews/v5/`）、E260S 信号位图（`e260s_signal_map.md`）与 v5 架构设计/计划文档（`superpowers/`）。

---

## 🛠️ 本地构建与自动化测试

```bash
# 1. C 固件主机端测试（v4 引擎 + v5 硬解引擎，ASan/UBSan/TSan）
clang -O1 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
clang -O1 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan
gcc -DHOST_TEST -O1 -g -Wall -Wextra -Werror -fsanitize=address,undefined -Ifirmware firmware/test_v5_host.c firmware/cp_v5_firmware.c -lpthread -o /tmp/test_v5_asan && /tmp/test_v5_asan
gcc -DHOST_TEST -O1 -g -Wall -Wextra -Werror -fsanitize=thread -Ifirmware firmware/test_v5_host.c firmware/cp_v5_firmware.c -lpthread -o /tmp/test_v5_tsan && /tmp/test_v5_tsan

# 2. 交叉编译 v4 全部 ARMv7 固件变体（full / recovery / assets-only）并同步 Android 底包与 SHA-256 清单
python3 firmware/build_dynamic.py --mode=all

# 3. 交叉编译 v5.0 硬解显示引擎固件（update_v5.bin / cluster_ICsystem_v5.zip）
python3 firmware/build_v5.py

# 4. 验证 Hook 汇编与外部符号白名单（需安装 python3-capstone）
python3 analysis/verify_stub.py

# 5. 运行 Android 纯 Java + 协议/安全/排版/采样回归测试
bash android-app/tests/run_tests.sh

# 6. 构建车机端 APK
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
