# ClusterPad — SGMW E260S 仪表定制系统

为 SGMW E260S 组合仪表（FreeRTOS + AWTK，AMT630HV100）与车机
（Android 9，root ADB）开发的定制显示系统。

## 组成

- `android-app/` — ClusterPad 车机端 App
  - 实时联动：仪表连接管理（含断线重连与全量状态重放）、
    反向通道（仪表主动连入）、歌词（多来源匹配 + 偏移微调 + 伪粗体层）、
    导航（内置地图 AIDL / 高德广播 / 无障碍读屏 / 通知兜底 + 多源仲裁）、
    红绿灯读秒与限速车速、日期同步、日夜主题自动跟随
  - 固件工坊：壁纸/模式图标/车模图层替换、离线打包、
    安全校验、一键刷写 / 回滚原厂
  - 实验特性：动态控件（运行时激活仪表控件槽位）、
    屏幕镜像（中控 → 仪表，RGB565 裸帧 + 实时帧率）
- `firmware/` — 仪表固件离线构建
  - `build_dynamic.py`：在原厂 UPDF 固件上叠加自研扩展
    （指令 stub、自定义控件页、资源替换），输出可刷写固件包
  - `stub.s` / `stub_recovery.s`：仪表端指令处理器（ARM 汇编）
  - `repack.py`：UPDF/ROMA 容器解析与重建、CRC
  - `custom_assets/`：字体子集、壁纸、车模图层、转向图标
  - `udisk_packages/`：打包产物
- `analysis/` — 固件逆向笔记（ANALYSIS.md：完整符号表、协议、构建坑点、遗留问题）
  与反汇编产物（app.asm / app_cluster.bin），供后续开发直接使用
- 调试脚本：`cluster_listen.py` / `send_cluster_text.py` /
  `cluster_ui.py` / `parse_cluster_log.py`

## 构建

```bash
# 固件（全功能）
cd firmware && python3 build_dynamic.py --mode=full
# 固件（恢复模式：仅已验证的指令集）
python3 build_dynamic.py --mode=recovery
# App
cd android-app && bash build_apk.sh
```

## 安全边界

- 刷写前自动备份原厂固件（SHA-256 校验），支持一键回滚
- 安全校验：UPDF 结构 / 三重 CRC / 代码分区边界 / 硬件标识
- 恢复模式固件仅包含已在实车验证过的指令集

## 交付

发布产物见 Releases 页面。
