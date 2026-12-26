# 参与贡献指南 (Contributing to ClusterPad)

感谢你对 **ClusterPad** 开源项目的关注！无论你是想报告实车测试问题、适配新车型/新固件版本，还是分享精美的壁纸/图标/车模套装，我们都非常欢迎！

## ⚠️ 贡献前的安全约定

1. **绝不盲目硬编码未经验证的固件偏移**：任何修改 `firmware/cp_firmware.c` 中原厂函数/全局变量地址的 PR，必须在 PR 描述中提供对应反汇编证据（地址、指令上下文）以及对应原厂固件版本标识。
2. **仅实测通过才标为“已验证”**：目前主线默认仅针对 **2024 款宝骏悦也 Plus 旗舰版（SGMW E260S）** 实测。如果你提交其他年份/配置的适配，请明确注明你的车型、年份、配置、原厂仪表版本号，并在安全的前提下完成原厂备份与回滚验证。
3. **保持 SafetyGuard 门禁完整**：请勿绕过或削弱 `SafetyGuard` 的结构/CRC/SHA-256 校验机制。

## 🐛 提交 Bug 报告（Issue）

为了能快速定位问题，请尽量提供：
1. 车型、年份、配置与当前仪表固件版本（可在 App 顶部连接胶囊查看）；
2. 问题复现步骤与实拍照片/录屏；
3. 通过车机 **「📱 手机控台 → 诊断日志 → 一键复制 / 下载 .txt」** 导出的完整诊断报告。

## 🔧 提交代码（Pull Request）

提交 PR 前，请先在本地跑通全部测试并确保无报错：

```bash
# 1. C 固件引擎内存与并发测试
gcc -O2 -g -Wall -Wextra -fsanitize=address,undefined -pthread firmware/test_firmware_host.c -o /tmp/test_asan && /tmp/test_asan
gcc -O2 -g -Wall -Wextra -fsanitize=thread -pthread firmware/test_firmware_host.c -o /tmp/test_tsan && /tmp/test_tsan

# 2. 若修改了固件代码或资源，重新生成底包与清单并验证 3-Hook
python3 firmware/build_dynamic.py --mode=all
python3 analysis/verify_stub.py

# 3. Android JVM 单元测试与 APK 编译
bash android-app/tests/run_tests.sh
cd android-app && bash build_apk.sh
```

## 📄 协议说明

提交至本仓库的所有贡献均默认遵循本项目的 **[GNU General Public License v3.0 (GPLv3)](./LICENSE)** 开源协议。
