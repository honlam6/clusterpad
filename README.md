# ClusterPad v3.1 — SGMW E260S 仪表定制系统

为 SGMW E260S 组合仪表（AMT630HV100 / ARMv7 FreeRTOS + AWTK，1280×480）与车机（Android 9，root ADB）打造的新一代定制仪表引擎与联动系统。

## 核心特性（v3.1）

- **纯 C 主线程安全仪表引擎（`firmware/cp_firmware.c` + `cp_trampoline.s` + `tjpgd_mini.h`）**
  - 3 钩子架构（cmd114 `0x2008EC80` + 调度器 `0x200524CC` + **AWTK `main_loop_step` 主线程钩子 `0x201B34A8`**），网络收包线程零直接调用 AWTK，经无锁 SPSC 环形队列统一在 60Hz GUI 主线程消费，彻底杜绝多线程并发崩屏
  - 启动期零 `pvPortMalloc`、视频缓冲按需惰性分配（常规驾驶仅占 ~72 KB RAM）、O(1) 控件缓存、原子批处理 `subtype 22` 合并单次重绘
- **独立 UDP 10005 高速投屏通道 + 实时专辑封面**
  - UDP 10005 `CPV3` 分片重组，与控制面物理隔离零阻塞；支持 **Tile-Delta RLE-16 无损编码（fmt 6）** 与 **内置整型 Baseline JPEG 解码（fmt 7）**
  - 支持 **中路四边柔焦羽化画中画地图（480×320）** 与全屏铺满双模式，1–30 FPS 可调
  - 新增 **`subtype 23` 实时专辑封面通道**（96×96 Baseline JPEG 直解至 `"ALBM"` RGB565 显存 + 抗锯齿圆角玻璃相框 + 歌名/歌手）
- **5 套实时热切换座舱布局（零代码重刷）**
  - 完整保留原高分辨率定制壁纸（`Bg_1.png` / `Bg_2.png`），降噪原厂左右杂讯与车道
  - ① **天幕均衡（默认）**：0 遮挡左翼原厂胎压/功率/能耗，中上导航+歌词，左下角专辑封面
  - ② **极简领航** / ③ **歌词剧场** / ④ **领航大卡** / ⑤ **全能融合**（左翼封面+歌词、中路四边羽化地图、右翼车速同屏）
- **车机端 App（`android-app/`）**
  - 实时联动（高德/内置地图 AIDL/无障碍/通知多源仲裁、歌词多源同步、专辑封面实时抓取、红绿灯读秒、日夜主题跟随）
  - 离线固件工坊（壁纸裁剪调色、图标与 30 图层车模导入、SafetyGuard 六重安全校验、一键刷写与原厂回滚）
  - 内置最新完整 v3.1 固件，升级后自动校验刷新

## 仓库结构

- `android-app/` — ClusterPad 车机端 App（v3.1）与纯 Java 单测（`tests/`）
- `firmware/` — 仪表固件构建与资产
  - `cp_firmware.c` / `cp_trampoline.s` / `tjpgd_mini.h` / `link_stub.py`：v3.1 纯 C 固件引擎与静态链接器
  - `test_firmware_host.c`：主机端 C 单测（SPSC、TCP 原子批处理、UDP 乱序重组、Tile-Delta RLE-16、Baseline JPEG、专辑封面）
  - `gen_v3_assets.py` / `render_v3_previews.py` / `build_dynamic.py` / `repack.py`：视觉资产生成、效果渲染、UPDF/ROMA 打包
  - `stub_recovery.s`：极简恢复模式兜底固件（仅基础指令 1–7）
- `analysis/` — 固件逆向文档（`ANALYSIS.md`）与 Capstone 校验脚本（`verify_stub.py`）
- `HANDOVER.md` — 完整架构交接文档与最新 SHA-256 校验表

## 构建与验证

```bash
# 固件（全功能 / 恢复模式 / 纯资源）
cd firmware && python3 build_dynamic.py --mode=full
python3 build_dynamic.py --mode=recovery
python3 build_dynamic.py --mode=assets-only

# Capstone 汇编与 3-Hook 校验
.venv/bin/python analysis/verify_stub.py

# App 与纯 Java 单测
cd android-app && bash build_apk.sh && bash tests/run_tests.sh
```

## 安全边界

- 刷写前自动备份原厂固件（SHA-256 校验），支持一键回滚
- SafetyGuard 六重硬门禁：UPDF 结构 / 三重 CRC-32 / 代码分区与 Hook 边界 / 模式匹配 / 原厂备份 / 车辆 P 档手刹确认
- 恢复模式固件（`cluster_ICsystem_recovery.zip`）仅保留极简 `stub_recovery.s` 指令集用于兜底

## 交付

所有可直接刷写/安装的成品（`ClusterPad.apk`、`cluster_ICsystem_final.zip`、`cluster_ICsystem_recovery.zip`、`cluster_ICsystem_assets.zip`）均发布在 GitHub Releases 页面。
