# ClusterPad 交接文档（App v4.0 / 内置固件 v4.0）

> [!IMPORTANT]
> **维护约定（强制）**：今后凡是有**重要变更**（包括但不限于：版本发布、功能新增/删减、Bug 根因与修复、固件偏移/协议/U 盘包规范变化、安全门禁调整、仓库地址/可见性变化、实车验证结论、未完成待办），**必须同步更新本文件**，保持“文档 = 仓库现状”，避免后续会话或贡献者踩旧信息坑。

> 适用基准车型：**2024 款宝骏悦也 Plus 旗舰版（SGMW E260S / `HV10260P`）**
> 组合仪表：AMT630HV100 / ARMv7 FreeRTOS + AWTK（1280×480）
> 车机端：Android 9（实测 `spm8666p2_64_mce` / MT8666 平台，`1280×720@160dpi`，`usb1` = `192.168.2.99`，仪表 = `192.168.2.100`，`service.adb.tcp.port=5557`）
> 最后更新：2026-12-27（对应 **v4.0** App + **v4.0** 固件）

---

## 1. 当前交付状态（v4.0 App / v4.0 固件）

| 事项 | 状态 |
|---|---|
| App 版本 | **v4.0**（`versionCode=41`，`versionName="4.0"`，4 页签主界面 + 原生功能块/行程账本/VHAL 只读探测 + 悬浮桌面框选 + `⚙ 高级` + `ℹ 免责/帮助`） |
| 内置固件版本 | **v4.0**（`CP_FW_VER = 0x43500400U`，新增 Hook #4 原生左翼功能块轮转 `sub 27` + 纯整数实时行程/电耗/充电监控 `sub 28`，保留 `sub 26` 壁纸热推 + `640×352` 投屏 + 硬件日夜同步） |
| 固件内核 | 纯 C ARMv7 引擎（`cp_firmware.c` + `cp_trampoline.s` + `tjpgd_mini.h`，stub `32104 B`，`.text` `30420 B`），4-Hook 主线程安全架构（`0x2008EC80` + `0x200524CC` + `0x201B34A8` + `0x2019191C`）；`recovery` 仍保持 Hook #2/#3/#4 原厂指令不变；`graphic_buffer_t` 读写锁 + RGBA8888；硬件日夜寄存器 `0x2207dfe0`（sub25）；上传壁纸热推 `sub 26`（`WPLV` 懒分配） |
| 仓库地址与可见性 | `honlam6/e260s-clusterpad`（**当前为 `PRIVATE` 私有仓库**；国内加速镜像与未认证 GitHub Releases API 会返回 404，改为 `PUBLIC` 后自动更新生效；若改名需在 `AppConfig.java` 或车机 `⚙ 高级` 中更新 `owner/repo`） |
| 构建约束 | `android-app/` 零 Gradle、零外部依赖、**严格 Java 8 语法**、`minSdk 28` / `targetSdk 28` |

### 关键固件与 U 盘包 SHA-256（v4.0 基准）

- 完整动态固件 `firmware/update_final.bin`：`2d87013c5e2e85984f7357809c45333d6c097f6c1bfb9f1796fd28436ffa02c9`（`15551744 B`，`driving_page.bin` 294 → 362 控件）
- 完整刷机包 `firmware/cluster_ICsystem_final.zip`：`63d5073558babf090f9b75f88cf5f16e660f5c13a4bf1e7f0accf06288a5d95d`（MD5：`3AC7915E755E0FA8844ED76B493C959D`）
- U 盘回滚包 `firmware/udisk_packages/udisk_rollback_V1.13.zip`：`7de422df94d02728d640427a0496d9e2111ae07232ad70e59673d50e5b723588`（原厂未改动，MD5：`029F54FE047354931AB0D77C52033117`）

---

## 2. 版本重点改动与根因记录

### 2.0b v4.0 核心升级（原生 4/5 功能块 + 纯整数行程/电耗/充电监控 + VHAL 只读探测）
- **固件 Hook #4 原生左翼功能块轮转（`cp_trampoline.s` + `cp_firmware.c`）**：
  - 经 `analysis/app.asm` 核验：`0x201918c8` 仅在 `0x2019191c` 调用 `bl 0x201907e8`（`0xEBFFFBB1`）渲染驾驶页左翼子页面；实车 `0x2207df78` 112B MCU 结构中 `+0x40` bits `[4:1]` 为 `subpage_idx`、`[13:6]` 为 `subpage_total`（EV=3）、`+0x44` bits `[15:8]` 为充电标志（`3` 显示 `subpageChrg`）、`+0x68` bits `[5:0]` 为日夜标志（`1`=夜间）。
  - Hook #4（`subpage_hook` → `cp_subpage_hook`）**零修改 MCU**，通过 `(mcu_idx + 3 - last_mcu_idx) % 3` 方向差分驱动 3 / 4 / 5 页虚拟循环（`1`=右切，`2`=左切）；对 `chrg == 3` 或非 EV 集群（`mcu_tot != 3`）原样透传；使用栈拷贝 `fake_cur[112]` 调用原厂 `0x201907e8`，绝不改写全局 `0x2207df78`。
  - ROMA 内置 `SubpageNum4_*`/`SubpageNum5_*` 实为 `3×90` 竖排资源，与 EV 横向 `SubpageICON_EV (50×8)` 不兼容；因此在 `driving_page.bin` 内 `x=152, y=409` 新增 5 颗圆角胶囊指示点 `custom_sp_dots`（激活点 `14×6`、其余 `6×6`），并自适应日夜配色。
  - 全部 38 个新增原生子页控件均位于左翼安全区 `x=44..348, y=114..400`（与中央投屏画中画 `x=368` **零重叠**），且统一插入在 OEM `*Popups*` 之前，确保故障安全弹窗永远置顶。
- **原生第 4 功能块：歌词 + 专辑封面 + 进度条（`custom_sp_lyric`）**：
  - 自动镜像 `custom_lyric_1/2/3`、`custom_song_title/artist` 与 `ALBM`（`sub 23`）实时封面；通过 `sub 27 op=2` 接收播放进度千分比与 `mm:ss` 时间戳驱动 `sp_lyric_prog_fg`（`0..268px`）。
  - App 支持 `双显(浮层+第4块)` / `仅原生第4块` / `仅全局浮层` 三档切换；`仅原生第4块` 会自动屏蔽中央 `custom_lyric_box`。
- **原生第 5 功能块：实时行程/电耗/动能回收 + 充电增量监控（`custom_sp_trip` / `custom_sp_chrg`）**：
  - 经 `analysis/app.asm` 核验 `0x2207df78` 字段偏移：`+0x14` `ODO_data`（km）、`+0x18` `Trip_data`（`0.1 km`）、`+0x1C` 低 16 位车速（km/h）与高 16 位电机转速（`raw - 32768`）、`+0x20` 低 15 位功率（`0.1 kW`）与高 16 位电池电压（V）、`+0x24` 低 16 位电流（`raw - 1000` A）与高 16 位剩余续航（km）、`+0x28` 低 16 位充电剩余分钟与 bits `[23:16]` SOC%。
  - 通过 FreeRTOS `xTaskGetTickCount`（`0x200526ac`，92 处调用核验）在 `cp_ui_tick()` 以 **5 Hz 纯整数/64 位梯形积分**（自研 `cp_udiv32` / `cp_udiv64_32`，**零浮点、零 `__aeabi_*` 依赖**）累计本次里程、行车时长、净耗电量、动能回收、均速/极速、峰值功率，并在 `chrg == 3` 时于 `subpageChrg` 下方 `y=372..404` 展示本段已充 kWh 与 SOC。
  - 通过 TCP `10004` `sub 27`（4B 功能块状态）与 `sub 28`（32B 遥测快照，52B 帧）回传车机；`TripHistoryStore.java` 负责解码、行程清零自动归档（最多 50 条）、电价估算（默认 `0.60 ¥/kWh`）与账本展示。
- **VHAL 只读探测与安全门禁**：
  - 新增 `VhalProbe.java`（反射只读调用 `CarPropertyManager.getPropertyList()` / `getProperty()`，绝不写入任何属性，也不假设任何第三方 App 数据可用），已接入 Tab ①「探测车况」按钮、手机控台 `vhal_probe` 与 `[CAST_PROBE]`。
  - `SafetyGuard.java` 同步扩展 `HOOK4_VA = 0x2019191CL` 及 `firmware_manifest.properties` `full_hook4` / `recovery_hook4` 校验（保持全部硬门禁不变）；`link_stub.py` 导出精确 `.text` 结束边界 `__code_end` 供 `analysis/verify_stub.py` 避免误报 `.rodata` 数据表。
- **验证状态**：GCC ASan/UBSan + TSan **12/12 通过**（含 >1.5 kWh 64 位无截断校验）；`build_dynamic.py --mode=all` 通过；精确 `.text` 分支扫描（`30420 B`）**`suspect=0`**；`run_tests.sh` **全部通过**；`build_apk.sh` 生成 APK v3 签名包 `ClusterPad.apk`（v4.0 / code 41）。待实车刷入 v4.0 固件后重点核验 `电流极性(+放电/-回收)`、`subpageChrg` 显示间距及 `[VHAL_PROBE]` 可读属性列表。

### 2.0a v3.10 核心升级（基于 v3.9 实车日志 `clusterpad_diag_20261227_234550.txt`）
- **实车投屏根因结论**：
  - `高德离屏(AutoSimilarWidgetService)`：`bindService` 与 `tx=1` 均返回成功，但实车日志显示 `isMapRunning val=0`，7.5s 收 0 帧（高德未在后台跑起来；且用户平时用的是 LingOS 分屏里的 `com.sgmw.psmap`）。
  - `虚拟副屏(VirtualDisplay)`：`CAST_PROBE` 显示 **`amDisplay=NO_DISPLAY_FLAG`**（`spm8666p2_64_mce` Android 9 不支持 `am start --display`）；`ImageReader` 在 `76ms` 吐出 1 帧空帧后误置 `gotFirstFrame=true`，导致冻结在 1 帧 27 秒。
  - `ADB screencap`：`1280×720`（3600KB）实测 `cap=227–335ms`、`enc=55–71ms`、`send=0ms`（总 ~2.5fps），瓶颈 100% 在 `adbd` 跨进程拷贝，编码与 UDP 传输极快。
  - 仪表 `sub 26` 壁纸热推通道已验证通畅（`20:27:11` 收到 `ACK seq=2 status=5 rtt=327ms`）。
- **新增悬浮桌面实时框选器 `RegionOverlayService.java`**：
  - 补齐 `AndroidManifest.xml` 中 `SYSTEM_ALERT_WINDOW` 声明，点击 Tab ① **`📐 去桌面框选`** 自动退回桌面/分屏地图并弹出可拖动悬浮胶囊；点击「开始框选」弹出全屏**透明镂空自由拖框**（四角+四边手柄、自由/锁比例切换、`左分屏`预设、同步画中画比例、`✓ 保存` / `✓ 保存并投屏`）。
  - 无悬浮窗权限时先尝试 `LocalAdb` 自动 `appops allow`，失败则提供 **4 秒延时退回桌面截图框选**兜底，彻底告别盲选。
- **优化投屏引擎与局部分屏清晰度**：
  - `VirtualDisplayCast.java`：立即检查 `am start --help` 是否含 `display`；需连续收到 `>= 2` 帧才认定出帧正常，3.5s 冻结自动回退。
  - `AmapMapSurfaceClient.java`：`isMapRunning=0` 明确提示并缩短回退等待（7.5s→4.5s）。
  - `StreamingController.java`：新增 `isFullRegion`、`presetRegionForName("split_map" = 0,0.09,0.68,0.72)`、`computeProjectionSize`（全屏走 `640×352` 硬件直缩，**局部裁剪保留原生 `1280×720` 避免放大发糊**）、`pipRectMatchingAspect`；`ENGINE_AUTO` 在有自定义裁剪或 `<当前屏幕>` 时直接走高速 `MediaProjection`（不抢前台、不再误拉起全屏 App 覆盖分屏）；`CAST_PROBE` 增加 `com.sgmw.psmap` 服务与悬浮窗权限探测。
  - `MainActivity.java`：新增 `onNewIntent` / `consumeAutoCastIntent` 支持浮层一键保存并启动无抢前台投屏；更新过期文案；`LanLogServer.java` 同步加入 `分屏地图` 预设。
- **修复实车日志暴露的其余 3 处 Bug**：
  - `ClusterBridgeService.java` + `LiveWallpaperPusher.java`：新增 `pushIfCustomExistsAsync`，在反向通道重连 (`forceReplayAll`) 与跟随车机日夜切换 (`onOemThemeChanged`) 时自动补推/清除 RAM 热推壁纸（修复此前仅 `MainActivity` 触发的问题）。
  - `VehicleIdentity.java`：识别实车 `cmd 112` 返回的 `E260S`（`p 26131554 8450555 E260SP600HA0140007`），修复第 7 项车型校验误报“暂无法 100% 确认”。
  - `NavNotificationService.java`：新增 `looksLikeNonMusicTitle` 过滤通过 `com.sgmw.lingos.music` 蓝牙 AVRCP 转发的抖音/B站/播客长标题，并跳过独立 `作词:` 词曲署名帧，减少无效歌词请求。

### 2.0 v3.9 核心升级（纠偏动态壁纸 + 实时上传热推 + 后台多引擎投屏 + 车灯坐标规范）
- **移除程序化动态壁纸**：按用户反馈删除 `DynamicWallpaperRenderer.java` 与极光/星空/轮播卡片，改为真正的**用户上传壁纸实时热推预览**。
- **固件 `v3.9` 新增 `sub 26` 上传壁纸热推（RAM）**：
  - `DrivingBg` 的 `draw_type` 由 `"default"` 改为 `"scale"`（兼容 `1280×480` 与 `640×240`）；
  - TCP `10004` `sub 26` 支持 `op=0 BEGIN` / `op=1 CHUNK`（8 KB 分片，总上限 128 KB + CRC32）/ `op=2 COMMIT` / `op=3 CLEAR`；
  - 仪表主线程通过 `jdec_decode_rgba8888` 解码至懒分配的 `"WPLV"`（`should_free_data=0`）并绑定 `DrivingBg`；若 `1280×480` 分配返回 OOM（`status=2`）或尺寸不一致（`status=6`），Android 端 `LiveWallpaperPusher.java` 自动降级为 `640×240`（600 KB）重试并记住安全尺寸；
  - **断电不落盘**（v3.10 起后台重连或切日夜自动补推），UI 与弹窗始终醒目提示**满意后请到「③ 刷写」重新打包刷写固定**；
  - 本地验证：GCC ASan/UBSan + TSan **11/11 通过**、`build_dynamic.py --mode=all` 重编通过、Capstone `/usr/bin/python3 analysis/verify_stub.py` **`full suspect branches: 0`**（未新增任何 OEM 外部符号地址）。
- **多引擎后台投屏 + 流畅度优化 + 全链路诊断日志**：
  - 恢复并升级 `AmapMapSurfaceClient.java`（`640×352` 直连高德 `AutoSimilarWidgetService`，真后台不抢前台，详细 `[MAPSURF]` 日志）；
  - 新增 `VirtualDisplayCast.java`（实验 Android 9 `VirtualDisplay` + `am start --display <id>`，真后台跑任意 App，详细 `[VDISP]` 日志与 `probeCapabilities`）；
  - `StreamingController.java` 支持 `自动优选 / 高德离屏(后台) / 虚拟副屏(后台) / 录屏高速(前台 MediaProjection 640×352 硬件直缩) / ADB 截图(兜底，MIN_COOLDOWN_MS 65ms→25ms)`；FPS 滑块上限提至 `25 fps`；每帧记录 `cap`/`enc`/`send` 耗时；
  - 新增 **「🧪 探测投屏」**（车机 Tab ① 与手机控台 `/api/cast/probe`）输出 `[CAST_PROBE]` 完整报告（`dumpsys display`、`wm size`、`AutoSimilarWidgetService` 探测、`screencap` 单帧测速、FW 版本与热推状态），方便实车导出日志分析。
- **全量素材尺寸与 30 层车模灯位坐标规范**：
  - 新增 [`ASSETS_SPEC.md`](./ASSETS_SPEC.md) 与 `AssetSpec.java`（暴露 `/api/assets/spec`），在车机 Tab ② 与手机控台可直接查看全部壁纸/装饰/徽章（明确注明收 `256×256` 自动合成 **`158×39` EV** / **`67×25` PHEV**）与全部 30 层 `NomCar*.png` 原厂/定制 `(x, y)` 和 `light_shifts (Δx, Δy)`。

### 2.1 （v3.8）壁纸上传“不生效”的根因与修复
- **根因（来自实车日志 `clusterpad_diag_20261227_011648.txt`）**：用户在 `01:09:00` 先刷入了 v3.7 固件，随后在 `01:10:50` / `01:14:17` / `01:14:28` 通过手机控台上传壁纸，但**没有重新打包并刷入仪表**。当时 v3.7 固件无壁纸热推协议（`sub==4` 只能切换已打包在 ROMA 中的资源名），因此预览刷新但实车仪表未变。
- **修复**：
  - 新增 `AssetOptions.java` 维护 `wp`/`icon`/`car` 三类来源（`stock`/`builtin`/`custom`）与 `rev`/`built_rev`/`flashed_rev` 版本号；
  - 任意上传/重置/来源切换/底包切换/外部手机控台修改均调用 `invalidateBuiltPackage()` 作废旧包、隐藏强制刷入按钮，并在车机与手机控台顶部展示 **「有未刷写变更」** 醒目横幅及 Tab ③ 提醒；
  - Tab ② 增加一键跳往 Tab ③ 按钮；Tab ③ 支持分项选择 **原厂 / 内置定制 / 我的自选**（`原厂` 从 `assets/base_stock_update.bin` 还原 OEM PNG，通过 `FirmwarePacker.restoreStock*` 实现，并移除不存在的 `CustomBg1.png` 写入）；
  - 修复 `LanLogServer.java`：`setWpSlot` 清空 `wpFileObj`/`wpFile.value`、上传后清空 `wpFile.value`、增加图标单独重置按钮、`handlePackImport` 支持子目录文件名匹配、`handlePackExport` 空包附带 `README.txt`、HEIC 格式友好报错（`ImagePipeline.isHeicFormat`）。

### 2.2 投屏目标 App 仍投当前页面问题
- **原因与说明**：`screencap` 截取的是车机当前物理前台画面；若选定高德等 App 后未成功拉起目标 App 或切回 ClusterPad，仪表就会持续显示当前前台页面。
- **修复**：重构 `StreamingController.launchTargetAppIfSelected`（使用调用方 `Context`、补齐 Intent flags、后台线程通过 `LocalAdb` 检查前台并兜底执行 `am start` / `monkey`）；投屏运行中切换目标 App 会自动拉起新目标；Tab ① 增加 **「切到目标 App」** 快捷按钮；车机与手机控台均补充 honest 提示说明。

### 2.3 画中画实时拖拽缩放
- **画中画实时调整**：`ClusterPreviewView.java` 新增 `PipListener` 与右下角 `↘` 缩放手柄，支持直接在预览框拖动移动 `(x, y)` 与拉伸宽高 `(w, h)`，实时同步滑块与仪表显示；Tab ① 参数滑块收起为可折叠区域。

### 2.4 UI 易用性、独立手机控台 & 移除紫夜
- 右侧升级为 4 个顶级页签：`① 联动`、`② 壁纸`、`③ 刷写`、`④ 手机控台`；滚动条保持可见提示；统一文案为 `手机控台`；修复 `28×28` → `256×256` 错字与多处残留 `v3.6` 标签。
- `MainActivity.onCreate` 自动启动 `LanLogServer`；Tab ④ 常驻展示 190dp 二维码、URL、复制/放大/启停、OTA 提取卡片与更新/免责/回滚入口。
- 彻底移除 `紫夜`（`purple`）模式，启动自动将历史 `"purple"` 迁移为 `"auto"`，保留扩展注释与「在线主题套装库（敬请期待）」占位卡片。

### 2.5 免责声明 & FAT32 U 盘回滚教程
- 新增集中配置 `AppConfig.java`，在 **首次启动弹窗（勾选无倒计时）**、**每次刷写/回滚前确认弹窗（勾选无倒计时）**、**`ℹ 免责/帮助` 关于弹窗**、**`README.md`** 4 处统一展示个人学习研究免责声明。
- 在 Tab ③、Tab ④、关于弹窗、刷写弹窗及 `README.md` 提供完整分步 **FAT32 U 盘官方回滚救砖教程**。

### 2.6 真实车型检测 & 分层强刷（`坚持刷入`）
- 新增 `VehicleIdentity.java`：采集 `ro.product.*`、`Build.*` 并保存仪表 `cmd 112` 原始十六进制与 ASCII 响应（`FirmwareUpdater.queryVersion112` 与 `handshake` 均会记录）。
- `SafetyGuard.java` 改为 7 项分层门禁：
  - **硬门禁（永不可绕过）**：车速 `|speed| > 0.5 m/s`（`VehicleState.UNSAFE`）、损坏/炸弹 zip、非法 UPDF 容器结构、三重 CRC 失败。
  - **默认拦截 + 二次确认 `坚持刷入`**：车型代码 / `cmd 112` `HV*` / 固件包 `HWID` / 代码段 SHA-256 / `mcuapp.bin` / 模式 / 缺失原厂备份不匹配。
- `UpgradeService.java` 增加 `EXTRA_FORCE_OVERRIDE` 与 `EXTRA_ASSET_REV`，成功（非回滚）后调用 `AssetOptions.markFlashed(...)` 并保存 `cmd 112` 响应。

### 2.7 一键 OTA 包提取 & 车型指纹通道
- 新增 `OtaExtractor.java`：扫描常见目录及 `/cache`、`/data/ota*`、`/data/fota`、`/data/data/*ota*`（含只读 `LocalAdb` 兜底），识别 `instrument.zip`、`update.bin`、`mcuapp.bin`、`update_config.txt`、`instrument_versions.txt` 及含仪表载荷的 MD5 命名 zip。
- 打包候选文件 + `getprop` + `Build.*` + `cmd 112` 原始响应 + 诊断日志至 `/sdcard/Download/ClusterPad_OTA_Extract_*.zip`，并暴露手机控台 `/api/ota/scan` 与 `/api/ota/download`。
- **默认不脱敏**，提供可选脱敏勾选框（建议公开发布前勾选以遮蔽 VIN / MAC / 序列号 / IMEI）。

### 2.8 自动检测更新 & ADB 自升级
- 新增 `UpdateChecker.java` 与零依赖只读 `ApkFileProvider.java`（`com.clusterpad.updateprovider`，仅暴露 `files/updates/update_latest.apk`）。
- 支持 `SHA256SUMS.txt` 校验 + API 28 签名证书匹配校验；优先通过 `LocalAdb` 后台执行 `pm install -r -d` + `am start`，失败自动回退系统安装器或手机控台 `/api/update/apk` 下载。
- `AppConfig.java` 单源配置仓库与镜像（`https://ghfast.top/,https://gh-proxy.com/` + GitHub 官方直连回退），可在 `⚙ 高级` 编辑。

### 2.9 其他关键修复
- `PsmapAidlBridge.java`：修复将回调字符串（如 `com.sgmw.navigation.NaviWidgetInfoCallback`）误当作 JSON 解析的问题，增加 `extractJsonObject(...)`、`readRemainingStrings(...)` 与异常包裹。
- **U 盘包与 CI 修复**：修复 `.github/workflows/release.yml` 与 `firmware/udisk_packages/custom/update/` 中 `md5.txt` 与 `instrument.zip.md5` 内容对调且小写的 bug，统一为原厂回滚包规范（`md5.txt` = 大写纯 MD5，`instrument.zip.md5` = `<UPPERCASE_MD5>  instrument.zip`）；重建 `udisk_custom_v3.7.zip` 包含正确的 `update/` 根目录结构及 `SW:V1.13-cp37`。

---

## 3. 核心模块索引

### Android App（`android-app/src/com/clusterpad/`）
- **配置与状态**：`AppConfig.java`（版本/更新源/免责声明/回滚教程）、`AssetOptions.java`（素材来源与 dirty 版本）、`ThemeState.java`（日夜/自动模式迁移）。
- **车型/安全/刷写**：`VehicleIdentity.java`、`SafetyGuard.java`、`VehicleState.java`、`BackupManager.java`、`FirmwarePacker.java`、`FirmwareUpdater.java`、`UpgradeService.java`、`OtaExtractor.java`。
- **更新**：`UpdateChecker.java`、`ApkFileProvider.java`。
- **控台与UI**：`MainActivity.java`（4 页签总控）、`LanLogServer.java`（HTTP 18080 手机控台）、`ClusterPreviewView.java`（可拖拽/缩放画中画预览）、`RegionOverlayService.java`（v3.10 悬浮桌面透明框选器）、`WallpaperCropDialog.java`、`QrCode.java`。
- **投屏与实时壁纸**：`StreamingController.java`、`AmapMapSurfaceClient.java`、`VirtualDisplayCast.java`、`LiveWallpaperPusher.java`、`VideoEncoderV3.java`、`UdpVideoSender.java`、`ScreenFrameConverter.java`、`ScreencapRaw.java`、`LocalAdb.java`。
- **联动与素材**：`ClusterBridgeService.java`、`Protocol.java`、`ReverseChannel.java`、`PsmapAidlBridge.java`、`NavController.java`、`NavAccessibilityService.java`、`NavNotificationService.java`、`LyricProviders.java`、`LrcCache.java`、`ImagePipeline.java`、`CarModelImporter.java`、`PngCodec.java`、`PixelOps.java`、`AssetSpec.java`。

### 固件与工具
- `firmware/cp_firmware.c`、`cp_trampoline.s`、`tjpgd_mini.h`、`link_stub.py`、`build_dynamic.py`、`repack.py`、`test_firmware_host.c`。
- `firmware/udisk_packages/{custom,rollback}/update/` 与 `udisk_custom_v3.9.zip`、`udisk_rollback_V1.13.zip`。
- `analysis/verify_stub.py`、`analysis/ANALYSIS.md`（若在本地运行需 `python3-capstone`）。
- `.github/workflows/release.yml`：推送 `main` 或 `v*` 标签自动跑 C ASan/UBSan/TSan + 固件重建 + `verify_stub.py` + JVM 单测 + 签名 APK + Release 发布。

---

## 4. 其他车型适配结论（勿误导）
- **纯资源换皮（`assets-only`）**：不需要反编译，用 `repack.py` 重打包 `UPDF v3 + ROMA` 与三重 CRC 即可。
- **完整动态引擎（`full`）**：**不能直接在固件末尾追加代码**。必须反汇编目标车型 `app` 段确认 3 个 Hook、外部符号地址、日夜寄存器和空闲 `0xFF` 空间。
- 仓库 `.gitignore` 中出现的 `firmware/49def1b56610b7224544cd183f6e46d5.zip` 为历史 MD5 命名包；实际 SGMW OTA 缓存路径未在源码中硬编码，因此 `OtaExtractor` 采用多目录 + `LocalAdb` 递归探测。

---

## 5. 已知限制与待实车验证（v3.10 实车测试清单）
1. **上传壁纸实时热推（`sub 26`）**：已验证 v3.9 仪表 ACK 通道正常（`status=5, rtt=327ms`）。待实车在 Tab ②/手机控台真正上传一张自定义壁纸，观察 `[WP_LIVE]` 是否返回 `status=0` 及分辨率是否命中 `1280×480` 还是降级 `640×240`；并验证熄火重连与切换日夜后 `ClusterBridgeService` 是否自动补推。
2. **悬浮桌面框选 + 局部高清 `MediaProjection`**：在 Tab ① 点 **「📐 去桌面框选」** → 回到 LingOS 分屏地图框选左侧地图 → 点 **「✓ 保存并投屏」**，实测 `MediaProjection` 捕获 `1280×720` 局部裁剪后的 `fps`、`enc+tx ms` 与清晰度。
3. **高德离屏 & `psmap` 服务探测**：在先手动打开高德地图（使 `isMapRunning=1`）后再测 `高德离屏(后台)`；同时点一次 **「🧪 探测投屏」** 查看新增的 `com.sgmw.psmap` 服务列表，确认内置导航是否暴露离屏 Surface。
4. **虚拟副屏结论**：已实测 `spm8666p2_64_mce` Android 9 上 `amDisplay=NO_DISPLAY_FLAG`（不支持 `am start --display` 投放第三方 Activity）。
5. **仓库可见性**：`honlam6/e260s-clusterpad` 目前为 `PRIVATE`，自动更新与国内镜像在转为 `PUBLIC` 后生效；若改名需更新 `AppConfig.DEFAULT_GITHUB_REPO`（或用户在 `⚙ 高级` 修改）。
6. **`cmd 112` 已确认**：实车返回 `p 26131554 8450555 E260SP600HA0140007`（已接入 `VehicleIdentity` 精确匹配）；`NavAccessibilityService` 实车显示 `已授权·待连接`（`psmap` AIDL 与高德广播正常工作，无障碍服务后续可按需排查重绑）。
7. **外部参考 `xiaoling-assistant`（Gitee）**：本环境无法访问 Gitee 仓库，如需逐行对比其免刷机推壁纸方案（如是否写 Flash/LittleFS 分区），请上传其压缩包或贴出关键代码。
8. **主题套装在线库**：当前仅为占位卡片，后续可接入公开静态清单仓库（保留校验与签名）。

---

## 6. 文档更新清单（以后每次重要改动必看）
- [ ] 更新本文件顶部版本、最后更新日期及“关键产物 SHA-256”（若固件或 U 盘包变动）
- [ ] 在第 2 节追加本次重要变更及根因分析（不删除历史关键结论）
- [ ] 若新增/删除文件或修改协议/端口/门禁，同步更新第 3 节索引
- [ ] 若实车验证完成或发现新限制，更新第 5 节待办状态
- [ ] 同步检查 `README.md` 与 `CONTRIBUTING.md` 是否与现状一致

---

## 7. 构建与测试命令

```bash
# C 固件引擎主机端测试（ASan + UBSan + TSan）
clang -O1 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
clang -O1 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan

# 固件全量重建与 3-Hook 验证（需 arm-none-eabi / clang 与 python3-capstone）
python3 firmware/build_dynamic.py --mode=all
python3 analysis/verify_stub.py

# Android JVM 单测（含纯 Java + 安全/FOTA/协议/排版/采样/v3.8 工具）
bash android-app/tests/run_tests.sh

# 构建车机端调试/签名 APK
cd android-app && bash build_apk.sh
```
