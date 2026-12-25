# ClusterPad v3.2 — SGMW E260S 仪表定制系统

为 SGMW E260S 组合仪表（AMT630HV100 / ARMv7 FreeRTOS + AWTK，1280×480）与车机（Android 9，root ADB）打造的新一代定制仪表引擎与联动系统。

## 核心特性（v3.2 实车反馈全面重构）

- **纯 C 主线程安全仪表引擎（`firmware/cp_firmware.c` + `cp_trampoline.s` + `tjpgd_mini.h`）**
  - 3 钩子架构（cmd114 `0x2008EC80` + 调度器 `0x200524CC` + **AWTK `main_loop_step` 主线程钩子 `0x201B34A8`**），网络线程零直接调用 AWTK，经无锁 SPSC 环形队列统一在 60Hz GUI 主线程消费
  - **Vivante GPU 显存实时脏标刷新（v3.2 修复）**：通过逆向定位原厂 `darray_find (0x20113f48)` + `cmp_by_buffer (0x200aa024)`，在刷新 `"ALBM"` 专辑封面与 `"STRM"` 实时地图显存后精准置位 `BITMAP_FLAG_CHANGED (0x08)`，彻底解决 OpenGL 纹理不更新导致封面/地图不显示问题
  - **视频槽消费锁 + 共享 480×320 显存（v3.2 防崩重构）**：`vid_lock_idx` 消除 UDP 写线程与主线程解码并发踩踏；画中画与全屏共享单块 307 KB GPU 显存（省下 480 KB 堆内存）+ JPEG 尺寸硬边界校验
- **高德导航直连 + 原生离屏地图投屏（v3.2）**
  - 新增 **`AmapJsonAidlBridge`** 直连 `com.autonavi.amapauto/.protocol.service.JsonProtocolService`，绕过五菱 Android 9 对第三方 `AUTONAVI_STANDARD_BROADCAST_SEND` 广播的 `Permission Denial` 拦截
  - 新增 **`AmapMapSurfaceClient`** 直连 `AutoSimilarWidgetService`，免授权获取纯净无按钮的 480×320 原生离屏地图流（后台运行也可投屏），失败自动平滑回退免授权截图；App 端统一 `ENCODE_LOCK` 零 GC 复用缓冲杜绝崩溃
- **高级感视觉重塑 + 精准对齐（v3.2）**
  - 完整保留原高分辨率城堡壁纸（`Bg_1.png`/`Bg_2.png`）与用户 **16 张蘑菇/星星/火焰驾驶模式徽章**（`custom_assets/drive_modes/`）
  - 彻底移除车速表大圆圈、底部水平横线、死白车道线与厚重实色导航外框，升级为无框烟熏/珍珠磨砂玻璃浮层与四边柔焦羽化地图
  - **日期回归底部正中**（`480, 440` 28px 居中，夜间纯白 `#FFFFFF` / 白天纯黑 `#000000`，仍支持预览直接拖动与双击复位）
  - **6 张车模转向灯图层像素级重绘对齐**：左右后视镜转向灯精准居中于后视镜 `(18.5/89.5, 24.5)`，尾灯精准对齐 `(21.5/86.5, 73.0)`
  - **更大歌词 + 可选专辑封面**：默认 32px 主歌词 / 22px 歌名 / 16px 歌手，支持一键独立开关专辑封面；蓝牙 AVRCP 缺本地封面时自动联网拉取（网易云 → QQ 音乐 → iTunes）并缓存
- **小白一键可用三页主界面（`MainActivity.java` v3.2）**
  - 右侧精简为 **① 仪表联动（默认首页） / ② 壁纸车模 / ③ 刷写仪表** 三页，所有 IP/端口/录屏框选/帧率/底包/诊断日志收纳进右上角 **「⚙ 高级」**

## 仓库结构

- `android-app/` — ClusterPad 车机端 App（v3.2，versionCode 32）与纯 Java 单测（`tests/`）
- `firmware/` — 仪表固件构建与资产
  - `cp_firmware.c` / `cp_trampoline.s` / `tjpgd_mini.h` / `link_stub.py`：v3.2 纯 C 固件引擎与静态链接器
  - `test_firmware_host.c`：主机端 C 单测（SPSC、TCP 原子批处理、UDP 乱序重组、Tile-Delta RLE-16、Baseline JPEG、专辑封面 GPU 脏标刷新）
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
