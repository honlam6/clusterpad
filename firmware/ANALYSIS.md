# 仪表固件逆向分析笔记（AMT630HV100 / SGMW E260S）

> 本文档是 `update.bin`（原厂固件）应用分区的完整逆向结论汇总，
> 目的：让任何后续开发者/Agent 无需重复逆向即可继续开发。
> 分析对象：`analysis/app_cluster.bin`（应用分区，基址 0x20000000，2,659,948 B）
> 完整线性反汇编：`analysis/app.asm`（llvm-objdump 格式，32 MB）
> 分析工具：python + capstone（`analysis/` 内有脚本；`pip install capstone` 后运行）

## 1. 平台

- SoC: AMT630HV100（ARMv7，支持 MOVW/MOVT/UXTB/LDRD/DSB/ISB/DMB/VFP；FreeRTOS heap_4 约 18.5 MB @ 0x20051a94）
- RTOS: FreeRTOS + FreeRTOS-Plus-TCP（**不是 lwIP**）
- UI: AWTK（定制老版本，控件结构 **x@+0x0 / y@+0x4 / w@+0x8 / h@+0xc**，均为 int32；
  由 widget_init @0x201573a8 的 `str r3,[r4]` / `str r0,[r4,#4]` / `str r1,[r4,#8]` /
  `str r12,[r4,#0xc]` 与 widget_invalidate @0x20157260 读取 `[w+8]/[w+0xc]` 双重确认。
  旧笔记里的 x@0x10 / y@0x14 是错的——v2.15 之前正是按这个错偏移写坏了 widget->name）
- 显示: 1280×480；Vivante OpenVG GPU 纹理渲染。**重要坑点**：原厂 `nvgUpdateImage @ 0x2007d248` 在 `0x2007d28c` 硬编码 `mov r3, #193`（`VG_sABGR_8888`，4 BPP），因此凡是会置位 `BITMAP_FLAG_CHANGED (0x08)` 触发纹理刷新的动态位图（如 `"ALBM"`/`"STRM"`）**必须使用 `BITMAP_FMT_RGBA8888 (fmt=1, line_length=w*4)`**，否则 `vgImageSubData` 会按 4 BPP 越界读 2 BPP RGB565 堆内存导致 GPU/FreeRTOS 死机！
- UPDF 固件容器: HV10260P @0x10；分区表 0x18 起（app off 0x40000 size @0x20）；
  BANI 0x3C0000；ROMA 0x4C0000（资源表 16B 头 + 72B/项：64B 名 + off + size）
- CRC: CRC-32/MPEG-2（init 0xFFFFFFFF，无终反），头部 0x0C 字段清零后计算；
  ROMA 头 +12 同理；BANI +0x24 同理

## 2. 自研扩展架构（stub）

- 在原厂 cmd 114 (0x72) 分发点 0x2008EC80 打分支到 STUB_VA=0x20289700，
  处理完 `b 0x2008F7A0`（DISPATCH_RET）回原分发器
- 入口寄存器：r8=子类型(1..)，r6=载荷指针，r7=载荷长度，[r6]=控件 id
- 帧：`FF 5A FF A5 | u32 0x72 | u32 subtype | u32 len | payload | FF A5 FF 5A`（LE）
- app 分区头 0x20 的 size 需扩展覆盖 stub（build_dynamic.py 自动处理）
- 第二钩子（可选）：0x200524CC（vTaskStartScheduler 内 idle 任务创建之后，
  被替换指令 `str r0,[r5]` = 0xE5850000，stub 重放后 `b 0x200524D0`），
  用于在调度器启动前创建自研任务
- 恢复模式：`stub_recovery.s`（仅 1-7 指令，无第二钩子）——已在实车验证
- 子类型（全功能版）：1=setText 2=setVisible 3=text_color 4=setImage 5=bg_color
  6=border_color 7=setStyle(key\0value\0) 8=setGeometry([id][i16 x][y][w][h]，-1 跳过)
  9=createWidget(激活控件槽位,幂等) 10=setReverseTarget("ip:port") 11=反向开关
  14=releaseWidget 20=视频帧([u8 fmt][u16 w][u16 h][RGB565]) 21=镜像开关
  12(createAck)/13(heartbeat) 为仪表→App 方向
- **v2.16+ subtype 13 心跳 payload 为 u32 固件版本号**（v2.17 为 `0x43500211` = magic 'CP' 0x4350 +
  major 0x02 + minor 0x11；仍为 24 字节帧，不破坏旧 App）。v2.15 及以前 payload 是递增序号，
  App 只接受带 0x4350 magic 的值，避免旧序号误判；只有收到 >= v2.16 才启用 subtype 8 自动排版/拖动布局，
  旧固件只做字号限幅。
- v2.16 `apply_geom` 在改写 x/y/w/h 前先调用 widget_invalidate 失效旧矩形，避免移动文字/卡片
  后残留旧位置残影；subtype 8 偏移已修正为 x@0 / y@4 / w@8 / h@0xc（int32 str）。
- 默认布局修正（build_dynamic.py + UiStyle.WIDGET_DEFAULTS 一致）：
  导航卡 450,94,380×66（底边 160，不再压住 y=162 的歌词第 4 行）；导航子控件
  icon(14,10) turn(70,8) road(182,10) remain(70,42) eta(248,42)；
  歌词行 y = 2 / 30 / 64 / 118 / 152（5 行），3 行模式居中为 30 / 64 / 118。

## 3. 已确认符号表（app_cluster.bin）

### FreeRTOS 内核
| 符号 | 地址 | 备注 |
|---|---|---|
| xTaskCreate（动态） | 0x20051d98 | 6 参：(func,name,depth,param,[sp]prio,[sp+4]handle)，返回 1=pdPASS；TCB 0x70 从堆分配 |
| xTaskCreateStatic | 0x20051cbc | 要求静态缓冲非空，直接调用会 assert |
| prvInitialiseNewTask | 0x20051e58 | |
| prvAddNewTaskToReadyList | 0x20051fb0 | |
| vTaskStartScheduler | 0x20052478 | idle 任务静态创建在此；返回路径 pop {r4,r5,pc} |
| vTaskDelay | 0x200521b8 | |
| vTaskSetTimeOutState | 0x20052da0 | |
| xTaskCheckForTimeOut | 0x20052dfc | |
| pvPortMalloc | 0x200516c0 | heap_4，惰性初始化 |
| vPortFree | 0x20051898 | |
| xQueueGenericSend | 0x20060618 | |
| xQueueSemaphoreTake | 0x20060c90 | |
| xEventGroupWaitBits | 0x20071d5c | |
| 0x2005b808 | assert/日志(fmt,line) | configASSERT 风格 |
| 0x2004fde8 | 日志级别查询 | |
| 0x2004fdf8 | printf 风格日志 | |
| 0x200516c0/0x20051898 | malloc/free | 同 pvPortMalloc/vPortFree |
| memcpy | 0x2004d0a0 | 原厂优化版 |
| tk_malloc | 0x2004fbac | (flag,size,file,line) 调试分配 |

### FreeRTOS-Plus-TCP
| 符号 | 地址 | 签名/备注 |
|---|---|---|
| FreeRTOS_socket | 0x200b4b84 | (AF_INET=2, SOCK_STREAM=1, IPPROTO_TCP=6) |
| FreeRTOS_connect | 0x200b5e28 | (sock, sockaddr, len=8)；OEM 包装 0x2008cbf4(sock,port) 内置 3 次重试×vTaskDelay(100)，目标 IP 硬编码 0x6302A8C0=192.168.2.99（车机） |
| FreeRTOS_recv | 0x200b60ac | (sock,buf,len,flags)。**超时返回 0（不是负数）**——存活探测须用 send 心跳 |
| FreeRTOS_send | 0x200b63b8 | (sock,buf,len,flags) |
| FreeRTOS_closesocket | 0x200b548c | |
| FreeRTOS_setsockopt | 0x200b5690 | (sock, level忽略, opt, val, len)；**opt 0=RCVTIMEO（毫秒==tick，原厂用 10000），opt 1=SNDTIMEO（UDP 上限 5000）** |
| sockaddr 布局 | | [0-1] 忽略，[2-3] 端口 BE，[4-7] IP BE |
| 原厂服务器 | | 监听 10003（车机 FOTA/指令），10001/10002（传输/日志，"xReqSockets"/"xTfrSockets"） |
| 原厂响应组帧 | 0x2008dc1c | (cmd,sub,flag,buf,len)——帧格式与我们一致 |
| 当前客户端 socket 全局 | RAM 0x2207eafc | |

### AWTK 控件操作
| 符号 | 地址 |
|---|---|
| 控件树遍历辅助 1/2 | 0x2014cbf8 / 0x2014d1e8 |
| 按名查找控件 | 0x20150e50（r2=1） |
| widget_set_text_utf8 | 0x2014f32c |
| widget_set_visible | 0x2015108c |
| widget_set_style_str | 0x20159cd4 |
| image_base_set_image | 0x201b429c |
| widget_invalidate | 0x20157358 |
| invalidate 内部 | 0x20157260（rect_init 用 [w+8]/[w+0xc] 证明 w/h 布局） |
| bitmap_create_ex | 0x200a48cc | (w,h,line_length,fmt)；RGBA8888=fmt 1（bpp 表：1-4=32bit，5/6=2，7/8=3）；**重要坑点：`[bm+0x14]` 是 20B 的 `graphic_buffer_t*`（vt@0/data@4/data_head@8），绝不是像素指针！必须走 `0x200a4b20` lock / `0x200a4ba4` unlock 获取 64B 对齐像素缓冲区** |
| bitmap_lock_buffer_for_write | 0x200a4b20 | `(bm)` 校验 `bm->buffer` 并返回 `gb->data` 像素指针 |
| bitmap_unlock_buffer | 0x200a4ba4 | `(bm)` 解锁 `bm->buffer` |
| image_manager() | 0x200aa0e8 | manager 指针存 RAM 0x22080014 |
| image_manager_set | 0x200aa0f4 | |
| image_manager_add | 0x200aa2cc | 拷贝 bitmap 结构体但共享数据指针 → 原地改像素即生效 |
| image_manager_lookup | 0x200aa3e4 | |
| image_manager_update_specific | 0x200aa4c0 | |
| ui_loader_load | 0x201be4bc | 魔数 0x11221212；节点头 48B（type[32]+4×u32 x,y,w,h）；builder 分发 0x201bf494([+4])/0x201bf4e4([+8])；loader desc @0x20287874 |

### 其他
- MFC 硬件解码器存在：JpegDecInit/JpegDecDecode/JpegDecGetImageInfo（未深挖）
- "opengl gpu only supported RGBA or BGRA or RGB565" → 渲染走 GPU 纹理
- widget_init/create 未定位（不使用 strh 写字段；如需运行时建控件可走
  image_manager_add + 预置控件池方案，已采用后者）

## 4. 网络拓扑与初始化顺序

- 车机 usb1 = 192.168.2.99（App 源地址/反向监听方）；仪表 = 192.168.2.100
- FreeRTOS_IPInit = 0x200bc770 ← 0x2008dbd8 ← 0x2006bf30（模块初始化，先于调度器）
- 原厂在任务内创建 socket 是成熟模式（0x2008cc7c），任务内 socket 安全
- 10003 卡死风险：中断传输后原厂服务端可能僵死，需整车断电 ~1 分钟；自研
  反向通道（仪表拨号 10004）就是为了日常绕开它

## 5. stub 构建要点（坑）

- 汇编：`xcrun clang --target=arm-none-eabi -march=armv5te -marm -c stub.s -o stub.o`
- **重定位**：R_ARM_ABS32(2) 池字 = 段内偏移 → +STUB_VA；
  R_ARM_CALL24(28)/JUMP24(29) 占位 0xebfffffe → 位移 = (符号段内偏移 − roff − 8)>>2
  （必须用符号表值，读整个字是错的）
- **字面量池**：stub 超过 ~4KB 后需手动插 `.ltorg`（LLVM 不自动分段）
- verify：capstone + skipdata 全量反汇编，所有 bl/b 目标必须在 stub 内
  （注意 skipdata 忘开会导致只解码到第一个池就停）
- 栈对齐：pf_sub9 等 `push {r7}` 会造成 4-mod-8，ARMv5TE 无害
- recv 超时返回 0 → 心跳探测；RCVTIMEO 单位=ms（tick 疑似 1kHz）
- app 分区头 0x20 的 size 必须覆盖 stub；SAFETY 校验含三重 CRC；
  SafetyGuard 的 stub 扫描窗口已从 0x1200 提升到 0x2000（v2.16 stub ≈ 4628 B）

## 6. 遗留问题（高优先级）

- **实车未解之谜**：动态控件版固件（stub 3496B，含 rev 任务+subtype 9/14+影子层）
  刷入后自定义 UI 全灭（原车 UI 正常）。已排除：Java 打包器 ROMA 重建（与 python
  逐字段一致）、FOTA 独占锁泄漏、UPDF 头部字段、第二钩子寄存器语义、
  反向端口不匹配（当时确为 10004）。候选原因：rev 任务运行时行为
  （socket 前网络栈未就绪？已加 200 tick 启动延时）、
  process_frame 栈帧变化与分发器的隐藏耦合、UI bin 316/317 控件数超载（未证实）。
  恢复版（stub_recovery.s，纯验证代码）可确保回退。
- 红绿灯数据源（高德 60073 lightsData）字段格式已按同类实现复刻，
  需实车抓一次广播核对
- 指针表盘/胎压线等 BANI 动画级重绘未做

## 7. 分析脚本

- `analysis/re_sym*.py` 系列按主题拆分：字符串 xref、字面量池反查、
  递归下降建函数表、指纹扫描（如 strh 四连写找 widget_init）
- 典型套路：字符串地址 → 4 字节池引用 → 反查加载指令 → 最近 push{} 函数起点 →
  dump 人工判读
- 重跑环境：任意 python3 + `pip install capstone`

## 8. 原厂车机导航上仪表机制（反编译车机 APK 结论）

车机端 `apks/` 里保留了 `SGMWPersonalizedMap`（com.sgmw.psmap，内置高德定制）、
`SGMWAuto`（com.dji.autoivi）、`CarService`（含 SvCarClusterService）的反编译产物，
结论如下（避免后续误判“必须改固件才能显示导航”）：

- **原厂仪表固件没有路名/转向/歌词文本控件**。stock `driving_page.bin` 只有
  `ADAS_TrafficLight`、`ADAS_RoadLimitSpeed`、`ADAS_SpdLimit`、`Time_info` 等车辆/ADAS 控件，
  它们由 MCU/CAN 车辆信号驱动，不接收车机文本。
- 车机侧通过 Android Car 的 `CarInstrumentClusterManager`（
  `android.car.cluster.IInstrumentClusterManagerService`）与厂商
  `SvCarClusterManager`（`android.car.hardware.cluster.ISvCarClusterService.requestClusterOperation`）
  下发**操作码**而不是文本：
  - op=11 → `DISPLAYSTATEOP_NAVIGATION`（导航弹窗/切换）
  - op=21/31/41/50 → 多媒体/电话/蓝牙电话/语音显示请求
  - op=1004 → `CLUSTER_FULL_SCREEN_NAVIGATION_REQUEST`（全屏导航，设置
    `Settings.Global cluster_display_mode=1`，走 LVDS/投屏通道）
  - `SvCarClusterConfig` 还定义了 `IVI_NAVIGATION_STATE=10`、`IVI_MULTIMEDIA_STATE=20`、
    `IVI_NAVIGATION_FULL_SCREEN_STATE=12` 等 CAN/MCU 消息 ID。
- 高德/内置地图导航数据本身仍由 `AUTONAVI_STANDARD_BROADCAST_SEND`（含 `DATA_JSON`、
  `EXTRA_STATE` 8/9）或 psmap 的 `NavigationAidlService` 提供；`SGMWAuto` 的
  `ServiceStatusReceiver` 也监听同一广播。
- 因此本项目的路线（App 捕获导航/歌词 + 固件 stub 在仪表原生 UI 上叠加文本控件）
  是唯一能在原厂仪表上显示自定义路名/歌词文字的方式；原厂“全屏导航”对应我们已有的
  投屏实验（StreamingController，subtype 20/21）。
