# ClusterPad 交接文档（App v3.2 / 固件 v3.2）

> 适用车型：SGMW E260S 组合仪表（AMT630HV100 / ARMv7 FreeRTOS + AWTK，1280×480）
> 车机端：Android 9（MT6771 root ADB，usb1 = 192.168.2.99，仪表 = 192.168.2.100）
> 本文档记录当前仓库状态、v3.2 架构与根因修复、已验证项、已知限制与后续路线，接手即可继续开发。

---

## 1. 当前交付状态（v3.2 实车反馈全面修复与重构）

| 事项 | 状态 |
|---|---|
| App 版本 | **v3.2**（versionCode 32，极简 3 页小白主界面 + `⚙ 高级` 工程收纳弹窗） |
| 固件版本 | **v3.2**（心跳版本 `0x43500302`，magic `0x4350` + major 3 + minor 2） |
| 固件内核 | 纯 C 编译 ARMv7 引擎（`cp_firmware.c` + `cp_trampoline.s` + `tjpgd_mini.h`，15,472 B，单函数最大栈 300 B），3 钩子主线程安全架构（`0x2008EC80` + `0x200524CC` + `0x201B34A8`）；新增 **`ui_mark_bitmap_dirty`（调用原厂 `darray_find @ 0x20113f48` + `cmp_by_buffer @ 0x200aa024` 置位 `BITMAP_FLAG_CHANGED`）** 修复 GPU 纹理不刷新；新增 `vid_lock_idx` 消除并发踩踏；PiP/全屏共享单块 480×320（307 KB）显存省下 480 KB 堆内存 |
| 导航与原生地图 | 新增 **`AmapJsonAidlBridge`**（直连 `JsonProtocolService` 绕过五菱 Android 9 拦截 `AUTONAVI_STANDARD_BROADCAST_SEND` 的 `Permission Denial`）与 **`AmapMapSurfaceClient`**（直连 `AutoSimilarWidgetService` 免授权离屏 480×320 地图流，自动回退 screencap）；`StreamingController` 加 `ENCODE_LOCK` 与 16 MB 内存上限杜绝崩溃 |
| 专辑封面与歌词 | 默认主歌词放大至 **32px**（歌名 22px / 歌手 16px），提供独立「显示专辑封面与歌名/歌手」开关；蓝牙 AVRCP 无本地封面时自动联网（网易云/QQ音乐/iTunes）拉取并缓存 |
| 视觉与转向灯 | 恢复用户原 **16 张蘑菇/星星/火焰驾驶模式徽章**；彻底清除车速表圆圈、底部水平横线、车道亮条与导航实色外框；**日期回归底部正中 `(480, 440)`**（28px 居中，夜间 `#FFFFFF` / 白天 `#000000`，仍可拖动并支持双击复位）；**6 张 `NomCarTurn*.png` 重绘精准对齐左右后视镜与尾灯** |
| 内置基础固件 | APK 内置 `assets/base_full_update.bin` == `firmware/update_final.bin`（SHA-256 `150e92d8…`），升级自动刷新 |

### 关键产物（v3.2 SHA-256 校验表）

- App：`android-app/ClusterPad.apk`（SHA-256 `ffc359b6d11d08f7a64381ec0611a46d6d6ce8fd65d07de317d755cd827115f8`）
- 完整动态固件：`firmware/update_final.bin`（15,544,768 B，SHA-256 `150e92d8b0f03cfc035aa0cb717741832ef6a1b337cb7ed462e47fec2af43bba`）
- 完整刷机包：`firmware/cluster_ICsystem_final.zip`（8,367,616 B，SHA-256 `6d299f45b322cbf1d8793a10fa25e76ae8d4173bbd9c2a66829c9b7dbc5b871f`）
- 恢复兜底包：`firmware/cluster_ICsystem_recovery.zip`（8,361,180 B，SHA-256 `79dbb69373e71722e5621205b7446913e48f81029668ae8edc3c92e8e9a55f4b`）、`firmware/update_recovery.bin`（SHA-256 `77654f47eec72882f9b9f0a2ca2e96ee3c540940cc1cfe8233108961bc9b0930`）
- 纯资源安全包：`firmware/cluster_ICsystem_assets.zip`（8,216,756 B，SHA-256 `001cb015f6a30e4b05e652612afc148df3e79bb107fb0a4a2ed4fc5f60dc3191`）、`firmware/update_assets.bin`（SHA-256 `20ed34b987e3a923dbe9a480d8210373151f25d7802c6f1318cb1b3942b33fb3`）

---

## 2. 快速使用

1. 安装 `android-app/ClusterPad.apk`（与旧版同签名，覆盖安装保留设置，首次启动自动刷新内置 v3.2 完整动态底包与原厂备份）。
2. 「③ 刷写仪表」→ ① 点「生成定制升级包并体检」→ ② 挂 P 档拉手刹勾选确认并等待 5 秒 → ③ 6 项绿灯通过后点「开始刷写到仪表」。
3. 「① 仪表联动」（默认首页）：
   - 权限提示条缺失时点「一键开启」即可自动开启通知与导航辅助权限；
   - 一键切换 **极简全景（默认·不挡胎压） / 全能融合（封面歌词 + 羽化地图） / 歌词剧场（超大歌词）**；
   - 点「开启实时地图」优先直连高德原生离屏地图（免授权、后台可用），点「样式：画中画/全景」随时切换；
   - 独立开关「显示专辑封面与歌名/歌手」与「底部正中显示日期」，左侧预览直接拖动日期/导航/歌词调整位置，双击即可复位。
4. 「② 壁纸车模」：选图居中裁剪 1280×480、调节夜间暗度、按需替换经济/标准/运动图标或 30 件套车模（修改后到第 ③ 页重新生成并刷写）。
5. 右上角 **「⚙ 高级」**：收纳 IP/端口、系统录屏授权、地图区域框选、帧率/红蓝补偿、5 行歌词、底包切换、导航诊断与运行日志。

---

## 3. 代码结构与模块职责

### Android App（`android-app/src/com/clusterpad/`）

**核心链路**
- `Protocol.java`：cmd 0x72 帧协议、Sender（去重、合并、重连重放、反向通道主路由、10003 退避时反向回退）。
- `ReverseChannel.java`：监听 10004，接收仪表访问心跳/创建回执；解析固件版本（0x4350 magic）。
- `ClusterBridgeService.java`：常驻联动服务；watchdog（10s）+ mirrorTicker（1s 自动地图页）；重连全量重放；扫描/通知监听检查。
- `PsmapAidlBridge.java`：内置地图 NavigationAidlService 绑定、回调解析、诊断状态。
- `NavController.java`：多源导航仲裁（psmap/AMap/其他/CarPlay/无障碍/通知），120s 超时，导航诊断。
- `NavAccessibilityService.java`：全窗口周期扫描（支持分屏/桌面嵌入），不再因切应用清空。
- `NavNotificationService.java` + `LyricProviders.java` + `LrcCache.java`：媒体/歌词/通知兜底。
- `DynInfo.java` + `TrafficLights.java`：红绿灯读秒/限速车速（**不再发送 subtype 8 几何**）。
- `UiStyle.java`：字体/透明度/几何；固件能力检测；自动排版；绝对→相对坐标换算。
- `ThemeState.java`：日夜/紫夜主题、日期、自动跟随车机信号。
- `VehicleState.java` + `SafetyGuard.java` + `FirmwareUpdater.java` + `UpgradeService.java` + `BackupManager.java`：刷写安全门禁与传输。

**图片/素材管线（本轮新增，统一架构）**
- `PngCodec.java`：纯 Java PNG 编解码（强制 8-bit RGBA / color type 6，chunk CRC + IEND 校验）。
- `PixelOps.java`：纯 Java 调色（亮度/对比度/饱和度，保留 alpha）。
- `ImagePipeline.java`：格式探测（PNG/JPG/WebP/GIF/BMP 魔数）、EXIF 方向、sRGB、采样/OOM 防护、1280×480 裁剪渲染、图标/车模规范化、原子写入、旧素材迁移。
- `WallpaperCropDialog.java`：壁纸/地图区域裁剪弹窗（自动居中铺满 + 拖动/双指/滑块缩放）。
- `CarModelImporter.java`：车模 30 图层文件夹/ZIP 通用导入，自动匹配/缩放/转码/原子替换。

**地图页/投屏（本轮升级）**
- `ScreenFrameConverter.java`：纯 Java 源画面 → 1280×480 RGB565 转换（区域裁剪、铺满/等比黑边、红蓝补偿、正确的 RGB565 通道顺序）。
- `ScreencapRaw.java`：原始 `screencap` 输出解析（header 12/16 字节、对齐 stride、RGBA/RGBX/BGRA）。
- `LocalAdb.java`：回环 ADB 客户端（auth + shell 文本/二进制，`shellBinaryInto` 零拷贝复用缓冲）。
- `StreamingController.java`：
  - 录屏授权（MediaProjection/VirtualDisplay）与 ADB 截图（`screencap` 原始帧）双通道；
  - 区域裁剪、铺满/等比、红蓝补偿、帧率限制、统计、会话号防串帧；
  - `grabScreenshot` 供地图区域框选；
  - `autoTick` 导航自动开启/结束恢复；`stop` 恢复导航卡/歌词浮层。
- `ClusterPreviewView.java`：实时预览（真实坐标/字号/实时导航歌词、点选拖动、夜暗层）。
- `GeometryStore.java`：几何适配（绝对坐标）。

### 固件（`firmware/`）

- `stub.s` / `stub_recovery.s`：仪表端 ARM 指令扩展（subtype 1–21）。
- `build_dynamic.py`：原厂 `update.bin` → 扩展固件（代码 stub、资源替换、UI 布局、三重 CRC）。
- `repack.py`：UPDF/ROMA 容器解析重建。
- `custom_assets/`：字体、壁纸、车模、模式图标、转向图标。
- `ANALYSIS.md`：完整逆向结论、符号表、协议、坑点、原厂网络/导航机制。
- `analysis/`（仓库根目录）：反汇编与符号检索脚本；`analysis/verify_stub.py` 可复跑 stub 校验。

---

## 4. 固件协议要点

- 帧：`FF 5A FF A5 | u32 0x72 | u32 subtype | u32 len | payload | FF A5 FF 5A`（LE）。
- 仪表→App：subtype 12=createAck（`reqId,status,widgetId`）；subtype 13=heartbeat（payload 4 字节 = 固件版本 `0x4350MMmm`；旧固件为递增序号，App 仅接受 magic）。
- App→仪表 subtype：
  - 1 setText `[id][utf8]`
  - 2 setVisible `[id]['1'/'0']`
  - 3 text_color / 4 setImage / 5 bg_color / 6 border_color
  - 7 setStyle `[id]key\0value\0`（font_size/opacity 等）
  - 8 setGeometry `[id][i16 x,y,w,h]`（-1 跳过；子控件相对父容器）
  - 9 createWidget（复用 15–22 动态槽位）、14 releaseWidget
  - 10 setReverseTarget、11 reverseEnable
  - 20 视频帧 `[u8 fmt=5][u16 w][u16 h][RGB565 LE]`、21 镜像开关（隐藏/恢复导航卡+歌词并全屏显示）
- 关键固件修正：
  - AWTK 控件偏移 **x@+0x0 / y@+0x4 / w@+0x8 / h@+0xc**（旧笔记 +0x10/+0x14 是错的，曾写坏 `widget->name`）。
  - `apply_geom` 改写前先 `widget_invalidate` 旧矩形，避免移动后残影。
  - 默认布局：导航卡 `450,94,380×66`；歌词行 y=`2/30/64/118/152`（3 行居中 `30/64/118`）；动态槽位默认位置与 App 表一致。
  - 固件总大小上限 `0x14C0000`（21,757,952 B），`FirmwarePacker` 与 `SafetyGuard` 都强制校验。
  - 恢复模式仅指令 1–7，无反向任务/第二钩子，用于兜底。
- 刷写：App 生成 zip（mcuapp.bin + update.bin），`FirmwareUpdater` 按 112/113/115/116 命令流式发送；`UpgradeService` 独占 10003 并持有 wake lock。

---

## 5. 本轮重点修复与能力（相对 v2.15）

### 5.1 导航/联动稳定性
- 导航超时 45s→120s，避免静态直行时误隐藏。
- 广播去重签名扩展完整字段；Amap 别名/嵌套 JSON 兼容；psmap 回调容错（不再因接口描述符差异直接失败）。
- 无障碍改为每 2s 扫描所有可见窗口，优先匹配前台导航包；不再因别的应用切前台就清空导航源。
- 10003 退避期间自动回退到已收到心跳的反向通道，避免“反向在线但帧被静默丢弃”。
- 投屏停止后重放最后状态（导航卡/歌词立即恢复）。
- 移除 `DynInfo` 无条件 setGeometry（旧固件安全风险）。
- 固件版本能力检测：>=v2.16 才启用自动排版/拖动；旧固件自动限幅（歌词≤40px、导航≤26px）并禁止改坐标。
- 字号自动排版：歌词/导航字号变化自动算高、Y 位置、容器高度；手动拖过的控件优先保留用户布局。

### 5.2 布局交互
- 预览按真实几何/字号/实时导航歌词绘制（无实时数据时才显示示例）。
- 点选预览文字/卡片直接拖动，松手保存并实时下发；方向键 1/5/10px；数字输入统一绝对坐标（子控件自动换算相对坐标）。

### 5.3 图片/壁纸/车模
- 任意尺寸 PNG/JPG/WebP/GIF/BMP + EXIF 方向 + sRGB；统一输出 1280×480 8-bit RGBA PNG。
- 自动居中裁剪为默认，弹窗支持拖动/双指/滑块缩放与重新裁剪；亮度/对比度/饱和度实时重渲染；夜间暗度预览。
- 车模文件夹或 ZIP：不区分大小写、递归查找、自动转码/居中缩放、30 张全通过后原子替换；失败保留原车模。
- 旧版本素材（改名的 JPEG、调色板 PNG、非 RGBA 等）启动时自动迁移。
- 图片/车模/图标全部后台线程、原子写入；ROM A 体积超限有明确错误。

### 5.4 地图页/整屏投屏（对照外部参考实现补齐的核心能力）
参考实现的核心思路（已反编译确认）：**导航数据 + 截屏取画面 + 把图片压缩后发到仪表全屏图片层**，并非给仪表固件写地图渲染器。其亮点包括多种截图方式、区域框选、图层/清晰度/帧率、红蓝补偿、自动门控。
本项目在 E260S 现有协议上落地的等价能力：
- **双采集通道**
  - 录屏授权：MediaProjection/VirtualDisplay，高帧率（受设定 1–10 张/秒限制）。
  - **ADB 截图（无需授权）**：利用本机 `adbd`（车机实际 `service.adb.tcp.port=5557`，已从 dump 确认监听）执行原始 `screencap`，读 2325×1280 RGBA 原始流；重启/后台可用，典型 1–3 张/秒。
- **区域框选**：抓当前屏幕截图，按 1280×480 比例拖动/缩放框选；保存归一化区域；支持一键全屏区域。
- **显示方式**：铺满（压扁铺满）或等比缩放+黑边；帧率滑杆 1–10。
- **颜色修正**：修复旧投屏 RGB565 通道取值错误（旧代码把内存中 R/G/B 顺序接反，导致红蓝互换）；新增可选“红蓝互换补偿”应对硬件差异。
- **导航自动门控**：勾选后 `ClusterBridgeService` 每秒检查，导航卡活跃即自动开启 ADB 地图页，导航结束 6 秒后自动停止并恢复导航卡/歌词浮层；手动停止会抑制本轮自动重启。
- **减卡顿**：帧率节流、转换纯 Java 零多余拷贝（复用缓冲）、`writeDirect` 与控件帧优先队列、丢旧帧、会话号防旧线程串帧、ADB 线程低优先级。

---

## 6. 已做验证（本机）

- `bash android-app/build_apk.sh` 编译通过；`aapt2 dump badging` 版本 `versionCode=22 versionName=2.18`。
- APK 内置 `base_full_update.bin` SHA-256 = `firmware/update_final.bin` = `b1034997…`。
- 固件 `cluster_ICsystem_final.zip` 内 `update.bin` 与 `update_final.bin` 一致；`update_assets.bin` 与 App 内置 `base_assets_update.bin` 一致。
- `analysis/verify_stub.py`：stub 4628 B / 1157 条指令 / 越界分支 0。
- 纯 Java 单测可复跑：`bash android-app/tests/run_tests.sh`（自包含，无需 Android 设备）
  - `PngCodec`：编码后经外部 PIL 逐像素校验（记录在案）；调色板 PNG 识别为 colorType=3；损坏/截断 CRC 检出。
  - `PixelOps`：亮度/对比度/饱和度为 0 时保持原像素、极值正确、alpha 保留。
  - `ScreenFrameConverter`：2325×1280 RGBA 正确映射到 RGB565（红/绿/蓝/黑边/铺满/红蓝互换/区域裁剪全部断言通过，约 13–15ms/帧@本机 JVM）。
  - `ScreencapRaw`：header 12/16 字节、对齐 stride、异常长度解析均通过。
- `git diff --check` 干净；README/ANALYSIS/HANDOVER 文档不再包含旧助手名称，也不含外部存储升级包描述。

### 未完成/待实车验证
- 本轮没有连接实车（adb/网络不可达），**尚未做车上刷写与显示回归**。
- ADB `screencap` 在车机上的实际 fps、`adbd` 鉴权与 5557 端口稳定性待实测；若失败，状态栏会显示具体原因（`LocalAdb.getLastDetail()`）。
- 录屏授权在部分定制系统可能没有授权弹窗（外部参考实现也遇到）；此时用 ADB 截图通道兜底。
- 地图页红蓝最终是否还需互换取决于实车面板；UI 已提供开关。
- 区域框选当前固定 8:3 比例（贴合 1280×480 全屏）；任意比例区域/多图层排序/内置壁纸/JPEG/H264 更高帧率方案仍可继续补齐。

---

## 7. 构建与复查

```bash
# 固件（全功能 + 恢复 + 纯资源）
cd firmware
python3 build_dynamic.py --mode=full
python3 build_dynamic.py --mode=recovery
python3 build_dynamic.py --mode=assets-only
# 同步 App 内置基础包
cp update_final.bin ../android-app/assets/base_full_update.bin
cp update_assets.bin ../android-app/assets/base_assets_update.bin

# stub 汇编（macOS clang）
xcrun clang --target=arm-none-eabi -march=armv5te -marm -c stub.s -o stub.o

# App
cd ../android-app
bash build_apk.sh

# stub/产物校验
cd ..
.venv/bin/python analysis/verify_stub.py
shasum -a 256 firmware/update_final.bin android-app/assets/base_full_update.bin

# 纯 Java 模块单测（无需设备）
bash android-app/tests/run_tests.sh
```

环境：JDK 17、`/opt/homebrew/share/android-commandlinetools`（build-tools 34.0.0、platform android-33）、capstone（`.venv` 可用）。

---

## 8. 已知限制与后续路线（按优先级）

1. **车机实测地图页**：先确认 `LocalAdb` 5557 截图；若 fps 不足，升级为持久 adb shell/screenrecord H264 或压缩 JPEG 通道（需仪表侧解码；当前固件是原始 RGB565 零解码，链路简单但带宽大）。
2. **地图页图层/位置**：当前为整屏覆盖；参考实现支持 12 项图层排序、替换页、车速位置等。可在现有 UI 树里给 `custom_stream` 增加 z-order/窗口区域配置。
3. **内置壁纸预设**：可加 6–12 张 1280×480 预置壁纸（参考实现已做），我们已有完整裁剪/调色管线，接入成本低。
4. **导航源继续补**：QiNav/Wplay/Wcast 等自定义通道；当前已有 psmap AIDL/高德广播/其他广播/无障碍/通知。
5. **固件下载/OTA 目录**：参考实现有远程 `firmware.json` 目录与内置列表；当前 App 内置最新固件并走 GitHub Release，可按需加远程版本清单但需保留 SHA/结构校验与回滚。
6. **语音键/方向盘注入**：参考实现用 Frida hook；风险高，未移植。
7. **GUI 细节**：墙纸/地图区域选择可继续加任意比例框选、预览缩略图文件管理器等。

---

## 9. 交接注意事项

- **未提交**：本轮改动全部在工作区（`git status` 可见），包含新增文件：
  `CarModelImporter.java`、`ImagePipeline.java`、`PixelOps.java`、`PngCodec.java`、`ScreenFrameConverter.java`、`ScreencapRaw.java`、`WallpaperCropDialog.java`。
  建议接手后先 `git add -A && git commit -m "feat(v2.18): image pipeline + map page mirror"`，再按需 push/tag。
- **stash**：旧 v2.9 未提交改动在 `git stash list`（`local-v2.9-superseded-by-v2.15`），已被 v2.15+ 覆盖，可安全丢弃。
- **不要随意删除** `android-app/assets/base_full_update.bin` / `base_stock_update.bin` / `base_assets_update.bin`：内置固件、原厂备份、纯资源模式都依赖它们。
- **刷写安全门禁不可绕过**：`SafetyGuard` 6 项（结构/三重 CRC/代码边界/模式/原厂备份/车辆状态）；固件改动后必须全量重新构建并核对哈希，再评估分区上限。
- **协议兼容**：固件 v2.17 心跳带版本 magic；修改 stub 时必须保持 subtype 13 帧长度 24（payload 4 字节）且避免覆盖 `HBOFF`/`ACKOFF` 交错区域。
- **测试策略**：纯 Java 模块（PngCodec/PixelOps/ScreenFrameConverter/ScreencapRaw）已固化为 `android-app/tests/run_tests.sh`（`TestPureModules.java`，本机 JVM 可直接运行）；Android 依赖模块至少过编译与 stub/固件哈希校验。
