<div align="center">

# ClusterPad

**宝骏悦也 Plus（SGMW E260S）组合仪表开源定制引擎与车机联动控制中心**

[![Release](https://img.shields.io/github/v/release/honlam6/e260s-clusterpad?style=flat-square&color=2575fc)](https://github.com/honlam6/e260s-clusterpad/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg?style=flat-square)](./LICENSE)
[![CI](https://img.shields.io/github/actions/workflow/status/honlam6/e260s-clusterpad/release.yml?style=flat-square&label=CI%20%26%20Build)](https://github.com/honlam6/e260s-clusterpad/actions)
[![Platform](https://img.shields.io/badge/Cluster-AMT630HV100%20%7C%20FreeRTOS%20%2B%20AWTK-0e9f6e?style=flat-square)](#-系统架构)
[![HeadUnit](https://img.shields.io/badge/HeadUnit-Android%209%20%7C%20Zero--Root%20FOTA-6366f1?style=flat-square)](#-快速上手)

*为 1280×480 全液晶仪表打造：640×352 无黑边高清投屏 · 硬件级日夜同步 · 居中歌词与专辑封面 · 手机扫码全功能控制台与主题套装*

</div>

---

> [!CAUTION]
> ## ⚠️ 免责声明与适用车型说明（必读 / Disclaimer）
>
> 1. **仅在单一车型实车验证**：本项目目前**仅在「2024 款宝骏悦也 Plus 旗舰版（SGMW E260S）」**上完成完整实车测试与日常使用验证。**其他年份、配置、版本或同平台车型均未实测**，其仪表固件函数偏移、硬件屏幕及协议可能存在差异，**切勿直接盲目刷写！**
> 2. **涉及厂商系统修改，风险自负**：本项目涉及对车辆原厂组合仪表固件（UPDF / ROMA）的逆向分析、自定义资源替换与内存补丁，以及车机端应用联动。刷写固件存在导致仪表黑屏、变砖、功能异常或影响原厂质保的风险。**任何下载、编译、安装或刷写本项目的行为，均视为用户已充分理解并自行承担全部技术、法律及行车安全风险，作者与贡献者不对任何直接或间接损失承担责任。**
> 3. **行车安全红线**：
>    - 刷写或回滚固件前，务必将车辆**停放于安全位置、挂入 P 挡并保持供电稳定**，且先完成**原厂固件备份**；
>    - **切勿在车辆行驶过程中操作本软件、调整布局或观看投屏画面**，请始终遵守交通法规、专注安全驾驶。
> 4. **开源性质与欢迎适配 PR**：本项目按 **GNU GPL v3.0** 协议开源，仅供学习、研究与个人非商业折腾交流，与上汽通用五菱（SGMW）无任何官方关联。**欢迎拥有其他配置/年份车型的开发者在做好原厂备份的前提下提交测试报告（Issue）或机型适配 Pull Request！**（详见 [CONTRIBUTING.md](./CONTRIBUTING.md)）

---

## ✨ 核心功能（v3.7）

| 模块 | 能力亮点 |
| --- | --- |
| **🖥️ 任意车机 App / 画面高清投屏** | 支持自选车机上任意已安装 App 或当前屏幕，**640×352 高清无黑边** UDP 分片传输 + 2×2 区域抗锯齿采样；默认保持 1:1 正确比例（居中裁满 / 完整不变形），持久 ADB 长连接 + 帧间让出机制彻底告别车机卡顿。 |
| **🪟 画中画自由布局 + 最佳预设** | 支持自由调节画中画 **宽度 / 高度 / X / Y 位置** 与 **硬件透明混合（30%–100%）**，一键套用「推荐最佳布局」（居中 `544×300`，零遮挡原厂胎压、时速、档位与底部日期）；支持整屏/左侧主窗/右侧卡片及自定义框选截屏区。 |
| **🌗 硬件级「跟随车机」日夜同步** | 仪表固件直接读取原厂日夜状态寄存器（`0x2207dfe0`），通过双向通道毫秒级通知车机，白天黑字 / 夜间白字与壁纸 100% 同步原厂仪表，同时保留手动强制切换。 |
| **🎵 实时歌词、专辑封面与座舱风格** | 内置「极简全景 / 全能融合 / 歌词剧场」三套无重叠布局，支持 18–44px 字号与时间偏移微调、超长歌名/歌手优雅截断、蓝牙 AVRCP 自动补全专辑封面；支持预览界面直接拖动日期/导航/歌词位置。 |
| **📱 手机扫码全功能控制台 & 主题套装** | 手机同 Wi-Fi / 热点扫码即可在网页端遥控全部设置，支持**手机触屏 1280×480 壁纸交互裁切**、256×256 模式图标上传、30 层车模 `.zip` 导入，以及**严格校验尺寸与 8-bit RGBA PNG 格式的主题套装 `.zip` 一键导出/导入**。 |
| **🛡️ 六重安全门禁与原厂一键回滚** | 刷写前强制执行 UPDF 结构 / 三重 CRC-32 / 代码段 SHA-256 / 边界 / 原厂备份 / 驻车确认六重校验；内置极简恢复兜底固件与原厂 U 盘回滚包。 |

---

## 🧭 适配与实测矩阵

| 车型 / 配置 | 仪表硬件 / 软件基准 | 实测状态 | 备注 |
| --- | --- | --- | --- |
| **2024 款宝骏悦也 Plus 旗舰版 (E260S)** | AMT630HV100 · FreeRTOS + AWTK (`1280×480`) | ✅ **已实车完整验证** | 日常使用稳定，v3.7 全部功能可用 |
| 2024 款悦也 Plus 智尊版 / 其他配置 | 待验证 | ❓ **未实测** | 请先提取原厂固件核对偏移，欢迎提交 Issue / PR |
| 其他年份悦也 Plus / SGMW 同平台车型 | 待验证 | ❓ **未实测** | 严禁直接刷入本项目二进制固件，欢迎协作适配 |

> 💡 **如果你有其他车型的原厂固件或实测结果**，非常欢迎在 [Issues](https://github.com/honlam6/e260s-clusterpad/issues) 中反馈，或按 [CONTRIBUTING.md](./CONTRIBUTING.md) 提交适配 PR！

---

## 🚀 快速上手

### 1. 下载正式版安装包
前往 [GitHub Releases](https://github.com/honlam6/e260s-clusterpad/releases/latest) 下载由 GitHub Actions 自动编译并签名的最新正式包：
- `ClusterPad-v3.7-full.apk` — 车机端控制中心（内置最新全功能底包与原厂参考镜像）
- `udisk_custom-v3.7.zip` — U 盘直刷完整版固件包（可选）
- `udisk_rollback_V1.13.zip` — 原厂回滚救砖包（**建议随车 U 盘常备**）

### 2. 车机安装与首次刷写
1. 将 `ClusterPad-v3.7-full.apk` 安装到车机并打开，按顶部提示授予通知读取 / 无障碍权限（无干扰，绝不自动拉起高德地图）。
2. 如需自定义壁纸、驾驶模式图标或 30 层车模：
   - 可直接在车机「② 壁纸与车模」页操作；
   - 或点击左上角 **「📱 手机控台」**，手机扫码后在网页内直接裁切上传壁纸/图标/主题套装。
3. 车辆驻车挂 **P 挡**，进入 **「③ 刷写仪表」**：
   - 第一步：点击「生成安装包并体检」，确认 6 项安全体检全部绿色通过；
   - 第二步：勾选安全确认；
   - 第三步：点击「开始刷写到仪表」，等待进度 100% 仪表自动重启即可完成。

---

## 📱 手机扫码控制台 & 主题套装规范

点击车机顶部 **「📱 手机控台」** 即可在同一 Wi-Fi 或手机热点下扫码进入 Web 控制台，包含三个页面：
1. **⚡ 遥控设置**：座舱风格、日夜配色、日期/歌词/字号/偏移、选择投屏 App、画中画尺寸/位置/透明度、推荐最佳布局。
2. **🎨 壁纸 / 图标 / 车模 & 套装**：交互式 1280×480 画布裁切上传、模式图标规范化上传、30 层车模 `.zip` 上传、主题套装打包导出/导入。
3. **📋 诊断日志**：按模块过滤日志、一键复制或导出 `.txt` 反馈排查。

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
┌─────────────────────────────────────┐         USB RNDIS (192.168.2.99 ↔ 192.168.2.100)
│     车机 Android 9 (ClusterPad)     │
│  • 实时控制 / 日夜 / 歌词 / 导航     │ ══ TCP 10004 (双向控制 / 心跳 / 硬件日夜 sub25 / ACK) ══► ┌──────────────────────────────────┐
│  • 640×352 2x2抗锯齿 + Tile/JPEG    │ ══ UDP 10005 (1360B 分片 + CRC32 + ACK/NACK) ══════════► │  组合仪表 AMT630HV100 (ARMv7)    │
│  • 手机扫码局域网控台 (HTTP 18080)   │                                                           │  • FreeRTOS + AWTK + Vivante GPU │
│  • 六重安全门禁 + FOTA 刷写引擎      │ ══ TCP 10003 (FOTA 升级 / 兼容指令) ════════════════════► │  • 3-Hook 纯 C 主线程安全引擎     │
└─────────────────────────────────────┘                                                           │  • graphic_buffer_t 安全读写锁   │
                                                                                                  └──────────────────────────────────┘
```

### 仓库目录
- [`firmware/`](./firmware/) — 纯 C 仪表固件引擎（`cp_firmware.c`、`cp_trampoline.s`、`tjpgd_mini.h`）、静态链接器（`link_stub.py`）、主机端 ASan/UBSan/TSan 测试（`test_firmware_host.c`）与 UPDF/ROMA 打包工具（`build_dynamic.py`）。
- [`android-app/`](./android-app/) — 车机端零依赖原生 Android 工程（`src/com/clusterpad/`）、构建脚本（`build_apk.sh`）与 JVM 单元测试套件（`tests/`）。
- [`analysis/`](./analysis/) — 固件逆向分析笔记（`ANALYSIS.md`）与 Capstone 3-Hook 二进制安全校验脚本（`verify_stub.py`）。

---

## 🛠️ 本地构建与自动化测试

```bash
# 1. C 固件引擎主机端测试（ASan + UBSan + TSan）
gcc -O2 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
gcc -O2 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan

# 2. 交叉编译全部 ARMv7 固件变体（full / recovery / assets-only）并同步 Android 底包与 SHA-256 清单
python3 firmware/build_dynamic.py --mode=all

# 3. 验证 3-Hook 汇编与外部符号白名单（需安装 python3-capstone）
python3 analysis/verify_stub.py

# 4. 运行 Android 纯 Java + 协议/安全/排版/采样 JVM 回归测试
bash android-app/tests/run_tests.sh

# 5. 构建车机端 APK
cd android-app && bash build_apk.sh
```

---

## 🤝 参与贡献

欢迎所有对车机/仪表开发感兴趣的车友与开发者一起完善项目！
- 🐛 **反馈问题**：请通过车机右上角「📱 手机控台 → 诊断日志」导出完整 `.txt` 日志并附在 Issue 中。
- 🚗 **多车型适配 / 主题套装 / 新功能**：请阅读 [CONTRIBUTING.md](./CONTRIBUTING.md) 后提交 Pull Request。

---

## 📄 开源协议

本项目基于 **[GNU General Public License v3.0 (GPLv3)](./LICENSE)** 协议开源。
这意味着你可以自由使用、学习、修改与分发本项目代码，但任何衍生作品同样必须以 GPLv3 协议开放源码，并保留原作者版权与免责声明。
