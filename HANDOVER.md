# ClusterPad 交接文档（App v3.8 / 内置固件 v3.7）

> [!IMPORTANT]
> **维护约定（强制）**：今后凡是有**重要变更**（包括但不限于：版本发布、功能新增/删减、Bug 根因与修复、固件偏移/协议/U 盘包规范变化、安全门禁调整、仓库地址/可见性变化、实车验证结论、未完成待办），**必须同步更新本文件**，保持“文档 = 仓库现状”，避免后续会话或贡献者踩旧信息坑。

> 适用基准车型：**2024 款宝骏悦也 Plus 旗舰版（SGMW E260S / `HV10260P`）**
> 组合仪表：AMT630HV100 / ARMv7 FreeRTOS + AWTK（1280×480）
> 车机端：Android 9（MT6771，`usb1` = `192.168.2.99`，仪表 = `192.168.2.100`，`service.adb.tcp.port=5557`）
> 最后更新：2026-12-26（对应 **v3.8** App 发布，内置固件保持 **v3.7**）

---

## 1. 当前交付状态（v3.8 App / v3.7 固件）

| 事项 | 状态 |
|---|---|
| App 版本 | **v3.8**（`versionCode=38`，`versionName="3.8"`，4 页签极简主界面 + `⚙ 高级` + `ℹ 免责/帮助`） |
| 内置固件版本 | **v3.7**（**本轮未改动 C/ASM 固件源码或二进制**，已刷 v3.7 的仪表无需重刷固件即可使用动态壁纸与新控台） |
| 固件内核（v3.7 未变） | 纯 C ARMv7 引擎（`cp_firmware.c` + `cp_trampoline.s` + `tjpgd_mini.h`），3-Hook 主线程安全架构（`0x2008EC80` + `0x200524CC` + `0x201B34A8`）；`graphic_buffer_t` 读写锁 + RGBA8888；硬件日夜寄存器 `0x2207dfe0`（sub25） |
| 仓库地址与可见性 | `honlam6/e260s-clusterpad`（**当前为 `PRIVATE` 私有仓库**；国内加速镜像与未认证 GitHub Releases API 会返回 404，改为 `PUBLIC` 后自动更新生效；若改名需在 `AppConfig.java` 或车机 `⚙ 高级` 中更新 `owner/repo`） |
| 构建约束 | `android-app/` 零 Gradle、零外部依赖、**严格 Java 8 语法**、`minSdk 28` / `targetSdk 28` |

### 关键固件与 U 盘包 SHA-256（v3.7 基准）

- 完整动态固件 `firmware/update_final.bin`：`91bcb8e010b8f780ded316c7e8d10ff3f9e68c0461bd8e08d17ed5387e639852`
- 完整刷机包 `firmware/cluster_ICsystem_final.zip`：`a0cbb1856af818567e40d88c9158086723311ef7178254c9e8fdbed326932d95`（MD5：`CDD4AE370943F5B5005A2968650F4257`）
- 恢复兜底包 `firmware/cluster_ICsystem_recovery.zip`：`1c8ef2ef4d5b7434d19075baf633c338d860307341b8b5a73db16fb10e9c528f`
- 纯资源安全包 `firmware/cluster_ICsystem_assets.zip`：`509d228a01d7295a9c1471267fb167ecf0fc2a6c0913b206b8a7a496c8e236f9`
- U 盘定制包 `firmware/udisk_packages/udisk_custom_v3.7.zip`：`907eba6a6727b58bfe271cf3bcccd55776bb11bb50bea7b24c7a46a58e612693`（已修复为标准 `update/` 根目录结构 + `SW:V1.13-cp37` + 大写 MD5 格式）
- U 盘回滚包 `firmware/udisk_packages/udisk_rollback_V1.13.zip`：`7de422df94d02728d640427a0496d9e2111ae07232ad70e59673d50e5b723588`（原厂未改动，MD5：`029F54FE047354931AB0D77C52033117`）

---

## 2. v3.8 重点改动与根因记录

### 2.1 壁纸上传“不生效”的根因与修复
- **根因（来自实车日志 `clusterpad_diag_20261227_011648.txt`）**：用户在 `01:09:00` 先刷入了 v3.7 固件，随后在 `01:10:50` / `01:14:17` / `01:14:28` 通过手机控台上传壁纸，但**没有重新打包并刷入仪表**。仪表固件无静态壁纸热更新协议（`sub==4` 只能切换已打包在 ROMA 中的资源名），因此预览刷新但实车仪表未变。
- **修复**：
  - 新增 `AssetOptions.java` 维护 `wp`/`icon`/`car` 三类来源（`stock`/`builtin`/`custom`）与 `rev`/`built_rev`/`flashed_rev` 版本号；
  - 任意上传/重置/来源切换/底包切换/外部手机控台修改均调用 `invalidateBuiltPackage()` 作废旧包、隐藏强制刷入按钮，并在车机与手机控台顶部展示 **「有未刷写变更」** 醒目横幅及 Tab ③ 提醒；
  - Tab ② 增加一键跳往 Tab ③ 按钮；Tab ③ 支持分项选择 **原厂 / 内置定制 / 我的自选**（`原厂` 从 `assets/base_stock_update.bin` 还原 OEM PNG，通过 `FirmwarePacker.restoreStock*` 实现，并移除不存在的 `CustomBg1.png` 写入）；
  - 修复 `LanLogServer.java`：`setWpSlot` 清空 `wpFileObj`/`wpFile.value`、上传后清空 `wpFile.value`、增加图标单独重置按钮、`handlePackImport` 支持子目录文件名匹配、`handlePackExport` 空包附带 `README.txt`、HEIC 格式友好报错（`ImagePipeline.isHeicFormat`）。

### 2.2 投屏目标 App 仍投当前页面问题
- **原因与说明**：`screencap` 截取的是车机当前物理前台画面；若选定高德等 App 后未成功拉起目标 App 或切回 ClusterPad，仪表就会持续显示当前前台页面。
- **修复**：重构 `StreamingController.launchTargetAppIfSelected`（使用调用方 `Context`、补齐 Intent flags、后台线程通过 `LocalAdb` 检查前台并兜底执行 `am start` / `monkey`）；投屏运行中切换目标 App 会自动拉起新目标；Tab ① 增加 **「切到目标 App」** 快捷按钮；车机与手机控台均补充 honest 提示说明。

### 2.3 画中画实时拖拽缩放 & 实验版动态壁纸
- **画中画实时调整**：`ClusterPreviewView.java` 新增 `PipListener` 与右下角 `↘` 缩放手柄，支持直接在预览框拖动移动 `(x, y)` 与拉伸宽高 `(w, h)`，实时同步滑块与仪表显示；Tab ① 参数滑块收起为可折叠区域。
- **动态壁纸（实验版 · 免刷机）**：新增 `DynamicWallpaperRenderer.java`（`极光呼吸` / `流光星空` / `晨昏流光` / `日夜轮播`），复用现有 v3.7 `STRM` UDP 10005 通道以约 5 fps 推流（`640×352`），**无需修改仪表固件**，与投屏互斥，刷写时自动停止让位。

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
- **控台与UI**：`MainActivity.java`（4 页签总控）、`LanLogServer.java`（HTTP 18080 手机控台）、`ClusterPreviewView.java`（可拖拽/缩放画中画预览）、`WallpaperCropDialog.java`、`QrCode.java`。
- **投屏与动态壁纸**：`StreamingController.java`、`DynamicWallpaperRenderer.java`、`VideoEncoderV3.java`、`UdpVideoSender.java`、`ScreenFrameConverter.java`、`ScreencapRaw.java`、`LocalAdb.java`。
- **联动与素材**：`ClusterBridgeService.java`、`Protocol.java`、`ReverseChannel.java`、`PsmapAidlBridge.java`、`NavController.java`、`NavAccessibilityService.java`、`NavNotificationService.java`、`LyricProviders.java`、`LrcCache.java`、`ImagePipeline.java`、`CarModelImporter.java`、`PngCodec.java`、`PixelOps.java`。

### 固件与工具
- `firmware/cp_firmware.c`、`cp_trampoline.s`、`tjpgd_mini.h`、`link_stub.py`、`build_dynamic.py`、`repack.py`、`test_firmware_host.c`。
- `firmware/udisk_packages/{custom,rollback}/update/` 与 `udisk_custom_v3.7.zip`、`udisk_rollback_V1.13.zip`。
- `analysis/verify_stub.py`、`analysis/ANALYSIS.md`（若在本地运行需 `python3-capstone`）。
- `.github/workflows/release.yml`：推送 `main` 或 `v*` 标签自动跑 C ASan/UBSan/TSan + 固件重建 + `verify_stub.py` + JVM 单测 + 签名 APK + Release 发布。

---

## 4. 其他车型适配结论（勿误导）
- **纯资源换皮（`assets-only`）**：不需要反编译，用 `repack.py` 重打包 `UPDF v3 + ROMA` 与三重 CRC 即可。
- **完整动态引擎（`full`）**：**不能直接在固件末尾追加代码**。必须反汇编目标车型 `app` 段确认 3 个 Hook、外部符号地址、日夜寄存器和空闲 `0xFF` 空间。
- 仓库 `.gitignore` 中出现的 `firmware/49def1b56610b7224544cd183f6e46d5.zip` 为历史 MD5 命名包；实际 SGMW OTA 缓存路径未在源码中硬编码，因此 `OtaExtractor` 采用多目录 + `LocalAdb` 递归探测。

---

## 5. 已知限制与待实车验证
1. **仓库可见性**：`honlam6/e260s-clusterpad` 目前为 `PRIVATE`，自动更新与国内镜像在转为 `PUBLIC` 后生效；若改名需更新 `AppConfig.DEFAULT_GITHUB_REPO`（或用户在 `⚙ 高级` 修改）。
2. **动态壁纸（实验版）**：基于 ~5fps UDP 10005 推流，待实车评估流畅度、仪表功耗与切换投屏/刷写时的稳定性。
3. **画中画拖拽/缩放与目标 App 自动拉起**：需在实车 1080p/2325×1280 车机屏上核对触控手感与不同车机 Rom 下 `am start` 表现。
4. **OTA 缓存路径**：待实车验证 `OtaExtractor` 在车机有待安装 OTA 包时能否自动命中缓存文件。
5. **`cmd 112` 原始响应格式**：待实车记录一次真实 `HV*`/版本字节串，以进一步精化 `VehicleIdentity.evaluateModelMatch`。
6. **主题套装在线库**：当前仅为占位卡片，后续可接入公开静态清单仓库（保留校验与签名）。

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
