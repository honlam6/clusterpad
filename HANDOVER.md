# ClusterPad 交接文档（App v6.8 / 硬解显示引擎固件 v5.0）

> [!IMPORTANT]
> **维护约定（强制）**：今后凡是有**重要变更**（包括但不限于：版本发布、功能新增/删减、Bug 根因与修复、固件偏移/协议/U 盘包规范变化、安全门禁调整、仓库地址/可见性变化、实车验证结论、未完成待办），**必须同步更新本文件**，保持“文档 = 仓库现状”，避免后续会话或贡献者踩旧信息坑。

> 适用基准车型：**2024 款宝骏悦也 Plus 旗舰版（SGMW E260S / `HV10260P`）**
> 组合仪表：AMT630HV100 / ARMv7 FreeRTOS + AWTK（1280×480）
> 车机端：Android 9（实测 `spm8666p2_64_mce` / MT8666 平台，`1280×720@160dpi`，`usb1` = `192.168.2.99`，仪表 = `192.168.2.100`，`service.adb.tcp.port=5557`）
> 最后更新：2027-01-02（**v6.8：修复 OTA LocalAdb 静默覆盖安装（`sync: SEND` 直推 + 会话式 `pm install` + 自动重开）、修复车道方向全显示直行（含 14 种箭头与掉头弧线方向）、加固 113/1 `/sd` 清理重挂探针为不存在子目录 `__cp_sd_clean__/x.zip` 并轮询 112 就绪、修复 U 盘回滚包本地识别/自动解压/`/otadata` 全路径读取**）

---

## 1. 当前交付状态（v6.8 App / v5.0 硬解显示引擎固件）

| 事项 | 状态 |
|---|---|
| 分支与版本 | **v6.8**（`versionCode=68`，`versionName="6.8"`，内置 `BUNDLED_FW_VERSION="5.0"`，未改固件） |
| 核心架构 | **Android 宿主端 `1280×480` Canvas 全帧渲染 + 仪表 AMT630HV100 硬件 MFC JPEG 解码直推 LCD Layer 0（关闭原厂 Layer 1）**；零盲调 AWTK 像素坐标、零 ROMA/AWTK 资源改动，仅 2 个最小化 ARM Hook |
| 仪表固件内核 | 纯 C ARMv7 引擎（`firmware/cp_v5_firmware.c` + `firmware/cp_v5_trampoline.s` + `firmware/cp_v5.ld`），经 `analysis/app.asm` 逐一核验 E260S 35 个函数 + 2 个 Hook + 9 个全局地址；默认 `display_allowed=1` 首帧直进 v5，方向盘翻页切换 ClusterPad 信息副卡，3 秒看门狗/App/手机控台/FOTA 自动还原原厂 |
| 协议与全量信号 | 自研 CPV5 二进制协议：TCP `10004` 控制与 `204 B` 原始车况遥测（`pkt10[112]` + `pkt11[56]` + 心跳），TCP `10006` 零拷贝自适应 20fps `1280×480` JPEG 视频流；完整解码 40+ 故障/状态指示灯、13 路车门/灯具状态、四轮胎压温度、档位/驾驶模式、`+102.0 kW` 功率偏移与时钟（详见 `docs/e260s_signal_map.md`） |
| 视觉风格与定制 | **8 套单源渲染风格**（`Horizon Pro 星际视界`、`Taycan Chrono 泰坎双环`、`Aurora Wing 极光翼境`、`Vinyl Stage 黑胶剧场`、`Cyber Track 赛道竞速`、`Minimalist Zen 极简禅意`、`Aero HUD 战机平显`、`Retro Pixel 复古电玩`）+ 昼/夜双配色 + **5 层壁纸光学合成**（Cover 裁剪/景深虚化/自动亮度压暗/渐晕护眼带/自适应毛玻璃卡片，可调压暗/虚化/卡片浓度/日夜共用）+ **11 个可调控件 + 全屏背景层** + 30 层车模 + 8 种导航转向图标 + 四轮胎压温度 + 4 页副卡 + 方向盘翻页 1.5s 页码高亮 + 壁纸/车模/风格免重刷实时热换 |
| 投屏与性能 | 自适应画中画/自由画中画/全屏沉浸三形态（按框选比例自适应窗口，零二次 Cover 裁剪）；`copyPixelsFromBuffer` 零逐像素循环 + Skia 单次裁剪缩放；事件驱动渲染循环 + 64-bit 场景指纹跳过静态重绘 + 1s 缓存 JPEG 保活；每帧零 Shader 分配；停止投屏释放 15~30MB 位图；手机控台 4 线程池 |
| WP7 原生 JPEG（实验/默认关） | `android-app/native/` 零依赖 C 编码器（SOF0 Baseline，4:2:2 / 4:4:4，Annex-K Huffman，分离式 DCT），预编 `android-app/lib/{arm64-v8a,armeabi-v7a}/libcp_jpeg.so`；**v6.3 起默认关闭**（v5.0 固件 LCD Layer 0 固定为 `YUV420 NV12`，默认使用系统 `Bitmap.compress` Q92 4:2:0）；已修复 RGBA 字节序红蓝反序 |
| 保留能力 | 完整保留全部功能与踩坑成果：高德 AIDL（30407+80189、禁止 tx1 拉起）、内置 psmap AIDL（tx 28/29/30）、无障碍碎片合并与规划页过滤、歌词/专辑封面/进度条/AVRCP 过滤、手机网页控台、OTA 提取、匿名统计与自动更新、`SafetyGuard` 全部硬门禁与免责弹窗、U 盘回滚包 |
| 构建约束 | `android-app/` 零 Gradle、零外部依赖、**严格 Java 8 语法**、`minSdk 28` / `targetSdk 28` |

### 关键构建产物 SHA-256（v5.0 `main` 基准）

- v5.0 硬解引擎固件 `firmware/update_v5.bin`（及 `android-app/assets/base_v5_update.bin`）：`82439243863314cda5a153736bf0908fe7d511943af3e3d55a93d3c79592356a`（`20551616 B`，代码段 `fw[0x40:roma_off]` SHA-256 = `11ff731b5ba25217ede0e6f9e9be78996bfb86ee6be6b99e81657018799b120a`，`.text` `3644 B`，`suspect branches: 0`）
- v5.0 刷机包 `firmware/cluster_ICsystem_v5.zip`：`d2aa50214f967ab9dbf88428317a465454e63f19212e5cf6eee0c2ecb45dfcfe`（`11 MB`）
- 签名安装包 `releases/ClusterPad_v5.0_release.apk`（v5.0 / code 51，APK v3 签名）：见最新 GitHub Release `v5.0` 的 `SHA256SUMS.txt`
- U 盘回滚包 `firmware/udisk_packages/udisk_rollback_V1.13.zip`：`7de422df94d02728d640427a0496d9e2111ae07232ad70e59673d50e5b723588`（原厂未改动，MD5：`029F54FE047354931AB0D77C52033117`）

---

## 2. 版本重点改动与根因记录

### 2.0p v6.8 OTA LocalAdb 静默覆盖安装、车道方向全变直行、`/sd` 满盘清理探针与 U 盘回滚识别修复（2027-01-02）
- **问题 ①：OTA 走 LocalAdb 不会自动覆盖安装**
  - **根因**：
    1. `UpdateChecker.installViaLocalAdb()` 用 `ImagePipeline.atomicCopy()` 把 APK 复制到 `/sdcard/Download/ClusterPad_update.apk`（整包读入 Java 堆），而 `MainActivity.ensureStoragePermission()` 只申请了 `READ_EXTERNAL_STORAGE` 未申请 `WRITE_EXTERNAL_STORAGE`，未手动授权时直接 `EACCES` 失败；
    2. 后台命令 `nohup sh -c 'sleep 1; cp ... && pm install -r -d ...' >/data/local/tmp/cp_upd.log 2>&1 & echo LAUNCHED` 缺少 `</dev/null` 与 `setsid`，Android 9 `adbd` 关闭 PTY 后子进程易被杀或阻塞超时；且在 `cp` 和 `pm install` 执行前就返回 `null`（假成功），静默失败也不回退系统安装器、不展示真实 `adbErr`；
    3. 无条件传 `-d`（降级标志）；`LocalAdb.shell()` 超时固定 15s（不足以完成安装/dexopt），且未读取 `CNXN` 的 `maxData`、无 `sync: SEND` 直推；
    4. `BootAndWakeReceiver` 在 `ACTION_MY_PACKAGE_REPLACED` 后未重新拉起 `MainActivity`。
  - **修复**：
    1. `LocalAdb.java`：解析 `CMD_CNXN` `maxData`（`4096..262144`）、新增 `shell(ctx, cmd, timeoutMs)`、新增标准 `sync: SEND` 流式直推 `pushFile()`（十进制模式 `0100644=33188`，无需 `/sdcard` 与存储权限）。
    2. `UpdateChecker.java`：改为优先 `LocalAdb.pushFile()` 直推 `/data/local/tmp/cp_upd.apk`（回退 `getExternalFilesDir("updates")` / `/sdcard/Download` 流式复制 + 同步 `cp`）并校验 `wc -c` 字节数；仅降级时附 `-d`；优先使用同步 `pm install-create` / `install-write` / `install-commit`（60s 超时，失败精准返回 `Failure [...]` 并清理会话/临时包，兼容回退 `pm install`）；`setsid` + `</dev/null` + `trap '' HUP` 独立重启脚本（带 `cp_upd.cancel` 保护）；`parseAssetUrls`/`parseReleaseJsonPure` 改用 `findMatchingBracket` 括号深度匹配。
    3. `BootAndWakeReceiver.java`：监听 `ACTION_MY_PACKAGE_REPLACED` 并消费同步 `commit()` 的 `pending_ota_relaunch` 自动重开 `MainActivity`。
    4. `MainActivity.java`：`ensureStoragePermission()` 补齐 `WRITE_EXTERNAL_STORAGE`；回退系统安装器时展示真实 `adbErr`。
- **问题 ②：地图车道方向全部显示为直行**
  - **双根因**：
    1. `NavController.defaultLaneType(icon)` 与 `CommonWidgetDrawers.laneTypeForIcon(icon)` 仅映射了 `21..25`，对所有标准高德车道图标 `0..20`（直行/左转/右转/掉头/组合）全部返回 `0` → `default: return 1`（直行）；
    2. `handlePsmapLane` / `applyAmapLanes` 将 `frontLaneType` / `trafficLaneType`（高德车道属性字段，常见值 `1`=普通车道）误当作箭头方向枚举，直接覆盖成 `1`（直行）。同时 `drawLeftUTurnShape` 原弧度 `0°,180°` 画成了倒置半圆。
  - **修复**：
    1. `CommonWidgetDrawers.laneTypeForIcon(icon)` 设为 `public` 单源真值，完整覆盖 `0..25`（`255` 返回 `0`）并绘制 14 种矢量车道箭头（直/左/右/直左/直右/左掉头/左右/直左右/右掉头/直左掉头/直右掉头/左+左掉头/右+右掉头/直左+左掉头）；掉头弧线修正为 `start=180°, sweep=180°`（顶部拱弧）。
    2. `NavController.defaultLaneType(icon)` 直接委托 `CommonWidgetDrawers.laneTypeForIcon(icon)`；`handlePsmapLane` 与 `applyAmapLanes` 始终由图标计算方向（不再被车道属性字段覆盖），`handlePsmapLane` 保留 `0..25` 归一化空间（仅对 `>25` 的原始高德码调 `normalizeLaneIcon`）。
- **问题 ③：仪表 `/sd` 满盘清理探针加固（`7121` / `7111`）**
  - **反汇编核验（`analysis/app.asm` `0x2008e4dc..0x2008e684`）**：`cmd=113/1` 直接拼接 `"/sd/" + name + ".md5"` 调 `ff_fopen(..., "wb")`；原探针 `__cp_sd_clean__?.zip` 依赖 FreeRTOS+FAT 对 `?` 的拒绝，未必触发 `FF_Open` 失败。现改为不存在子目录 **`__cp_sd_clean__/x.zip`**（`ff_fopen` 必报 `FF_Open: Path not found` 返回 `7111`，连发 4 次稳定触发 `FF_SDDiskFormatRemount("/sd")` 格式化清空历史残留），等待时间增至 `5s` 并轮询 `cmd=112`（最多 4×2s）确认重挂完成后再恢复握手上传。
- **问题 ④：下载回滚包 `udisk_rollback_V1.13.zip` 走 U 盘无法识别**
  - **包本体核验**：仓库与已发布 `v6.7` Release 中的 `udisk_rollback_V1.13.zip` 字节一致（SHA-256 `7de422df94d02728d640427a0496d9e2111ae07232ad70e59673d50e5b723588`，`zip testzip` 无错），内含 `update/{instrument.zip, instrument.zip.md5, instrument_versions.txt, md5.txt, update_config.txt}`，两处 MD5 均为 `029F54FE047354931AB0D77C52033117`，`update.bin` 代码段哈希与 `firmware_manifest.properties` 原厂基准完全匹配（未改动任何固件二进制）。
  - **App 端根因与修复**：
    1. `TabFlashController.handleLocalPackage()` 自动识别并解压 U 盘嵌套包 `update/instrument.zip` 到 `files/local_picked_instrument.zip` 后再执行 `SafetyGuard.inspect`。
    2. `FirmwareRepository.tryProvisionStockBackupFromLocal()` 原 `ls -1 /otadata /data/otadata` 输出裸文件名却校验 `startsWith("/otadata/")`（全部跳过）；现改为 `ls -1d /otadata/* /data/otadata/*`。同时新增动态扫描挂载 U 盘（`/storage/<VOL>`、`/mnt/media_rw/*`、`/mnt/usb*`）及各自 `/update` 子目录、`Download/update`、`ClusterPad/update`，并按 `instrument.zip > rollback > md5 > update.bin` 优先排序。
    3. `FirmwareRepository.tryProvisionStockBackupFromFile()` 改用文件头魔数（`PK` / `UPDF`）替代扩展名 `.bin` 判断。
    4. `MainActivity.showFilePicker()` 增加 `📥 下载目录` 与动态 `💾 U 盘` 快捷入口；`AppConfig.USB_ROLLBACK_GUIDE` 与 `README.md` 补充防双层解压（必须是 `U盘/update/`）与同版本号 `SW:V1.13` 跳过提示。
    5. 注意：默认 `sync-gitee` 不上传 11MB 固件包到 Gitee，云端回滚包由 Cloudflare Worker（`https://cluster.honlam.top/update/download/udisk_rollback_V1.13.zip`）与 GitHub Release 提供。
- **测试/构建**：`TestSecurityAndProtocol` 新增真实回环 mock `adbd` `sync: SEND`（`maxData=4096` 多分片校验）、OTA 会话/括号匹配测试、全量车道方向（含 `frontLaneType`/`trafficLaneType=1` 回归 & `0..25` 单源一致）、`__cp_sd_clean__/x.zip` `/sd` 清理探针校验、真实 `udisk_rollback_V1.13.zip` 解压+原厂代码哈希校验、USB 挂载目录发现与 `/otadata` 全路径解析测试；`bash android-app/tests/run_tests.sh` 全部通过，`build_apk.sh` 构建 **v6.8 / code 68**。**待实车验证**：车机 OTA LocalAdb 静默覆盖安装并自动重启、v6.8 `/sd` 满盘自动格式化重挂刷写、实车高德/psmap 多方向车道箭头显示。

### 2.0o v6.7 8 套风格底部铺满 480px、旧布局自动迁移与 Gitee 大附件上传修复（2027-01-02）
- **仪表盘底部未铺满（硬编码底部留白）**：8 套风格默认布局底部控件原先全部结束于 y=456~464，导致 480px 屏幕底部残留 16~24px 空带。现将每列最下方控件高度延伸至 y=480：Horizon Pro（BATTERY_RANGE 144 / CAR_STAGE 252 / TRIP_TPMS_CARD 210）、Taycan Chrono（102×3）、Aurora Wing（118 / 232 / 182）、Vinyl Stage（NAV_CARD 122 / TRIP_TPMS_CARD 120）、Cyber Track（BATTERY_RANGE 174 / CAR_STAGE 150 / MEDIA_LYRIC 96）、Minimalist Zen（218 / 240 / 240）、Aero HUD（BATTERY_RANGE 242 / NAV_CARD 136 / MEDIA_LYRIC 210）、Retro Pixel（BATTERY_RANGE 126 / CAR_STAGE 266 / TRIP_TPMS_CARD 212）；零重叠/越界校验通过并重生成 `docs/previews/v6/` 19 张预览图。
- **旧用户布局迁移**：新增 `ClusterLayoutConfig.extendBottomToCanvas()`（把底边落在 440..479px 的旧预设控件延伸到 480，保留 x/y/w/scale/alpha/visible），`Cpv5Transport.start()` 读取 `v5_layout_json` 后按 `v6_layout_bottom_fill_v66` 一次性迁移并回写，避免老车保存的旧预设继续留白。
- **CI 修复（Gitee Release 大附件上传超时）**：v6.6 `sync-gitee` 失败根因是 `scripts/gitee_release.py` 对 11MB 固件 zip 使用 180s 上传超时，跨境写超时后直接判失败。现将 API/上传超时分离（JSON 600s、文件上传 900s）、上传独立 4 次退避重试、上传前查询 Gitee 已有附件并跳过同名已上传项（避免重复附件），并在日志中输出耗时与字节数。**进一步提速**：GitHub Actions→Gitee 实测大文件仅 ~20KB/s（v6.7 两个 11MB 固件上传耗时 ~68 分钟），因此默认 `sync-gitee` 只上传源码镜像 + APK + SHA256SUMS，不再上传两个 11MB 固件 zip；固件由已部署的 Cloudflare Worker `/update/download/<asset>` 代理（`https://cluster.honlam.top`，已实测 HTTP 200）与 GitHub 国内镜像兜底，App `FirmwareRepository.downloadReleaseAsset()` 按 Gitee→Worker→GitHub 顺序自动回退。需要强制上传时可用 `workflow_dispatch` 的 `gitee_firmware=true`。
- **测试/构建**：`bash android-app/tests/run_tests.sh` 全部通过（含 8 套预设可见底边=480、旧布局迁移测试、FirmwareUpdater 规范文件名与 7121 /sd 清理重挂测试、UpdateChecker 多源选新测试）；`build_apk.sh` 构建 **v6.7 / code 67** APK。**待实车验证**：v6.7 刷写 v5.0 包自动触发 `/sd` 清理重挂是否成功、底部铺满效果。

### 2.0n v6.6 刷写拒绝码 7121 根因修复、Gitee 发版超时与更新滞后修复（2027-01-01）
- **实车 P0 根因 ①：刷写 `cmd=113/2, errorCode=7121 (0x1BD1)` 仪表明确拒绝**：
  - **反汇编实证**（`analysis/app.asm` `0x2008e3b0..0x2008f800`）：`cmd=113/2` 打开 `/sd/<filename>`（`"a+"`）并 `fwrite`；若 `fopen` 失败（`create %s fail.`）或 `fwrite` 写入字节数不足（`error! rev data_length isn't equal to read data_length.`，即 `/sd/` 满盘 ENOSPC），仪表返回 `0x1BD1`（`7121`）。`cmd=116/1` 安装完成后**从不删除 `/sd/<filename>`**，仅在 `cmd=113/1` 收到**同名文件**且 MD5 不同时才删除旧文件。
  - **泄漏来源**：`UpgradeService.stagePrivateZip()` 每次生成随机暂存名 `staged_upgrade_<System.nanoTime()>.zip`，`FirmwareUpdater.upgrade()` 直接把 `file.getName()` 发给仪表，导致历史每次刷写/重试都在仪表 `/sd/` 永久残留 11~15 MB 垃圾文件，数次后彻底塞满 `/sd/`。
  - **完整错误码表**（反汇编核验）：`7111 (0x1BC7)` 113/1 创建 `.md5` 失败（连续 4 次自动触发 `FF_SDDiskFormatRemount("/sd")`）；`7121 (0x1BD1)` 113/2 `/sd` 写入失败/满盘；`7122 (0x1BD2)` 分片长度/状态非法；`7123 (0x1BD3)` 断点偏移不匹配；`7141 (0x1BE5)` 113/4 MD5 校验失败；`7301 (0x1C85)` 115/1 车速非 0；`7302 (0x1C86)` 115/1 未挂 P 档/上电条件不满足；`7411 (0x1CF3)` 116/1 解压安装失败。
  - **修复**：
    1. `FirmwareUpdater.upgrade()` 固定向仪表发送原厂规范文件名 `REMOTE_FILENAME = "instrument.zip"`，确保每次刷写自动覆盖复用 `/sd/instrument.zip` 空间、永不再泄漏。
    2. 针对**已经满盘的历史车辆**：首次遇到 `7121`（113/2）或 `7111`（113/1）时，自动发送 4 次含非法 FAT 字符 `?` 的 `113/1` 探针触发仪表原厂内置的 `FF_SDDiskFormatRemount("/sd")`（仅格式化 FOTA 暂存分区，不触碰系统固件），等待 3s 重连后自动重新握手上传（单次升级最多触发一次，避免死循环）。
    3. `FirmwareUpdater.exchange()` 每次命令前重置 `lastReject*`；新增 `describeErrorCode()` 并在 `UpgradeService` 失败提示中展示精准原因。
    4. `Cpv5Transport.renderLoop()` 在 `UpgradeService.isRunning()` 时暂停 TCP `10006` 视频推流，避免与 FOTA TCP `10003` 争抢 USB 带宽与仪表 CPU。
- **实车 P0 根因 ②：v6.5 Gitee 发版失败（CI `sync-gitee` exit code 124）且车机不显示更新**：
  - **发版失败根因**：`sync-gitee` 虽过滤了 `>1M` 文件，但 `firmware/custom_assets/`、`preview_*.png`、`nomcar_default/`、`mcuapp.bin`、`lib/*.so` 等 `<1M` 二进制合计仍达 **11 MB**，跨境 `timeout 180 git push --force` 超时中断，后续 `gitee_release.py` 未执行，导致 Gitee Release 停留在 `v6.4`。
  - **不显示更新根因**：`UpdateChecker.checkLatest()` 只要 Gitee 返回 HTTP 200（`v6.4`）就直接返回，从不继续查询已有 `v6.5` 的 Cloudflare Worker（`cluster.honlam.top/update/latest`）。
  - **修复**：
    1. `.github/workflows/release.yml` 彻底剔除镜像源码树中的图片/字体/二进制固件与 `.so`（镜像体积 11 MB → ~2.9 MB 纯源码，git pack < 500 KB），`git push` 增加 3 次退避重试并支持 `workflow_dispatch` 触发 `sync-gitee`；`scripts/gitee_release.py` 增加 3 次网络/5xx 重试。
    2. `UpdateChecker.checkLatest()` 同时查询 `Gitee` 与 `Cloudflare Worker`，通过 `pickBestRelease()` 选取版本更高者（同版本优先保留国内直连更快的 Gitee），Gitee 滞后时不再阻断更新提示。
- **审计顺带修复**：
  - `UpdateChecker.parseReleaseJsonPure()` 与 `parseAssetUrls()` 用括号深度扫描 `findMatchingBrace()` 替代 `indexOf('}')`，修复直连 GitHub API 响应中资产对象含嵌套 `"uploader":{...}` 时漏解 `browser_download_url` 的 Bug。
  - `Cpv5Transport.syncAppSourcesIntoScene()` 补齐 `nav != null && nav.length >= 5` 保护，防止仅车道/电子眼/路况激活且 `nav == null` 时空指针异常。
- **测试/构建**：新增 `FirmwareUpdater` 规范文件名 `instrument.zip` + `7121` 触发 4 次 `/sd` 清理重挂续传单测、`UpdateChecker.pickBestRelease` 与嵌套 `uploader:{}` 解析单测；`bash android-app/tests/run_tests.sh` 全绿；`build_apk.sh` 构建 **v6.6 / code 66** APK。

### 2.0m v6.5 歌词漂移根因修复、多行歌词（1/3/5/7/9 行）、原厂巡航/ADAS 指示回归与导航增强（2027-01-01）
- **实车反馈问题根因与修复**：
  1. **歌词严重漂移**：
     - **当前句错位**：`Cpv5Transport.syncAppSourcesIntoScene` 把 `NavNotificationService.lastLyricLines()` 的 5 线窗口 `[prev2, prev, cur, next, next2]` 当成 `[prev, cur, next]` 使用，导致 v5 仪表永远显示上一句为“当前句”（整句滞后）。现新增 `NavNotificationService.lastLyricWindow()`（9 线窗口，索引 4 为当前句）与 `ClusterSceneState.applyLyricWindow()` 严格映射；旧 5 线接口保留兼容。
     - **LRC 时间戳漂移**：`parseLrc` 补全 `[offset:±ms]` 标签、1/2/3 位小数秒、`mm:ss:xx` 冒号分秒、HTML 标签与实体清理、秒数 0..59 校验、最多 240 行；`LyricProviders` 严格匹配（标题变体标记 Live/DJ/Remix/翻唱/伴奏 等与候选不一致直接拒绝、已知时长相差 > 6s 拒绝、双方均有歌手但互不包含拒绝、支持繁体→简体归一化），避免误配错版本/现场版歌词造成整首错位。
     - **遥测重绘回归**：v6.2 将 `onTelemetry` 的 `dirty = true` 误改为仅 `signalRender()`，导致有流时仅每 400ms/无流每 1500ms 重绘一次；现恢复 `dirty = true` 并按 `minInterval`（歌词/UI/遥测 20Hz）重绘，歌词切换与车速遥测不再卡滞。
  2. **歌词行数可设置（1/3/5/7/9 行）**：新增 `ClusterStateStore.lyricLines()`（`v6_lyric_lines`，默认 3，兼容旧 `lyric_five_lines`）；`MediaDrawer.drawLyricStack()` 按当前行 ±N 渲染并可自动缩放字号/间距以适配卡片高度；5 行及以上自动隐藏专辑封面给歌词让位；车机 Tab ①「歌词行数：N 行」循环切换；手机控台新增 1/3/5/7/9 按钮；预览新增 `v6_lyric_5line_nav_demo.png`。
  3. **原厂定速巡航 / ADAS 标志回归**：新增 `DriverAssistState`（纯 Java），按 E260S 原厂反汇编（`0x2018d464`、`0x20199288..0x2019b474`）解析 `pkt10+0x60`（word60）与 `+0x64`（word64）：ACC 状态（5..6）、设定速度（8..15）、跟车间距（16..18）、工作指示（19..21：1 闪烁巡航 / 2 常亮巡航 / 3 灰方向盘 / 4 蓝方向盘 / 5 绿方向盘）、接管提醒（22..23）、限速码（24..28）、记忆领航（29..31）、车道偏离（word64 28..29）、左右车道线类型/颜色等。`CommonWidgetDrawers.telltale()` 在左侧转向箭头之后绘制巡航/领航图标、设定速度 + 跟车条、ADAS 限速牌、车道偏离提示，并在 `LAMP_LAM_OFF` 时显示“车道辅助关”。预览新增 `v6_adas_demo.png`。
  4. **地图/导航信息不显示**：
     - `Cpv5Transport.syncAppSourcesIntoScene` 的 `navActive` 放宽为 turn/road/remain/eta 任一非空或车道/电子眼/路况激活即显示导航卡；此前仅有 ETA/剩余里程的报文会被隐藏。
     - `NavController.acceptSource` 新增 4 秒新鲜度判定：当前源静默 >4s 时其他活跃源可接管（解决高德/原厂地图/双高德切换后 120s 内不刷新）；`clearSource` 在同一源结束时自动回退到另一个仍活跃的源而非直接隐藏卡片。
     - `PsmapAidlBridge` 新增注册原厂 `NavigationInfoCallback`（tx 10/11）：处理 tx 1 导航启停、4 TBT、5 车道码、6 清除车道、13 路况 JSON；绑定后发送 tx 20 `isGuiding` 查询；Widget 回调 3/4 改为健壮字符串解析并接入车道显示，5/6 启停接入导航卡显示/清除，7 解析出口名。
     - `NavController.handleAmapJson` 新增协议号：30424（车道）、30435/30436（TMC 分段路况）、80105（电子眼/区间测速）、30200/30005/30425/30426 忽略或补充解析；引导包 30407 内嵌 `trafficLaneInfos`/`cameraInfo`/`tmcInfoList` 同步解析；`TrafficLights` 按高德 9.5 原始状态码（1=红、4=绿且读秒在 `redLightCountDownSeconds`、-1=黄灯过渡、0=灭）规范化，修正绿灯读秒错值。
     - 导航卡新增：底部车道箭头行（推荐车道高亮）、右上电子眼/区间测速胶囊（区间余程优先取 `cameraDist`，避免 `intervalDistance` 总长导致冻结）、底部 TMC 分段色条。
  5. **刷写错误码 73/1173 诊断增强**：`FirmwareUpdater` 记录最近一次响应原始字（hex）、拒绝 cmd/sub/errorCode，`DeviceException` 消息包含 `cmd=…/sub=…, errorCode=…, raw=…`；`UpgradeService` 失败结果追加拒绝码与排查提示（P 档/手刹/供电；若已运行同版本固件先用 FAT32 U 盘官方回滚包恢复原厂再刷）。已核对仓库 `cluster_ICsystem_v5.zip` 的 `update.bin` 代码段 SHA-256/钩子/mcuapp 与 manifest 完全一致。**待实车抓取具体拒绝码/原始响应后定位下一步**。
- **通用性能/投屏增强**：
  - `StreamingController` 目标帧率上限 30→60；`ClusterStateStore` 新增 `targetFps`（10..60，默认 30）与 `jpegQuality`（60..95，默认 92）；`Cpv5Transport` 渲染循环按目标帧率计算投屏间隔并自适应背压（编码+发送超预算时平滑拉长间隔，恢复时回落）；新增 `JpegBudget`（溢出降 12 档、连续 15 帧安全后 +4 恢复、失败计数）；`/api/state` `liveMetrics` 与手机控台顶部状态新增 fps/JPEG 画质/编码耗时诊断。
- **外重复审后加固**：闪烁巡航灯（workingIndicator=1）的 500ms 相位纳入场景指纹，静止画面也会正常闪烁；`acceptSource` 仅允许同级或更高级源在 4s 沉默后抢占（低优先级仍等 120s 超时），`clearSource` 只回退到 4s 内活跃的源；旧版广播数值 2=绿灯保持兼容，仅含高德 9.5 字段时才按 1红/4绿/-1黄解码；车机「目标帧率」与手机控台统一写入 `v6_target_fps` 并同步 `StreamingController` 采集帧率；停止投屏时清零自适应背压；psmap 信息回调对异常车道长度忽略而非清空、不再向回调 reply 写数组；`FirmwareUpdater` 每次命令前重置拒绝状态，拒绝码作用域准确；`v6_adas_demo.png` 使用完整遥测数据、黑胶唱针落点移入音轨区、5 行歌词标题与歌词间距加大。
- **测试/构建**：新增单测：DriverAssistState 位段解码、9 线歌词窗口映射与指纹、JpegBudget 溢出/恢复、LRC offset/小数/HTML 与严格匹配（含繁简）、Nav 跨源抢占/回退/车道/电子眼/区间测速/TMC/高德 9.5 红绿灯；`bash android-app/tests/run_tests.sh` 全部通过；`RenderPreviewHost` 生成 19 张预览并已同步 `docs/previews/v6/`；`build_apk.sh` 构建 **v6.5 / code 65** APK（675,813 B，v3 签名）。**待实车验证**：歌词多行设置、巡航/ADAS 指示、原厂 psmap Info 回调/车道/路况、高德 9.5 红绿灯、60fps 投屏与刷写拒绝码。

### 2.0l v6.4 自定义域名开通、复古电玩重复线条修复与双端发布说明统一（2026-12-31）
- **Cloudflare 自定义域名**：已在 `honlam.top` 托管账户下将 `cluster.honlam.top` 绑定为 Worker `clusterpad-stats` 的生产自定义域（自动创建代理 DNS 记录与边缘证书），并在 `worker/wrangler.toml` 新增 `[[routes]] pattern = "cluster.honlam.top", custom_domain = true` 固化配置；`AppConfig.UPDATE_WORKER_URL` 指向的 `https://cluster.honlam.top` 现已生效（`/update/latest` 与 `/update/download/*` 均正常返回）。
- **「复古电玩」风格两条绿/青线根因与修复**：`StyleRetroPixel.drawSynthwaveStage` 已绘制完整合成波透视网格，随后复用 `CarStageDrawer.draw(ctx, r)` 时又无条件叠加了道路梯形与两条车道边线；边线颜色取 `roadTint`（ECO/能量回收时为 `pal.regen` 青色、ECO+ 为 `0xFF10B981` 绿），且起点高于风格地平线、消失点不一致，形成穿过太阳的两条突兀绿/青线。修复：`CarStageDrawer` 新增 5 参重载（保留原有 2/4 参默认行为不变），`StyleRetroPixel` 传入 `road=false` 仅叠加车模/阴影/灯光；同步更新 `docs/previews/v6/v6_retro_pixel_{night,day}.png`。
- **发布说明统一**：`scripts/gen_release_notes.py` 前置「请前往 GitHub 手动重新下载安装」醒目提示（针对 v3.8～v6.2 的 Android 9 签名校验误报，说明覆盖安装不丢数据、v6.4 起恢复自动更新），`.github/workflows/release.yml` 改为 `fetch-depth: 0` 并在 `verify-and-build` 生成同一份 `release_notes.md`，通过 `--notes-file` 同时用于 GitHub 与 Gitee，避免 GitHub 自动英文日志缺失提示。

### 2.0k v6.3 实车 P0 彩色纵向 2× 错位、红蓝反序、投屏画中画框外错位与 Gitee 同步优化（2026-12-30）
- **实车验证已确认通过（`clusterpad_diag_20261231_021413.txt`）**：v6.2 瘦身 APK 在实车上完整跑通 **Gitee 自动检查更新 → Gitee 按需下载 `cluster_ICsystem_v5.zip`（10.99MB，SHA-256 校验通过）→ 自动复用本车 `/otadata/49def1b56610b7224544cd183f6e46d5` 建立原厂回滚备份 → SafetyGuard 7 项体检全通过 → 116 刷写成功重启并建立 TCP 10004/10006 CPV5 连接**；高德 AIDL `30407` 实时导航与媒体歌词正常。
- **实车发现与修复 ①：彩色纵向 2× 错位 + 红蓝反序**：
  - **双根因**：① v6.0 引入的 WP7 `libcp_jpeg.so` 默认开启 4:2:2（480 行色度），AMT630HV100 `HW_MFC_JPEGDEC` 解码不报错（`err_frames=0` 未触发回退），但 v5.0 固件 `cp_v5_firmware.c` 固定将 LCD Layer 0 配置为 `CP5_LCD_FMT_YUV420` + `CP5_LCD_YUV420_NV12`（240 行色度纵向 2× 拉伸），导致色度错位到 `2×y` 且标量 DCT 降帧至 ~3fps；② Android `Bitmap.copyPixelsToBuffer(ARGB_8888)` 输出字节序为 `R,G,B,A`，`cp_jpeg_core.c` 误按 `BGRA` 读取导致红蓝互换。
  - **修复**：`Cpv5Transport.java` 将 `KEY_JPEG_NATIVE` 迁移为 `"v6_jpeg_native_exp"` 并默认关闭（升级自动切回系统 `Bitmap.compress` Q92 4:2:0）；`LanLogServer.java` 默认参数同步改为 `false`；`MobileConsoleHtml.java` 标注「实验原生 JPEG」及 YUV420 兼容提示；`cp_jpeg_core.{h,c}` / `cp_jpeg_jni.c` / `NativeJpeg.java` / `test_cp_jpeg.c` 修正为 `cpj_encode_rgba`（`r=p[0], g=p[1], b=p[2]`）并重编双 ABI `libcp_jpeg.so`；`run_tests.sh` 增加 PIL 红/蓝色块通道回归校验。
- **实车发现与修复 ②：自适应画中画投屏不在 `CAR_STAGE` 框内且遮挡导航卡**：
  - **根因**：7 套非极简禅意风格的 `PIP_SAFE` 硬编码区域覆盖了 `NAV_CARD` / `GEAR_STRIP` / `SPEED_CLUSTER`（如 `StyleRetroPixel` `PIP_SAFE={412,112,456,348}` 而 `CAR_STAGE={412,214,456,246}`），且 `pipSafeRect(layout)` 忽略 `layout`，导致投屏漂浮在车模框上方截断导航卡、编辑模式拖动橙框不联动。
  - **修复**：`ClusterStyle` 新增 `carStageOr(layout, fallback)`，7 套风格 `PIP_SAFE` 与 `CAR_STAGE` 精确对齐并绑定实时 `layout`（拖动/缩放橙色车模舞台框实时联动投屏窗口，零遮挡导航卡）；`ClusterRenderEngine` 在 `Minimalist Zen` 右侧投屏时保留左侧 `CAR_STAGE` 可见；`TestPureModules` 增加 7 风格 `pipSafeRect == CAR_STAGE`、零遮挡 `NAV_CARD` 与编辑跟随断言。
- **实车发现与修复 ③：投屏默认走前台高速录屏（跳过无效后台引擎 4.5s 空等）**：
  - 实车日志证实 E260S LingOS 上高德离屏 Surface 4.5s 无帧、`am start --display` 虚拟副屏不支持；`MainActivity` 与 `StreamingController` 的 `ENGINE_AUTO`（`自动优选(前台高速)`）改为默认直走前台 GPU `MediaProjection`（15~20fps，无 Activity 时直走前台兜底），不再白等 4.5s；后台引擎仍保留为手动可选项。
- **实车发现与修复 ④：Android 9 自动更新误报「新 APK 签名不一致」**：
  - **根因**：Android 9 (API 28) AOSP 已知 Bug——`PackageManager.getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)` 仅传 `GET_SIGNING_CERTIFICATES` 时不会调用 `collectCertificates()`，导致 `next.signingInfo == null` 永远校验失败。
  - **修复**：`UpdateChecker.verifyApkSignatureMatches` 改为 `GET_SIGNING_CERTIFICATES | GET_SIGNATURES` 并输出证书哈希诊断日志，临时下载文件改为 `update_download.apk`。
- **CI / Gitee 同步优化**：`.github/workflows/release.yml` 的 `sync-gitee` 镜像过滤由 `>10M` 收紧至 `>1M` 并排除 `docs/previews`/`releases`/`firmware/udisk_packages`，配置 `http.version=HTTP/1.1` 与 180s 超时；`scripts/gitee_release.py` 上传超时升至 180s，避免跨境推送大二进制卡死。

### 2.0j v6.2 APK 极致瘦身 + 固件云端按需下载（2026-12-30）
- **APK 瘦身（40.7MB → 655,333 B ≈ 0.63MB）**：从 `android-app/assets/` 删除 `base_assets_update.bin`(15MB)、`base_full_update.bin`(15MB)、`base_stock_update.bin`(20MB)、`base_v5_update.bin`(20MB) 与已废弃的 `assets/preview/`(1.9MB)；仅保留 `firmware_manifest.properties`、`mcuapp.bin`、`nomcar_default/`(30 层)、`fonts/` 与 `lib/{arm64-v8a,armeabi-v7a}/libcp_jpeg.so`。移除 `FirmwarePacker.packV5FromAssets`、`MainActivity` 首次启动复制底包/内置原厂备份逻辑与 v4 底包切换入口。
- **`CarModelImporter` 去底包化**：新增 `AssetSpec.nomcarDimensions()`（由 30 层 AssetSpec 尺寸表展开为精确文件名→宽高映射，已校验与 `nomcar_default/*.png` 逐张一致）；`importFrom(source, targetDir, log)` 直接按尺寸表校验/规范化，不再读取本地 20MB 底包（保留旧签名重载兼容）；新增纯 Java `checkLayerFast()` 供主机单测。
- **固件云端按需下载 + 本地 `/otadata` 优先复用（`FirmwareRepository.java` 新增）**：
  - **v5.0 刷写**：`TabFlashController.packV5AndVerify()` 先检查 `files/fw_cache/cluster_ICsystem_v5.zip` 是否通过 `SafetyGuard` 体检（结构/三重 CRC/代码段哈希/mcuapp/模式 v5/HWID）；未命中则显示下载进度，按 **Gitee Release → Cloudflare Worker → GitHub + 国内镜像** 顺序下载 `cluster_ICsystem_v5.zip`（约 11MB），强制校验 `SHA256SUMS.txt` 中的完整 SHA-256 后原子落盘，再执行 `SafetyGuard.inspect` 全套硬门禁体检，通过后才允许 P 档确认与刷写。
  - **恢复原厂**：`BackupManager` 新增 `ORIGIN_LOCAL_OTADATA` / `ORIGIN_CLOUD_DOWNLOAD` 来源标识；`ensureStockBackup()` 优先复用已校验备份 → 本地 `/otadata`、`/data/otadata`、`/cache`、`/sdcard` 等原厂 `instrument.zip`/`update.bin`/MD5 命名 OTA 包（含 LocalAdb `cat` 兜底）→ 缓存的 `udisk_rollback_V1.13.zip` → 云端按需下载 `udisk_rollback_V1.13.zip`（同样 SHA-256 + SafetyGuard 校验，解压 `update/instrument.zip` 后建立备份）。恢复原厂确认弹窗会明确提示需要按需下载。
  - **离线兜底**：Tab ③ 新增「📦 手动选择本地升级包 (.zip / .bin) 刷写」（`.bin` 自动与内置 `mcuapp.bin` 配对成 zip 后走 `SafetyGuard.inspect auto`）；`⚙ 高级` 保留「导入原厂备份 (.zip/.bin)…」（支持平铺原厂 zip、嵌套回滚包与 update.bin）并新增「清理固件缓存」。
- **CI / Gitee 附件补齐**：`.github/workflows/release.yml` 在 `dist/` 增加 `cluster_ICsystem_v5.zip` 与 `udisk_rollback_V1.13.zip`，`release-assets` artifact 与 Gitee 上传列表同步包含；`scripts/gitee_release.py` 支持 `EXTRA_FILES` 批量上传固件附件（仍与 APK、`SHA256SUMS.txt` 一起上传）。
- **测试/构建**：`run_tests.sh` 新增「瘦身资产 + CarModelImporter 无底包 AssetSpec 校验」与「按需固件缓存/回滚包解压/SHA-256/Gitee 附件解析」两组单测，全绿；`build_apk.sh` 产出 **v6.2 / code 62** APK（655,333 字节，含双 ABI `libcp_jpeg.so` 与 30 层内置车模）。**待实车验证**：首次联网按需下载 v5/回滚包、`/otadata` 本车原厂包复用与断网手动本地包兜底。

### 2.0i v6.1 视觉精修、驾驶模式修复与国内更新通道（2026-12-30）
- **P0 驾驶模式修复**：`analysis/app.asm` `DriveMode_EV`（`0x2018f854..0x2018fa58`）实证 `pkt10+0x38[31:24]` 为 ASCII 字节 `'N'(0x4E)=标准 / 'E'(0x45)=ECO / 'e'(0x65)=ECO+ / 'S'(0x53)=SPORT`；`VehicleSignals.parse` 改为 ASCII 映射并兼容旧数字 0..3，`driveModeLabel()` 输出 `STD/ECO/ECO+/SPORT`，新增 `driveModeColor(pal)`（STD 冰蓝、ECO 翠绿、ECO+ 深翡翠 `#10B981`、SPORT 琥珀/熔岩橙），全部 8 套风格徽章/氛围光/功率条统一接入；`docs/e260s_signal_map.md` 同步真实定义；新增 `'N'/'E'/'e'/'S'` 回归单测。
- **P0 视觉 QA 精修（V1–V7）**：
  - V1 `CommonWidgetDrawers.glassBounds`：修复 `setAlpha(...,255)` 误用导致的「卡片顶部半截纯白横杠 + 卡片底色死黑」，全部改为 `withAlpha` 乘算；顶部高光改为 3-stop 对称渐隐（`ShaderCache.linear3`）；合并挡位/红绿灯胶囊仅绘制一次玻璃底板。
  - V2 顶栏：`TELLTALE_BAR (28,8,976,36)`、`STATUS_BAR (1012,8,196,36)`（右边界 1208），为固定 `x=1246` 右转向箭头留出 38px 安全区；熄灭态转向箭头底色提高至 `0x38FFFFFF`（日间 `0x320F172A`）。
  - V3 Minimalist Zen：限速圆直径 64px 居上，下方独立横排 `[红点] 红灯 23s` 不再压字；左侧挡位改为宽松 2×2 网格 + 底部模式胶囊。
  - V4 Aero HUD：`PWR`/`SPD` 标签固定 y=62，刻度带 80..436，彻底消除顶部文字重叠。
  - V5 Cyber Track：车速倾斜收敛为 -6°；挡位+模式与红绿灯+限速合并为一条居中战术胶囊（移除多余 `GEAR` 占位）；右下导航/歌词高度调整为 74/78（歌词两行不早截断）。
  - V6 Retro Pixel：`P R N D` 方框间距增至 8px。
  - V7 壁纸：夜间默认压暗 `wp_dim_night` 45→32、日间 `wp_dim_day` 25→20；`RenderPreviewHost` 壁纸示例改为程序生成的彩色日落/极光/山脉/湖面测试图，直观验证 5 层光学合成。
- **体验补齐**：新增 `BootAndWakeReceiver`（静态注册 `BOOT_COMPLETED/QUICKBOOT_POWERON/MY_PACKAGE_REPLACED/USER_UNLOCKED`），`ClusterBridgeService` 动态注册 `ACTION_SCREEN_ON / ACTION_USER_PRESENT / CONNECTIVITY_CHANGE`：开机/唤醒/联网后自动拉起服务、`Cpv5Transport.forceRefresh()` 刷新首帧、重检高德/psmap AIDL 绑定并触发统计重试；导航待机时 `navCard` 仅在存在道路/限速时显示柔和「巡航中 · …」胶囊，否则保持透明（`Cpv5Transport` 无导航时清空陈旧引导字段）；充电判定改为 `chrgFlag==3` 或（`LAMP_CHRG_STATUS` 且（`LAMP_CHRG_LINE` 或功率 `< -0.5kW`）），消除驻车误报。
- **Gitee 国内更新通道**：`AppConfig.DEFAULT_GITEE_REPO="honlam6/clusterpad"` 与 `giteeRepo(ctx)`；`UpdateChecker.checkLatest()` 升级为 **Gitee Releases API → Cloudflare Worker → GitHub API+国内镜像** 三级链，新增纯 Java 正则解析 `parseReleaseJsonPure`（Gitee/Worker/GitHub 通用，含 JSON 转义还原，可主机单测），下载仍强制校验 `SHA256SUMS.txt` 与签名；`.github/workflows/release.yml` 新增 `sync-gitee` job（仅在 `refs/tags/v*` 且配置 `secrets.GITEE_TOKEN` 时执行：分类中文 Release Notes → 强制推送 main 与 tag 到 Gitee → 创建 Gitee Release 并上传 `ClusterPad_<tag>_release.apk` 与 `SHA256SUMS.txt`），配套脚本 `scripts/gen_release_notes.py`、`scripts/gitee_release.py`。
- **构建/验证**：`bash android-app/tests/run_tests.sh` 全绿（含 DriveMode ASCII、充电防误报、Gitee/Worker Release JSON 解析、8 风格渲染与布局零重叠）；`docs/previews/v6/*.png` 17 张已重新生成；`cd android-app && bash build_apk.sh` 成功产出 **v6.1 / code 61** APK。**未完成**：v6.1（及 v6.0）尚未装车实测（车辆离线），Gitee 同步需在 GitHub 仓库配置 `secrets.GITEE_TOKEN` 并推送 `v6.1` tag 后自动执行。

### 2.0h v6.0 全方位重构（2026-12-30）
- **WP1 状态中心/壁纸/统计**：新增 `ClusterStateStore`（单一状态源 + 监听器）、`WallpaperManager`（统一保存/清除/一键恢复默认 + 光学参数，严格日夜槽位隔离 `common.png` 共用，不再回退旧版 `custom_wallpapers/Bg_*.png`，不再误标 dirty / 旧热推）；`CarModelAssetLoader` 重写为 `ClusterImage` 句柄；`UsageStats` 仅在 HTTP 2xx 后写 `KEY_LAST_DAY`，失败按 30s→2m→10m→30m 退避，主备多地址，新增 `s/fw/cast` 维度；`AppConfig.USAGE_STATS_URLS`；`ClusterBridgeService` v5/legacy 分流 watchdog（含行程 5 分钟驻车自动归档、统计重试）；`worker/schema.sql` 增加 `installs.style/fw` 与 `daily_pings`，`worker/src/index.js` 增强 `/ping` `/stats` `/health`。
- **WP2 单源渲染与性能**：`ClusterRenderEngine` 重写为纯 Java 编排器（5 层壁纸光学管线缓存背景 + `ClusterStyle` 装饰/控件分发 + 自适应/自由/全屏 PiP + 安全横幅自动避让车速 + 编辑浮层）；新增 `ClusterCanvas/ClusterPaint/ClusterShader/ClusterPath/ClusterImage/ClusterBackend/ShaderCache/RenderCtx/ClusterTypography/ClusterStyle/ClusterStyleRegistry/CommonWidgetDrawers/CarStageDrawer/MediaDrawer/DialDrawer` 与 `AndroidClusterCanvas/AndroidClusterBackend/AndroidFonts`（JVM AWT 后端在 tests/，预览图与真机 100% 同源）；`Cpv5Transport` 改为锁保护双缓冲快照 + 事件驱动 wait/notify + `SceneFingerprint` 静态跳过 + 1s 缓存保活、JPEG Q92（超限回退 Q86→Q78，投屏帧 90→86→82→78）、`ConnState` 枚举；`StreamingController` 去掉 7000 万次/秒逐像素循环（`copyPixelsFromBuffer` + `Canvas.drawBitmap` 单次裁剪缩放）、裁剪采集上限提升至 1920×1080、停止投屏释放大位图、新增 `pipStyle`（0 自适应/1 自由/2 全屏）；`RegionOverlayService` 全屏物理坐标（rawX/rawY + 0,0 定位 + 边框内缩 + 物理坐标/映射尺寸标签 + 锁当前仪表窗比例 + 保存时强制 `SCALE_CONTAIN` 不再二次裁剪）；`NavController` 增加环岛图标映射。
- **WP3 8 套风格**：精修 Horizon Pro / Taycan Chrono / Aurora Wing（羽翼严格 y=54..148 不重叠）/ Vinyl Stage（真双栏 + 18°/s 旋转黑胶 + 唱臂落针/抬起），新增 Cyber Track（顶部 40 段梯形光带 + 斜体车速 + 2×2 胎压温度热力方阵）、Minimalist Zen（右侧 62% 大领航/投屏舞台）、Aero HUD（左右垂直标尺 + 战术网格 + SPORT 琥珀色）、Retro Pixel（矢量 7 段数码管 + 20 段 LED + 合成波网格）；`ClusterLayoutConfig` 8 套默认布局 + 全历史别名（starlight/dual_arc/aero_dual_arc 等）；`RenderPreviewHost` 重写为调用真实引擎输出 16 张昼/夜预览 + 布局零重叠校验；`android-app/assets/fonts/ClusterPadDigits.ttf`（Barlow Semi Condensed 子集 15KB，OFL）。
- **WP4 车机 UI**：新增 `UiTokens/UiComponents/TabLiveController/TabVisualController/TabFlashController/TabConsoleController`，`MainActivity` 瘦身为壳容器；删除死控件（歌词位置/原生第5块/底部日期/画中画宽高XY/图标列等），重连歌词字号+专辑封面+实时行程归档+统计测试+壁纸光学微调；`ClusterPreviewView` 延迟加载旧版位图并用 `drawDisplay()` 线程安全绘制；`ClusterFlash` 保留全部 SafetyGuard 门禁与免责弹窗。
- **WP5 手机控台**：`LanLogServer` 固定 4 线程池；`buildStateJson` 补齐 `v5Online/v5Fps/v5Preset/v5DisplayOn/v5Styles/v5Layout/wpSettings/stats` 等全部 v5 字段；新增 `reset_wp_all/reset_car_default/cycle_subpage/display_toggle/stats_test/set_jpeg_chroma/set_jpeg_native` 等动作；壁纸上传改走 `WallpaperManager`；新增 `MobileConsoleHtml` 毛玻璃 SPA（底部固定导航、8 风格网格、实时预览、带安全区辅助线裁切、压暗/虚化/卡片浓度滑块、诊断/OTA/日志）。
- **WP6 测试**：`run_tests.sh` 扩展为：WP7 原生 JPEG 主机测试（4:2:2/4:4:4 可被 PIL/ffmpeg 解码）+ 纯 Java 测试（8 布局零重叠/别名/字体最小值/壁纸亮度与模糊/指纹）+ 8 风格 AWT 渲染冒烟 + 安全/协议/壁纸槽位/统计 URL 与退避/8 转向码测试 + `node --check worker`。
- **WP7 原生 JPEG**：`android-app/native/cp_jpeg_core.c`（freestanding，无 libc/libm 依赖）+ `cp_jpeg_jni.c` + `include/jni_md.h` + `cp_aeabi.c`（armv7 除法助手）；`scripts/build_native_jpeg.sh`（NDK 优先，缺失时用 clang 交叉编译 + Android build-tools lld 链接，两 ABI 均 0 未定义符号）；`build_apk.sh` 自动打包 `lib/`；`Cpv5Transport` 原生编码失败或仪表 `err_frames` 增长时自动禁用并回退 `Bitmap.compress`。
- **构建/验证**：`bash android-app/tests/run_tests.sh` 全部通过；`cd android-app && bash build_apk.sh` 成功产出 v6.0 / code 60 APK（含 `lib/arm64-v8a/libcp_jpeg.so`、`lib/armeabi-v7a/libcp_jpeg.so`）。**未完成**：v6.0 尚未安装到实车（构建时车辆已离线），WP7 4:2:2/4:4:4 在 AMT630HV100 MFC 硬解兼容性、实车回归清单（第 9 节）待下次上车验证；`worker/schema.sql` 的 ALTER 迁移与 `npx wrangler deploy` 需维护者执行一次。

### 2.0g v5.0 宿主端全帧渲染 + 硬件 JPEG 解码架构（2026-12-29，实车验证通过并合入 `main`）
- **实车联调根因修复与全面精修**：
  1. **原厂与 v5 每 1.1 秒来回闪烁根因**：FreeRTOS-Plus-TCP `FreeRTOS_recv` 正常超时返回 `0`（非 `-11`），已改为 `if (r == 0 || r == CP5_FRT_EAGAIN) continue; if (r < 0) break;`，并默认 `display_allowed=1` 首帧直进 v5；移除方向盘三击切原厂逻辑（仅保留翻页切副卡）。
  2. **`mfc_jpegdec` 40B 结构体偏移 & LCD Layer 1 开关**：经 `analysis/app.asm` 核验修正 `width@+0x20, height@+0x22`；显示视频时关闭原厂 Layer 1 并同步双层，还原原厂先开 Layer 1 再关 Layer 0；移除会被原厂清零的 `REG_ANIM_DONE` 门禁。
  3. **默认内置黄色悦也 Plus 30 层车模 + 车灯精准对齐**：`CarModelAssetLoader` 在无用户导入车模时自动回退加载 APK 内置 `assets/nomcar_default/` 黄色车模（首次下载打开即见完整车模，不再显示占位方框）；`ClusterRenderEngine.drawCarStage` 修正远光 `dy=-60`（消除车头暗缝）、左右刹车灯 `(13,63)/(79,63)` 居中对准圆形尾灯，示宽灯改用左右圆形尾灯柔光（不再用横向红条横穿备胎）。
  4. **v5.0 原生高清投屏与零争用高帧率管线**：`StreamingController` 在 v5 模式改为 `MediaProjection` 原生 `1280×720` 采集 + 32-bit `ARGB_8888` 零降采样直出（`2..30fps` 全链路对齐）；`Cpv5Transport` 渲染线程提至 `NORM_PRIORITY+1`、采用双缓冲 `pipBackBitmap/pipFrontBitmap` 锁外拷贝 + 锁内 O(1) 引用交换消除 `synchronized(scene)` 锁竞争、改为单次 `Q=86` JPEG 编码（仅 `>245KB` 才兜底降质量，彻底杜绝复杂地图二次重编掉帧变糊）、左侧预览升至 ~15fps、按需同步 `lastJpeg` 供手机控台 4fps 实时预览；`ClusterRenderEngine` 双线性滤波 + 等比 `cover`/`contain` 适配全屏背景与画中画窗口。
  5. **手机网页控台 & 车机 App 全面去冗余**：`LanLogServer` 升级为 v5.0 极简控台（顶部 4fps 非重叠预加载 `/api/v5/preview.jpg` 实时预览、4 套旗舰风格、日夜同步 `Cpv5Transport`、原厂/v5 切换、高清投屏、免重刷壁纸与车模热换），彻底移除旧版 v3/v4 死按钮与误导性刷写提示；同步更新 `README.md` 黄色车模实机预览图。
- **立项背景**：v4.x 依赖盲猜 AWTK 控件像素坐标、受限于 ROMA 静态资源且无法离线 1:1 视觉验收。v5.0 改为 **Android 宿主端 `Canvas` 全帧渲染 `1280×480` + 仪表端仅做 AMT630HV100 硬件 MFC JPEG 解码与 204B 车况透传**，所有视觉与逻辑集中在 App 端，换主题/换车模/换壁纸/调布局均毫秒级实时生效，无需再重刷仪表固件。
- **E260S (`HV10260P`) 硬件符号核验（`analysis/verify_e260s_v5_symbols.py` + `firmware/e260s_v5_syms.h`）**：
  - 全部 35 个函数、2 个 Hook、9 个全局地址均直接对照 `analysis/app.asm` / `analysis/app_cluster.bin` 核验（0 缺失、0 歧义）。
  - 关键硬件地址：`FN_MFC_JPEGDEC = 0x200C627C`、`FN_MFC_INIT = 0x200C647C`（fmt `110`=JPEG）、`FN_MFC_UNINIT = 0x200C6584`、`FN_DCACHE_CLEAN = 0x20083A0C`、`FN_LCD_* = 0x200633BC..0x20063A20`、`FN_VBUF_* = 0x200716CC..0x2007180C`（较 F410S 整体偏移 `-0x14C`，表地址 `0x2207E874`）。
  - 关键遥测地址：`VEH_PKT10_ADDR = 0x2207DF78`（112 B）、`VEH_PKT11_ADDR = 0x2207E4AC`（56 B）、`REG_ANIM_DONE = 0x22080108`、`OEM_UPG_STATE_ADDR = 0x220800F3`。完整信号与指示灯位图见 `docs/e260s_signal_map.md`。
- **v5.0 固件安全机制（`firmware/cp_v5_firmware.c` + `firmware/build_v5.py`）**：
  - 仅 2 个最小化 Hook（线程启动 + 方向盘按键）；不修改 ROMA/AWTK；通过 `repack.Firmware.rebuild()` 重算并断言全部 3 份 UPDF CRC；`v5_code_sha256` 严格对齐 `SafetyGuard.java` 的 `fw[0x40:roma_off]` 区间。
  - **故障自恢复**：超过 3 秒未收到新帧、TCP 断连、FOTA 升级标志置位或 App/手机控台一键切换原厂，自动关闭视频覆盖层瞬间还原原厂 AWTK 仪表。
- **Android 渲染、协议与交互层**：
  - `Cpv5Protocol.java`、`VehicleSignals.java`、`TripComputer.java`、`CarModelAssetLoader.java`、`Cpv5Transport.java`（兼容检测旧 v4.x 固件并提示升级）。
  - `ClusterWidgetId.java`、`WidgetRect.java`、`ClusterLayoutConfig.java`、`ClusterPalette.java`、`ClusterSceneState.java`、`ClusterRenderEngine.java`：4 套无边框旗舰风格 + 昼/夜双主题 + 11 个可调控件独立位置/缩放/透明度/显隐（全屏背景层固定铺满）；附离线 `1280×480` PNG 预览生成器 `RenderPreviewHost.java`（预览图在 `docs/previews/v5/`）。
  - `ClusterPreviewView.java` 支持 1:1 实时帧预览与触控拖拽/缩放；`LanLogServer.java` 新增 `/api/v5/preview.jpg`、`/api/v5/layout`、`/api/v5/preset`，并在上传壁纸/车模/图标/套装后自动 `Cpv5Transport.get().invalidateAssets()` 热生效。
  - `FirmwarePacker.packV5FromAssets` + `SafetyGuard` v5 校验分支 + `MainActivity` Tab ③ `🚀 打包并体检 v5.0 硬解引擎固件`（保留全部硬门禁与免责弹窗）。
- **验证状态**：
  - C ASan/UBSan 6/6 PASS；C TSan 6/6 PASS；`/usr/bin/python3 analysis/verify_stub.py --v5` → `v5 code bytes: 3724, suspect branches: 0`；
  - `bash android-app/tests/run_tests.sh` 全部通过（纯模块 + 安全与协议 JVM 测试）；
  - `cd android-app && bash build_apk.sh` 构建通过并完成 APK v3 签名。
- **实车验证记录（v5.0 已实车验证并发布，以下为回归关注项）**：
  1. 驻车挂 P 档安装 `ClusterPad.apk` (v5.0)，在 Tab ③ 打包体检 `cluster_ICsystem_v5.zip` 并刷入；确认启动后原厂仪表正常，车机连接 TCP `10004` / `10006` 后无闪屏切换至 v5.0 画面；
  2. 核对 4 套风格昼夜切换、11 个控件拖拽、手机控台实时换车模/壁纸；
  3. 拔线/杀 App 后 3 秒自动恢复原厂仪表、高德/psmap 导航与歌词联动、故障灯/车门/胎压核对。

### 2.0i 仓库更名、许可协议同步与文档一致性修正（2026-12-29）
- 仓库由 `honlam6/e260s-clusterpad` 更名为 `honlam6/clusterpad`；同步更新本地 remote、`README.md`、`HANDOVER.md`、`AppConfig.DEFAULT_GITHUB_REPO`、`worker/wrangler.toml` / `worker/src/index.js` 及对应单测。
- `LICENSE` 由 GPLv3 正文替换为 **PolyForm Noncommercial License 1.0.0** 官方全文（含 `Required Notice` 与中文说明），与 README/CONTRIBUTING/AppConfig 声明一致。
- 修正文档矛盾：README 架构图/仓库目录/构建步骤更新为 v5.0 2-Hook + TCP 10006 JPEG 流；HANDOVER 遥测帧长 `176 B` → `204 B`；移除已删除的“方向盘三击切原厂”描述；统一“实车验证记录”表述；`ANALYSIS.md` 路径修正为 `firmware/ANALYSIS.md`；`11 个可调控件 + 全屏背景层` 表述统一。
- 更新 GitHub 仓库描述/topics 与 v5.0 Release 说明。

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

### 2.0c v4.1 导航识别修复（2026-12-28）
- **根因（结合 `car_dump/logcat.txt` 与小菱助手 v0.85 APK/固件逆向）**：
  1. LingOS 将 `AUTONAVI_STANDARD_BROADCAST_SEND` 设为受保护广播，`com.autonavi.amapauto`（uid=10042）发送时被 `ActivityManager` 拒绝：`Permission Denial: not allowed to send broadcast AUTONAVI_STANDARD_BROADCAST_SEND`（logcat 第 235287 行起大量出现）。v3.2 曾用 `AmapJsonAidlBridge` 直连 `JsonProtocolService` 绕过，但 **v3.7（ad09994）误删该文件**，`NavController.handleAmapJson` 变成死代码，导致高德车机版导航完全收不到。
  2. 无障碍读屏是另一条兜底，但实车显示 `已授权·待连接`（`isAccessibilityGranted=true` 而 `isServiceConnected=false`），且旧解析器无法处理车机 App 常见的碎片节点（`100` + `米`、`988米` + `·4分钟`、`18:29` + `到`），也不过滤搜索/规划页。
  3. 小菱助手 v0.85 的导航**不在固件里**：其 App 解析导航后经 TCP 10004 `type=0x20 subtype=2` 发给固件，固件只做 AWTK 控件渲染（`NavPage`/102 个箭头/车道/限速牌等）。其 AIDL 接口为 `com.desaysv.navigation.NavigationAidlService`（星光车型），与 E260S 的 `com.sgmw.navigation.NavigationAidlService` 不同，不可直接照搬其固件/接口。
- **修复**：
  - 恢复并改进 `AmapJsonAidlBridge.java`：`bindService(..., 0)`（**不 BIND_AUTO_CREATE，绝不自动拉起高德**，仅在用户打开高德导航时自动连上）；支持 tx 2/3 注册回调（带/不带 author）、tx 1 每 5s 拉取 30402/30400/80001 快照、回调支持 strictModePolicy 前缀与多字符串 JSON 提取；`ClusterBridgeService` onCreate/onDestroy/watchdog 接入，`NavController.diagnostics` 显示状态。
  - `NavController.handleAccessibility` 重构为纯 Java 可测的 `parseAccessibilityTexts` + `mergeAccessibilityFragments`：碎片合并、按距离就近判定转向图标（`200米右转` / `右转 200米`）、过滤搜索/规划页（开始导航/路线规划/附近/搜索结果/加油站/停车场等）、道路词扩展（道路/立交/高架/匝道/国道/省道/快速路）、ETA 支持 `18:29`+`到` 拆分节点。
  - `NavController.handleAmapJson`：支持 `data` 为 JSON 字符串、允许 `protocolId=80001`。
  - `PermissionAutoGrant.tryRebindAccessibility`：已授权但未连接时由 watchdog 每 60s 通过 Secure 设置重绑一次；修复 `MainActivity.refreshPermBanner` 把状态误判为永远未就绪（原比较 `"已授权"/"已开启"`，实际标签为 `"已连接"`）。
  - `PsmapAidlBridge` 记录 binder `interfaceDescriptor` 到诊断行，便于实车确认 `com.sgmw.navigation.NavigationService` 是否匹配。
- **验证状态**：`bash android-app/tests/run_tests.sh` 全部通过（新增 `NavController a11y fragment merge, planning-page filter & distance-adjacent icon` 用例）；`cd android-app && bash build_apk.sh` 构建通过（v4.1 / code 42）。**待实车验证**：在「⚙ 高级 → 导航诊断」查看 `高德 AIDL` / `psmap AIDL` / `无障碍` 三行状态；若用内置 psmap 导航仍不通，需从车机拉取完整 `SGMWPersonalizedMap.apk`（含全部 classesN.dex，当前 `apks/psmap/classes.dex` 缺少 `com.sgmw.navigation.*`）核对 AIDL 事务码。
- **匿名使用统计（v4.2/v4.3，内置默认开启，App 设置不显示）**：`UsageStats.java` 首次运行生成随机安装 UUID（不关联设备标识），每个自然日最多上报一次，仅发送 `id`（随机 UUID）+ `v`（版本名）+ `c`（versionCode）；不含 VIN/序列号/MAC/车型/位置/账号/日志。已内置指向 `https://clusterpad-stats.honlam627.workers.dev/ping`，`ClusterBridgeService.onCreate` 自动调用。
- **Cloudflare Worker + D1（2026-12-28 已部署）**：源码在 `worker/`（`wrangler.toml` + `src/index.js` + `schema.sql`）。Worker：`clusterpad-stats.honlam627.workers.dev`；D1：`clusterpad-stats`（id `58a4dfe8-145e-4eea-ad91-dcfe1321ce29`，表 `installs(id, version, version_code, first_seen, last_seen, pings)`）；Secret `GITHUB_TOKEN` 已配置（仓库当前为 Private，供更新代理读取 Release）。接口：`/ping`、`/stats`（JSON 或浏览器 HTML：累计/24h 活跃/7天/30天/新增 + 版本分布）、`/update/latest`（返回改写为 Worker 代理地址的 GitHub Release JSON）、`/update/download/<asset>`（流式代理 Release 资产）。App 端 `AppConfig.UPDATE_WORKER_URL` 指向该 Worker，`UpdateChecker.checkLatest` 优先请求 Worker `/update/latest`，失败回退 GitHub API + 镜像；非 GitHub URL 不再套镜像前缀。
- **本车原厂 OTA 位置（2026-12-28 实测）**：车机 `/otadata/49def1b56610b7224544cd183f6e46d5`（无扩展名，文件名即自身 MD5，10,831,720 B）缓存着完整仪表升级包：`mcuapp.bin` 191,664 B（MD5 `071a30d8fc227cf2ddf1c68b51b0eb32`）+ `update.bin` 20,551,616 B（MD5 `19c006c994e4b175503405a39af3a814`，SHA-256 `deb38ec87fe1a9e0a3be4ba0e217529600eb8fb47369d1b612254e065c02f9ca`），**与内置 `android-app/assets/base_stock_update.bin` / `mcuapp.bin` 逐字节一致**，确认内置原厂镜像就是本车 OTA 原包。`OtaExtractor` 已新增 `/otadata`、`/data/otadata` 扫描与无扩展名 32 位 MD5 文件名识别（并对 MD5 命名文件做 zip 内容校验），其它 SGMW 车型预计同样适用。

### 2.0d v4.4 实车联调导航修复（2026-12-28）
- **实车只读拉取并反编译车机地图 APK**：
  - `com.autonavi.amapauto`（高德车机版，117MB）：`JsonProtocolService` 的 `IJsonProtocolInterface` 实际为 tx1 `request(author,json)`、tx2 `registerReceive(author,cb)`、tx3 `unregisterCallback(author,cb)`；回调 `IJsonProtocolReceiveInterface` 为 tx1 `g(String)` 异步推送 / tx2 `i(String)` 同步返回。**导航主协议为 `protocolId=30407`（GuideInfoModel）**，data 字段含 `segRemainDis/routeRemainDis/routeRemainTime/nextRoadName/curRoadName/icon/newIcon/limitedSpeed/curSpeed/etaText` 等（与 `NavController.handleAmapJson` 字段名一致），外层 `data` key 为 `"data"`。
  - **实车发现：向 `JsonProtocolService` 主动发 tx1 请求会导致高德原生引擎调用 `JNIContext.x()/y()` 以 `androidauto://launch_do_nothing?sourceApplication=AutoStandradProtocal` 自动拉起 `MainMapActivity`**（logcat 实测每 10s 一次）。v4.4 已彻底删除自动 tx1 快照请求，只做 tx2 回调注册 + 被动等待推送，`tick()` 仅重试 flags=0 被动绑定。
  - `com.sgmw.psmap`（SGMWPersonalizedMap，192MB，全 7 个 dex）：`NavigationService` 事务码确认 `registerNaviWidgetCallback=28 / unregister=29 / retryRequestNaviWidgetData=30`（与 `PsmapAidlBridge` 一致）；`NaviWidgetInfoCallback` 码：1 下一路图片、2 `onWidgetUpdateTbtInfo(String)`、3 `onWidgetUpdateLaneInfo(String)`、4 隐藏车道、5 开始导航、6 结束导航、7 出口方向 Bundle、8 isBaojun、9 近路图片、10 `onWidgetUpdateTbtNearInfo(String)`。TBT JSON 为 `{"distanceNextRoad":int,"nextRouteName":"...","remainDist":int,"remainTime":int}`（`BaseCommonUtils.updateNaviWidgetNaviInfo`），车道 JSON 为 `LaneModelWrapper`（`amapFrontLane/amapBackLane/frontLaneType/backLaneType/trafficLaneSize` 等）。v4.4 在 `PsmapAidlBridge` 中显式忽略图片/Bundle 回调，新增车道/近路字符串日志。
  - 高德车机版广播 `AUTONAVI_STANDARD_BROADCAST_SEND` 被 ROM 拦截（`Permission Denial uid=10042`）；小菱助手在其星光车型用的是 `com.desaysv.navigation.NavigationAidlService`（不同供应商接口），E260S 对应的是 `com.sgmw.navigation.NavigationAidlService`，已确认两者 AIDL 回调注册成功。
- **修复**：`NavController.handleAmapJson` 允许协议号扩展为 `30400..30440`（含 30407）；`PsmapAidlBridge` 回调码分流；`ClusterBridgeService` 移除无障碍自动重绑（避免反复写 Secure 设置）；版本升至 **v4.4 / versionCode 45**。

### 2.0e v4.5 导航/歌词排版与可读性优化（2026-12-28 实车联调）
- **导航识别实车验证成功**：高德车机版 AIDL 推送 30407 已解析并显示导航卡（`高德AIDL icon=NavTurn_Right turn=25米 road=里大线 remain=剩947米·4分`，随后 98米/41米/0米 连续更新）；内置 psmap AIDL 回调注册成功；`TripHistoryStore` 收到 sub 28 遥测（实车状态：`0.0km · 净0.20kWh · 回收0.00 · 0.0/百km · 417V 1A · SOC 46%`）；`subpagePos=4/5 (行程/实时电耗)`、`nativeSubpages=true`；歌词子页/浮层歌词可用（当前歌 `爱慢慢慢慢来 lines=35`）。
- **去掉右上角“时速”胶囊**：`DynInfo.updateSpeed` 不再在无限速时显示 `xx km/h`，仅显示 `限速 N`；超速时变红（仍保留红绿灯读秒显示）。
- **导航卡改为单层圆角玻璃卡**：隐藏旧 `custom_nav_bg` PNG 图层（原 PNG 叠在方框里造成“方框套胶囊”且与背景割裂），改由 `custom_nav_card` view 自身绘制 `bg_color + border_color + round_radius=22`（夜 `#0D182E/#2A3E57`，昼 `#F5FAFF/#B8C8DC`）；`ThemeState.apply` 与 `NavController.pushNavCard` 同步发送。
- **字体放大与配色提亮**：夜景导航/歌词颜色提亮（road `#FFFFFF`、remain `#E2EEFF`、eta `#D0E0F5`、lyricOth `#D6E4F5`），日景加深（lyricOth `#2E4058` 等）；`rawNavFont` 默认 30、`rawLyricFont` 默认 36；`navRoadFont` 系数 0.80、`navSmallFont` 0.66、`lyricSideFont` 0.68、`lyricFarFont` 0.52；`歌词剧场` 预设导航卡几何扩为 `380,84,500×64`（`turn 68,4,120×40` / `road 194,4,290×40` / `remain 68,40,250×22` / `eta 322,40,172×22`，恢复显示 ETA），歌词盒下移到 y=150 避免重叠；`applyLayoutPreset` 预设字号同步提高。
- **一次性迁移** `UiStyle.migrateDefaultsIfNeeded`：旧 `nav_font_size<30` 升 30、`lyric_font_size<36` 升 36；旧 `geo_9`（416×48 导航卡）保留 x/y 扩为 500×64。
- **高德数据增强**：`nextRoadName` 为“无名道路/无名路”时回退 `curRoadName`/`exitNameInfo`；新增协议 `80189`（红绿灯倒计时 `dir/trafficLightStatus/redLightCountDownSeconds/greenLightLastSecond`）解析并显示到 `DynInfo`。
- **验证**：`run_tests.sh` 全部通过；APK v4.5 / code 46 构建并安装实车联调。

### 2.0f v4.6 / 固件 v4.1 统一导航卡 + 左翼大字粗体 + 峰值功率修正（2026-12-28）
- **统一导航卡（告别多胶囊）**：`custom_nav_card` 扩大为 `620×108`（现代极简/歌词剧场）或 `520×104`（全能融合），单层圆角玻璃（view 自身 bg+border+round_radius=22，隐藏旧 `custom_nav_bg` PNG 与右上 `custom_pill_bg`）；卡片内部三行：
  - 行 1：转向图标 64×64 + 转向距离（30~36px）+ 路名（24~25px）+ **限速牌**（`custom_dyn_7` 新资源 `NavLimitSign.png` 56×56 + `custom_dyn_2` 居中数字 `Montserrat_Semi_Bold` 22px；超速数字变红）；
  - 行 2：剩余里程/时长 + ETA；
  - 行 3：红绿灯倒计时（`custom_dyn_1`，支持高德协议 `80189` 解析 `dir/trafficLightStatus/redLightCountDownSeconds/greenLightLastSecond`，红灯红/绿灯绿/其他蓝）。
- **左翼原生子页重排（固件 v4.1，CP_FW_VER `0x43500401`）**：`sp_lyric` 封面 72×72、歌名 24px、当前歌词 29px、上下句 19px、进度条 6px、时间 15px；新增 `sp_lyric_cur_b` / `sp_song_title_b` 偏移 +1,+1 伪粗体层（`cp_mirror_lyric_widget` 同步镜像）；`sp_trip` 标题 20px、平均电耗 40px、各数值 20~21px 且改用 `Montserrat_Semi_Bold`；`sp_chrg` 20/19px；夜景 `fg=#FFFFFF/mut=#C8DAF0/acc=#7FE0FF/reg=#6BFFB8`，日景 `#000000/#2E4058/#0066CC/#008A52`。ROMA 新增 `NavLimitSign.png`；`driving_page.bin` 294→364 控件（+70）。
- **主歌词伪粗体（App 侧）**：启用固件已有 `custom_lyric_2b`（ID 23）作为 `custom_lyric_2` 的 +1,+1 副本，`NavNotificationService` 同步发送文本/颜色（`showLyrics/runMarquee/sendTestLyric/onThemeChanged`），`UiStyle.lyricStyleFrames` 发送其几何/字号/颜色。
- **峰值功率修正**：实车 MCU `+0x20` 低 15 位 `pwr_raw`（0.1 kW）直接作为功率幅值，电流仅用于判定放电/回收方向（`pwr_raw*100 W`；`pwr_raw=0` 时回退 `V*I`），避免电流量纲/偏移导致峰值功率异常；sub 28 帧扩展为 40B payload（追加 `peak_pwr_w`、`raw_pwr`、`raw_curr`），App `TripSnapshot`/`/api/state` 增加 `tripPeakKw/tripRawPwr/tripRawCurr` 便于实车核对。C 主机测试模拟值同步改为 `pwr_raw=175/105`，12/12 通过。
- **构建/验证**：`build_dynamic.py --mode=all` 通过（`update_final.bin` 15,554,624 B，`update_recovery.bin` 15,554,624 B，`update_assets.bin` 15,386,304 B）；`verify_stub.py` full suspect=0 / recovery 通过；`run_tests.sh` 全通过；APK v4.6/code 47 构建并安装，待用户在 App「③ 刷写仪表」刷入固件 v4.1。

### 2.0g 固件 v4.1 刷写失败排查与 FOTA 静默模式（2026-12-29）
- **现象**：在运行 v4.0 固件的仪表上通过 App「③ 刷写仪表」刷入 v4.1 时，`116/1` 发出约 28s 后仪表断链重启并回到 v4.0，仪表未出现升级界面，App 侧也收不到 116 成功/失败回执（等待至超时）。此前从 v3.9 刷入 v4.0 成功（70s 后返回 116 成功帧）。
- **排查结论**：
  - 升级包本身合法：UPDF 三重 CRC（hdr/roma/bani）、头魔数 `HV10260P`、APP/BANI/ROMA 段表与 ROMA 256 表（566 项）均与基准格式一致，113/4 整包 MD5 校验通过，115/1 安装条件检查通过；排除包内容被拒。
  - OEM 116 流程为：解压 `/sd/update.bin` 与 `/sd/mcuapp.bin` → 向 AWTK 主循环投递事件打开 `upgrade_page` 窗口 → 二次解压并烧录 eMMC 备用槽 → 回读校验 → MCU 升级 → 重启。实测断链时间点与“GUI 事件未被处理 / 升级窗口未打开 / 访问失效窗口控件”高度吻合，问题集中在**运行中固件的 GUI 线程与 OEM 升级流程的相互干扰**（v4.0 相比 v3.9 新增了 Hook #4 原生子页渲染与 `cp_ui_tick` 1Hz 行程 UI 刷新/遥测采样）。
- **修复（固件 v4.1）**：
  1. 新增 `cp_stock_fota_active()`：读取 OEM 升级状态全局（`0x220800f3` 升级状态、`0x2207ec5c` 升级页窗口指针）。任一非 0 时（USB 或 TCP 116 升级进行中）固件完全静默：`cp_ui_tick` 直接返回、`cp_subpage_hook` 原样透传 `OEM_SUBPAGE_RENDER(prev, cur, win)`、`cp_hook114_enqueue` 丢弃、UDP 视频任务丢包、反向通道仅每 3s 发心跳不处理控制帧，确保 OEM 升级页/烧录/重启握手独享 GUI 线程与资源。
  2. 新增 `cp_ui_root_is_top()`：`cp_ui_tick` 的 1Hz 行程 UI 刷新与日夜主题刷新仅在缓存的 `driving_page` 根窗口仍是 AWTK 当前顶层窗口时才执行，杜绝升级页/其他窗口置顶后访问已失效的缓存控件指针（`st->sp_w[]`）。
  3. Android 侧 `FirmwareUpdater.requestInstall` 116 等待超时由 900s 改为 240s（失败后及时释放独占锁）。
- **验证**：`test_firmware_host.c` ASan/UBSan + TSan **12/12 通过**；`build_dynamic.py --mode=all` 通过（`update_final.bin` 15,554,624 B，stub 31,720 B，`.text` 29,996 B）；`verify_stub.py` full `suspect=0` / recovery 通过；`run_tests.sh` 全部通过；`build_apk.sh` 重建 APK（v4.6 / code 47）。
- **待实车验证**：安装新 APK 后在「③ 刷写仪表」重试刷入 v4.1，观察应出现升级界面并在重启后返回 `116 安装成功确认`、反向通道版本变为 v4.1。若 116 仍失败，可先用 FAT32 U 盘刷入 `udisk_rollback_V1.13.zip` 官方原厂回滚包（回到原厂固件后再用 App 刷 v4.1），并反馈完整日志。

### 2.0h v4.7 回退稳定固件 v4.0 + 重做 5 步刷写中心与深色座舱排版（2026-12-29）
- **实车结论与决策**：用户实测确认 v4.1 刷写时**App 已成功传完升级包**，黑屏重启发生在**仪表盘自身刷写界面进度约百分之十几处**；而 **v4.0（`5e7f2bd`）是当前实测可正常刷入的最新稳定固件**。因此按用户要求：
  1. **内置固件与源码完整回退至 `5e7f2bd`（v4.0）**：恢复 `cp_firmware.c`、`test_firmware_host.c`、`build_dynamic.py`、`update_final.bin`、`update_recovery.bin`、`cluster_ICsystem_final.zip`、`cluster_ICsystem_recovery.zip`、`android-app/assets/base_full_update.bin` 及 `firmware_manifest.properties`；移除 v4.1 独有的 `NavLimitSign.png`。`DynInfo.java` 与 `TripHistoryStore.java` 已天然兼容 v4.0（无 `NavLimitSign` 时回退纯文字限速；32B `sub 28` 遥测帧正常解码）。
  2. **重构刷写状态机与进度可视化**：`FirmwareUpdater.java` 新增 `Stage` 枚举与可选 `StageListener`（`116` 等待超时由 `240s` 调整为 `300s`，每 15s 输出耗时心跳，超时提示 FAT32 U 盘官方回滚）；`UpgradeService.java` 新增 `STAGE_CHECK/UPLOAD/VERIFY/INSTALL/DONE/FAIL` 与 `StageListener` 实时推送阶段、百分比与耗时；保留全部 `SafetyGuard` 硬门禁与免责声明弹窗不变。
  3. **重做深色座舱 UI 与刷写中心排版**：优化 `MainActivity.java` 配色层级、字体对比度与按钮触控尺寸；顶部页签改为分段胶囊栏（`联动` / `外观` / `刷写` / `控台`）；Tab ③「刷写中心」新增 **v4.0 稳定版徽章**、**5 步横向进度指示条**（`1 打包` → `2 体检` → `3 上传` → `4 校验` → `5 安装`）、等宽耗时/包体积/SHA-256 摘要 readout。
### 2.0i 固件 v4.2（基于 v4.0 稳定底包补回全部新功能）
- 按用户要求保留全部新功能并基于 `5e7f2bd`（v4.0）主循环干净重编 **v4.2**（`CP_FW_VER = 0x43500402U`，不引入 `OEM_UPG_STATE_ADDR` / `OEM_UPG_WIN_PTR` 额外拦截）：
  - ROMA 新增 `NavLimitSign.png`（565 → 566 资源）；
  - `driving_page.bin` 294 → 364 控件（+70）：左翼原生子页放大提亮、`Montserrat_Semi_Bold` 数字字体、伪粗体镜像 `sp_song_title_b` / `sp_lyric_cur_b`；
  - `cp_sample_telemetry` 峰值功率修正（优先 `pwr_raw * 100 W`，电流仅判方向，回退 `V*I`）+ `sub 28` 扩展为 40B payload（60B 帧，追加 `peak_pwr_w` / `raw_pwr` / `raw_curr`）。
- 验证：C host 测试 **12/12 通过**；`python3 firmware/build_dynamic.py --mode=all` 通过（`update_final.bin` `15,554,624 B` / stub `33,040 B`）；`run_tests.sh` 全部通过；`build_apk.sh` 构建 v3 签名 APK（`v4.7 / code 48`，`BUNDLED_FW_VERSION = "4.2"`）。
- 待实车核验：当前环境未安装 `python3-capstone` 与 `libclang_rt.asan`，如需本地跑 `analysis/verify_stub.py` 与 ASan/TSan 请在 CI 或安装依赖后复核；请实车试刷 v4.2 并观察仪表升级进度及 `NavLimitSign`/粗体子页/峰值功率。
- **实拍 `photo-1.jpg` 排版修复（零遮挡 + 卡片化）**：
  1. **根因 1（导航卡遮挡 P R N D）**：原预设 `y=72` 盖住 OEM `MainGear (538,59,208,26)`（底边 `y=85`）。已全部下移至 **`y=96`**（留出 11px 呼吸间距）。
  2. **根因 2（红绿灯读秒飘在左上角蘑菇上）**：`custom_dyn_1` / `custom_dyn_2` / `custom_dyn_7` 是**根级控件（`parentOf == 0`）**，原预设却误填了卡片相对坐标 `(86,80)`。现全部改为**屏幕绝对坐标**（`DYN7`/`DYN2` 精确嵌入导航卡右侧，`DYN1` 居中于导航卡正下方）并加入 `autoNavGeometry` / `autoLayoutFrames`；同时在 `DynInfo.java` 中为 `DYN1` 添加圆角描边胶囊底板。
  3. **根因 3（中央歌词压到黄色 `NomCar` 车模）**：重新规划 5 套预设的歌词盒高度与位置（默认 `现代极简` `(360,224,560,90)`、`歌词剧场` `(340,204,600,110)`），均在 `y<=314` 收口，避开 `NomCar`；加入一次性迁移 `ui_v47_layout_fix` 自动清理旧坐标缓存。
  4. **左翼原生子页加圆角底卡**：在 `build_dynamic.py` 与 `cp_sp_apply_theme` 中为 `custom_sp_lyric` / `custom_sp_trip` 增加圆角底卡（`round_radius=20`，日 `#F4F8FF/#C9D8EB`，夜 `#0D182E/#2A3E57`），彻底告别文字直接裸浮在花哨壁纸上。

### 2.0j 固件 v4.3 / App v4.9 功耗与峰值功率根因修复（2026-12-29）
- **实车现象**：`0.5 km / 05:11` 显示 `净耗电量 7.23 kWh`、`动能回收 0.75 kWh`、`平均电耗 99.9`、`峰值功率 4294870.5 kW`（`SOC 98% · 390km`）。
- **反汇编根因（`analysis/app.asm` @ `0x20191e20..0x20191f0c`）**：
  1. **`+102.0 kW` 功率偏移缺失**：原厂 `w20`（`+0x20`）低 15 位 `pwr_raw` 为 `0.1 kW` 步长并带 **`0x42cc0000` (`102.0 kW`) 偏置**（即 `1020 == 0.0 kW`，`<1020` 为回收，`>=1020` 为放电），bit 15 为无效位（`1` 显示 `---`）。旧版漏减 `1020`，导致停车/低速时每秒被当成 ~`102 kW` 狂积，5 分钟虚高至 `7.23 kWh`。
  2. **`4294870.5 kW` 无符号下溢**：`cp_sample_telemetry` 在 `if (avg_p >= 0)` 分支里用 `(uint32_t)p_watts > st->tr_max_pwr_w` 更新峰值功率；当上一拍放电、本拍切入回收（`p_watts < 0`）而平均值仍 `>= 0` 时，负数强转 `uint32_t` 下溢成 `4,294,870,500 W`（`-96.8 kW`）。
- **修复**：`p_watts = (!pwr_invalid && pwr_raw <= 3000U) ? (((int32_t)pwr_raw - 1020) * 100) : (valid_vi ? V*I : 0)`；峰值功率仅允许 `p_watts > 0 && (uint32_t)p_watts <= 150000U` 更新；充电功率积分同步限制 `<= 150 kW`。
- **验证**：`test_firmware_host.c` 同步使用真实 `+1020` 偏置并新增 `assert(st->tr_max_pwr_w == 17500U)` 回归断言，**12/12 通过**；`build_dynamic.py --mode=all` 与 `run_tests.sh` 全部通过。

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
- **控台与UI**：`MainActivity.java`（壳容器）、`UiTokens.java`、`UiComponents.java`、`TabLiveController.java`、`TabVisualController.java`、`TabFlashController.java`、`TabConsoleController.java`、`LanLogServer.java`（HTTP 18080 手机控台）、`MobileConsoleHtml.java`（毛玻璃 SPA）、`ClusterPreviewView.java`（v5 实时预览 + 编辑布局）、`RegionOverlayService.java`（物理坐标悬浮框选器）、`WallpaperCropDialog.java`、`QrCode.java`。
- **v6 状态与渲染**：`ClusterStateStore.java`、`WallpaperManager.java`、`WallpaperOptics.java`、`ClusterRenderEngine.java`、`ClusterStyle.java`、`ClusterStyleRegistry.java`、`Style*.java`（8 套）、`CommonWidgetDrawers.java`、`CarStageDrawer.java`、`MediaDrawer.java`、`DialDrawer.java`、`ClusterCanvas.java`、`ClusterPaint.java`、`ClusterShader.java`、`ClusterPath.java`、`ClusterImage.java`、`ClusterBackend.java`、`AndroidClusterCanvas.java`、`AndroidClusterBackend.java`、`AndroidFonts.java`、`ClusterTypography.java`、`ShaderCache.java`、`SceneFingerprint.java`、`NativeJpeg.java`。
- **WP7 原生模块**：`android-app/native/`（`cp_jpeg_core.c/.h`、`cp_jpeg_jni.c`、`cp_aeabi.c`、`include/jni_md.h`、`include/stdio.h`、`test_cp_jpeg.c`）、`scripts/build_native_jpeg.sh`、`android-app/lib/{arm64-v8a,armeabi-v7a}/libcp_jpeg.so`、`android-app/assets/fonts/ClusterPadDigits.ttf`。
- **投屏与实时壁纸**：`StreamingController.java`、`AmapMapSurfaceClient.java`、`VirtualDisplayCast.java`、`LiveWallpaperPusher.java`、`VideoEncoderV3.java`、`UdpVideoSender.java`、`ScreenFrameConverter.java`、`ScreencapRaw.java`、`LocalAdb.java`。
- **联动与素材**：`ClusterBridgeService.java`、`Protocol.java`、`ReverseChannel.java`、`PsmapAidlBridge.java`、`AmapJsonAidlBridge.java`、`NavController.java`、`NavAccessibilityService.java`、`NavNotificationService.java`、`LyricProviders.java`、`LrcCache.java`、`ImagePipeline.java`、`CarModelImporter.java`、`PngCodec.java`、`PixelOps.java`、`AssetSpec.java`。

### 固件与工具
- `firmware/cp_firmware.c`、`cp_trampoline.s`、`tjpgd_mini.h`、`link_stub.py`、`build_dynamic.py`、`repack.py`、`test_firmware_host.c`。
- `firmware/udisk_packages/{custom,rollback}/update/` 与 `udisk_custom_v3.9.zip`、`udisk_rollback_V1.13.zip`。
- `analysis/verify_stub.py`、`analysis/verify_e260s_v5_symbols.py`、`firmware/ANALYSIS.md`（若在本地运行需 `python3-capstone`）。
- `firmware/cp_v5_firmware.c`、`cp_v5_trampoline.s`、`cp_v5.ld`、`e260s_v5_syms.h`、`build_v5.py`、`test_v5_host.c`（v5.0 硬解显示引擎）。
- `.github/workflows/release.yml`：推送 `main` 或 `v*` 标签自动跑 C ASan/UBSan/TSan + 固件重建 + `verify_stub.py` + JVM 单测 + 签名 APK + Release 发布。

---

## 4. 其他车型适配结论（勿误导）
- **纯资源换皮（`assets-only`）**：不需要反编译，用 `repack.py` 重打包 `UPDF v3 + ROMA` 与三重 CRC 即可。
- **完整动态引擎（`full`，v4 架构）**：**不能直接在固件末尾追加代码**。必须反汇编目标车型 `app` 段确认 3 个 Hook、外部符号地址、日夜寄存器和空闲 `0xFF` 空间。
- **v5.0 硬解显示引擎**：需按目标车型反汇编核验 `mfc_jpegdec` / `ark_lcd_*` / `vbuf_*` 符号与 2 个 Hook 注入点（见 `analysis/verify_e260s_v5_symbols.py`）。
- 仓库 `.gitignore` 中出现的 `firmware/49def1b56610b7224544cd183f6e46d5.zip` 为历史 MD5 命名包；实际 SGMW OTA 缓存路径未在源码中硬编码，因此 `OtaExtractor` 采用多目录 + `LocalAdb` 递归探测。

---

## 5. 已知限制与待实车验证（v6.0 现状）
0. **v6.2/v6.1/v6.0 实车回归待执行**：升级在车辆离线后完成最终构建，APK v6.2 尚未装车验证；请按 Spec 第 9 节逐项验收，并重点确认驾驶模式随车机切换（标准/ECO/ECO+/SPORT）、壁纸清晰度与卡片可读性、开机/休眠唤醒首帧恢复。**WP7 原生 4:2:2/4:4:4 JPEG** 已通过主机解码验证（PIL/ffmpeg 识别 yuvj422p/yuvj444p），但 AMT630HV100 MFC 是否接受 4:2:2/4:4:4 尚未实测；`Cpv5Transport` 会在 `err_frames` 增长时自动禁用原生并回退 `Bitmap.compress` Q92 4:2:0，手机控台「诊断」页可实时切换原生开关与 4:2:2/4:4:4。
0a. **瘦身版按需固件下载**：APK 不再内置 15~20MB 固件包。首次刷写 v5.0 或首次恢复原厂需要联网（Gitee/Worker/GitHub 可下载 Release 附件），或通过「手动选择本地升级包」/「导入原厂备份」离线兜底；Gitee Release 必须上传 `cluster_ICsystem_v5.zip` 与 `udisk_rollback_V1.13.zip` 及 `SHA256SUMS.txt`（v6.2 CI 已自动上传）。下载强制校验 `SHA256SUMS.txt` 完整 SHA-256，缺失校验清单会拒绝下载。
0b. **Gitee 更新通道**：GitHub 仓库需配置 `secrets.GITEE_TOKEN`（Gitee 私人令牌）并推送 `v*` tag 才会自动同步代码/Tag/Release；App 端三级更新链（Gitee → Worker → GitHub+镜像）已就绪，Gitee 仓库需先公开或允许匿名读取 Releases。
0b2. **Cloudflare D1**：需在本地执行 `cd worker && npx wrangler d1 execute clusterpad-stats --remote --file=./schema.sql`（一次性 ALTER 迁移）与 `npx wrangler deploy`；`*.workers.dev` 国内连通性仍不稳定，建议绑定自定义域名。
0c. **字体子集**：`ClusterPadDigits.ttf` 仅含数字/拉丁/常用符号，中文回退系统字体；如需其他字符可用 `pyftsubset` 重新子集。
1. **上传壁纸实时热推（`sub 26`，仅 v4 旧固件兼容路径）**：已验证 v3.9 仪表 ACK 通道正常（`status=5, rtt=327ms`）。v5.0 架构下壁纸/车模/风格均由车机宿主端实时渲染，**无需热推或重刷**；该路径仅保留给旧版 v4 固件。
2. **悬浮桌面框选 + 局部高清 `MediaProjection`**：在 Tab ① 点 **「📐 去桌面框选」** → 回到 LingOS 分屏地图框选左侧地图 → 点 **「✓ 保存并投屏」**，实测 `MediaProjection` 捕获 `1280×720` 局部裁剪后的 `fps`、`enc+tx ms` 与清晰度。
3. **高德离屏 & `psmap` 服务探测**：在先手动打开高德地图（使 `isMapRunning=1`）后再测 `高德离屏(后台)`；同时点一次 **「🧪 探测投屏」** 查看新增的 `com.sgmw.psmap` 服务列表，确认内置导航是否暴露离屏 Surface。
4. **虚拟副屏结论**：已实测 `spm8666p2_64_mce` Android 9 上 `amDisplay=NO_DISPLAY_FLAG`（不支持 `am start --display` 投放第三方 Activity）。
5. **仓库可见性与命名**：`honlam6/clusterpad` 目前为 `PRIVATE`，自动更新与国内镜像在转为 `PUBLIC` 后生效；仓库已由 `e260s-clusterpad` 更名为 `clusterpad`，`AppConfig.DEFAULT_GITHUB_REPO` 与 Cloudflare Worker 已同步为 `honlam6/clusterpad`。
6. **`cmd 112` 已确认**：实车返回 `p 26131554 8450555 E260SP600HA0140007`（已接入 `VehicleIdentity` 精确匹配）；`NavAccessibilityService` 曾显示 `已授权·待连接`（v4.1 已加入 watchdog 自动重绑 + 权限横幅修正）；`com.autonavi.amapauto` 广播被 ROM 拦截（Permission Denial uid=10042），v4.1 已恢复被动 `AmapJsonAidlBridge` 直连 `JsonProtocolService`；`com.sgmw.psmap` 的 `com.sgmw.navigation.NavigationAidlService` 存在且被 SystemUI/Launcher/Weather 绑定，但当前 `apks/psmap/classes.dex` 不含 `com.sgmw.navigation.*`，需完整 APK 核对接口。
7. **外部参考 `xiaoling-assistant`（Gitee）**：已获取并分析 v0.85 APK 及 2023 星光（F510C ic_V2.77）/ 2024 星光 S（F510S V1.34）固件：其固件仅追加 2 个 Hook + 约 60–105KB 代码（Hook1 初始化创建 `qitune` 任务、Hook2 驾驶页控件更新），新增 160 个控件（5 行歌词×3 层阴影、大导航面板、102 个转向箭头、车道/限速牌/区间测速/三方向红绿灯/警示条、JPEG 卡片）与 102 张 NavArrow 等资源；**导航识别完全在 App 侧**（多源：AIDL/广播/无障碍/通知/QiNav），经 TCP 10004 `type=0x20 subtype=2` 下发解析结果，固件只渲染。不同车型（HWID/接口不同）不可直接移植其二进制，但可借鉴其解析与控件设计。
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
# C 固件引擎主机端测试（v4 + v5，ASan + UBSan + TSan）
clang -O1 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
clang -O1 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan
gcc -DHOST_TEST -O1 -g -Wall -Wextra -Werror -fsanitize=address,undefined -Ifirmware firmware/test_v5_host.c firmware/cp_v5_firmware.c -lpthread -o /tmp/test_v5_asan && /tmp/test_v5_asan
gcc -DHOST_TEST -O1 -g -Wall -Wextra -Werror -fsanitize=thread -Ifirmware firmware/test_v5_host.c firmware/cp_v5_firmware.c -lpthread -o /tmp/test_v5_tsan && /tmp/test_v5_tsan

# 固件全量重建与 Hook 验证（需 arm-none-eabi / clang 与 python3-capstone）
python3 firmware/build_dynamic.py --mode=all
python3 firmware/build_v5.py
python3 analysis/verify_stub.py

# Android JVM 单测（含 WP7 原生 JPEG 主机测试 + 纯 Java/渲染/安全/FOTA/协议/排版/采样/v6/v6.1 测试）
bash android-app/tests/run_tests.sh

# WP7 原生 libcp_jpeg.so 交叉编译（NDK 优先，否则 freestanding clang + lld）
bash scripts/build_native_jpeg.sh

# 构建车机端调试/签名 APK
cd android-app && bash build_apk.sh
```
