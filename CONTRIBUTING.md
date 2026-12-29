# 参与贡献指南 (Contributing to ClusterPad)

感谢你对 **ClusterPad** 开源项目的关注！无论你是想报告实车测试问题、提交其他车型的仪表 OTA 指纹、适配新固件版本，还是分享精美的壁纸/图标/车模套装，我们都非常欢迎！

## ⚠️ 贡献前的安全约定

1. **绝不盲目硬编码未经验证的固件偏移**：任何修改 `firmware/cp_firmware.c` 中原厂函数/全局变量地址的 PR，必须在 PR 描述中提供对应反汇编证据（地址、指令上下文）以及对应原厂固件版本标识。
2. **仅实测通过才标为“已验证”**：目前主线默认仅针对 **2024 款宝骏悦也 Plus 旗舰版（SGMW E260S / `HV10260P`）** 实测。如果你提交其他年份/配置的适配，请明确注明你的车型、年份、配置、原厂仪表 `cmd 112` 版本响应，并在安全的前提下完成原厂备份与 FAT32 U 盘回滚验证。
3. **保持 SafetyGuard 硬门禁完整**：请勿绕过或削弱车速 `> 0.5 m/s` 禁止刷写以及 zip 炸弹 / UPDF 结构 / 三重 CRC 校验。
4. **同步更新交接文档**：每次重要改动（新功能、协议/偏移变更、根因修复、发版版本号、仓库地址/可见性变化、已知限制）都必须在同一个提交或 PR 中同步更新 [`HANDOVER.md`](./HANDOVER.md)。

## 🐛 提交 Bug 报告或新车型指纹（Issue）

为了能快速定位问题或评估新车型适配，请尽量提供：
1. 车型、年份、配置与当前仪表固件版本（可在 App 顶部连接胶囊及「③ 刷写 → 探测仪表 112 版本」查看）；
2. 问题复现步骤与实拍照片/录屏；
3. 通过 **「④ 手机控台 → 诊断日志 → 一键复制 / 下载 .txt」** 导出的完整诊断报告；
4. 若提交新车型适配素材，可通过 **「④ 手机控台 → 一键提取 OTA 与车型指纹」** 生成压缩包并通过手机网页端 `/api/ota/download` 下载。
   > **隐私提醒**：提取包**默认不脱敏**；公开发布到 GitHub Issue 或群聊前，建议勾选 **「脱敏隐私字段」** 以遮蔽 VIN / MAC / 序列号 / IMEI。

## 🔧 提交代码（Pull Request）

提交 PR 前，请先在本地跑通全部测试并确保无报错（`android-app/` 需保持 **Java 8 语法 / minSdk 28 / 零 Gradle 零外部依赖**）：

```bash
# 1. C 固件引擎内存与并发测试（v4 + v5）
clang -O1 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
clang -O1 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan
gcc -DHOST_TEST -O1 -g -Wall -Wextra -Werror -fsanitize=address,undefined -Ifirmware firmware/test_v5_host.c firmware/cp_v5_firmware.c -lpthread -o /tmp/test_v5_asan && /tmp/test_v5_asan
gcc -DHOST_TEST -O1 -g -Wall -Wextra -Werror -fsanitize=thread -Ifirmware firmware/test_v5_host.c firmware/cp_v5_firmware.c -lpthread -o /tmp/test_v5_tsan && /tmp/test_v5_tsan

# 2. 若修改了固件代码或资源，重新生成底包与清单并验证 Hook 汇编
python3 firmware/build_dynamic.py --mode=all
python3 firmware/build_v5.py
python3 analysis/verify_stub.py

# 3. Android JVM 单元测试与 APK 编译
bash android-app/tests/run_tests.sh
cd android-app && bash build_apk.sh
```

## 📄 协议说明

提交至本仓库的所有贡献均默认遵循本项目的 **[PolyForm Noncommercial License 1.0.0](./LICENSE)**（非商业许可协议）。
