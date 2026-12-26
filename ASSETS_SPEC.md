# ClusterPad 素材尺寸、坐标与车灯对齐规范（E260S / AMT630HV100）

> 本表直接提取自原厂底包 [`base_stock_update.bin`](./android-app/assets/base_stock_update.bin)、定制固件 [`update_final.bin`](./firmware/update_final.bin) 与构建脚本 [`firmware/build_dynamic.py`](./firmware/build_dynamic.py)。
> 坐标系：`1280×480` 全屏，原点 `(0, 0)` 在左上角，单位 `px`；所有 PNG 必须为 **8-bit RGBA PNG（color type 6）**。

---

## 1. 壁纸、装饰与 UI 图标

| 素材文件名 | 固件实际尺寸 | 控件名 / 位置 `(x, y, w, h)` | 说明 |
| --- | --- | --- | --- |
| `Bg_1.png`（夜间）/ `Bg_2.png`（白天） | `1280×480` | `DrivingBg (0, 0, 1280, 480)` | v3.9 起 `draw_type="scale"`，支持 `1280×480` / `640×240` 实时热推预览（`sub 26`） |
| `CustomBg1.png` / `CustomBg2.png` | `1280×480` | — | 历史兼容预留底图 |
| `BgDrivingAdorn_L1.png` / `L2.png` | `388×454` | `BgDrivingAdorn_L (56, 26, 388, 454)` | 左侧翼装饰层（1=夜, 2=白） |
| `BgDrivingAdorn_R1.png` / `R2.png` | `388×454` | `BgDrivingAdorn_R (836, 26, 388, 454)` | 右侧翼装饰层（1=夜, 2=白） |
| `BgDrivingAdorn_B1.png` / `B2.png` | `1280×76` | `BgDrivingAdorn_B (0, 400, 1280, 76)` | 底部装饰层 |
| `BgDrivingAdorn_H1/H2` | — | `BgDrivingAdorn_H (0, 0, 1280, 195)` | 原厂顶部遮罩（`assets` 中按原尺寸） |
| `DrivingBg_Lane1.png` / `Lane2.png` | `360×277` | `DrivingBg_Lane (24, 86, 360, 277)` | 左侧车道背景 |
| `DriveModeBg_*_EV1/EV2.png`（8 张） | **`158×39`** | 父容器 `DriveModeView_EV (820,430,460,50)` 内 `(196, 3, 158, 39)` | **重要**：App 与手机控台接收 `256×256` 图标，打包时自动合成为 `158×39` 徽章 |
| `DriveModeBg_*_HPEV1/HPEV2.png`（8 张） | **`67×25`** | 父容器 `DriveModeView_PHEV (820,430,460,50)` 内 `(354, 14, 67, 25)` | 同上，自动合成为 `67×25` 小徽章 |
| `NavTurn_*.png`（7 张，v3） | `64×64`（旧 `56×56`） | `custom_nav_card` 内 `(20, 13, 48, 48)` | `Left / Right / Straight / SlightLeft / SlightRight / Uturn / Arrive` |
| `NavCardBg_Day/Night.png` | `428×78` | `custom_nav_card (426, 94, 428, 74)` | 导航胶囊背景 |
| `PillBg_Day/Night.png` | `336×38` | `custom_pill_bg (904, 84, 336, 38)` | 右上角红绿灯/限速胶囊背景 |
| `AlbumDefault.png` / `AlbumFrame_*.png` | `96×96` | `custom_lyric_box` 内 `(138, 2, 54, 54)` | 专辑封面与边框 |
| `MapMask_Day/Night.png` | `500×340` | `custom_map_mask (382, 86, 500, 340)` | 旧版遮罩（v3.7+ 默认隐藏，无黑边） |
| `custom_stream`（实时投屏层） | `640×352`（RAM） | 默认画中画 `(368, 108, 544, 300)` | 比例 `1.818:1`（可在预览框实时拖动/缩放） |
| `custom_date`（底部日期） | 标签文字 | `(480, 440, 320, 34)` | 默认 28px 居中，夜间白 / 白天黑 |

---

## 2. 30 层车模与车灯精确尺寸与偏移表（`NomCar*.png`）

> 替换自定义车模时，**必须提供全部 30 个 PNG 文件**且尺寸与原厂严格一致。
> **“v3.9 偏移”** 来自 [`firmware/build_dynamic.py`](./firmware/build_dynamic.py) 中针对内置黄色 SUV 车模校准的 `light_shifts` `(Δx, Δy)`；若你自己绘制的新车模灯位不同，请按原厂坐标对照自身车身画布调整透明留白，或在 `build_dynamic.py` 调整 `light_shifts` 后重新编译。

| PNG 文件（30 件套） | 所属控件名 | 尺寸 `w×h` | 原厂 `(x, y)` | 定制 `(x, y)` | 偏移 `(Δx, Δy)` |
| --- | --- | --- | --- | --- | --- |
| `NomCar.png` | `NomCar` | `109×108` | `(150, 216)` | `(150, 216)` | `(0, 0)` |
| `NomCarDoorLeftFC.png` / `FO.png` | `NomCarDoorLeftF` | `33×37` | `(146, 218)` | `(146, 218)` | `(0, 0)` |
| `NomCarDoorRightFC.png` / `FO.png` | `NomCarDoorRightF` | `33×37` | `(231, 218)` | `(231, 218)` | `(0, 0)` |
| `NomCarDoorLeftRC.png` / `RO.png` | `NomCarDoorLeftR` | `37×43` | `(140, 227)` | `(140, 227)` | `(0, 0)` |
| `NomCarDoorRightRC.png` / `RO.png` | `NomCarDoorRightR` | `37×43` | `(233, 227)` | `(233, 227)` | `(0, 0)` |
| `NomCarDoorTailC.png` / `O.png` | `NomCarDoorTail` | `59×77` | `(176, 244)` | `(176, 244)` | `(0, 0)` |
| `NomCarRearFog.png` | `NomCarRearFog` | `26×20` | `(191, 290)` | `(191, 290)` | `(0, 0)` |
| `NomCarReversingLight.png` | `NomCarReversingLight` | `26×12` | `(191, 294)` | `(191, 294)` | `(0, 0)` |
| `NomCarBrakeH.png` | `NomCarBrakeH` | `29×9` | `(190, 252)` | `(190, 252)` | `(0, 0)` |
| `NomCarBrakeL.png` | `NomCarBrakeL` | `18×20` | `(166, 268)` | `(166, 278)` | `(0, +10)` |
| `NomCarBrakeR.png` | `NomCarBrakeR` | `16×20` | `(225, 268)` | `(227, 278)` | `(+2, +10)` |
| `NomCarBrakeR_RO.png` | `NomCarBrakeR_RO` | `16×20` | `(225, 268)` | `(227, 278)` | `(+2, +10)` |
| `NomCarPosition_DoorClose.png` | `NomCarPosition_DoorClose` | `68×16` | `(171, 270)` | `(171, 284)` | `(0, +14)` |
| `NomCarPositionL_DoorOpen.png` | `NomCarPositionL_DoorOpen` | `12×16` | `(171, 270)` | `(168, 284)` | `(-3, +14)` |
| `NomCarPositionR_DoorOpen.png` | `NomCarPositionR_DoorOpen` | `8×16` | `(231, 270)` | `(231, 284)` | `(0, +14)` |
| `NomCarPositionM_DoorOpen.png` | `NomCarPositionM_DoorOpen` | `68×16` | `(171, 270)` | `(171, 284)` | `(0, +14)` |
| `NomCarTurnLeft.png` | `NomCarTurnLeft` | `19×67` | `(166, 222)` | `(162, 233)` | `(-4, +11)` |
| `NomCarTurnLeft_DoorOpen.png` | `NomCarTurnLeft_DoorOpen` | `24×72` | `(161, 217)` | `(159, 228)` | `(-2, +11)` |
| `NomCarTurnRight_FCRC.png` | `NomCarTurnRight_FCRC` | `20×67` | `(224, 222)` | `(228, 233)` | `(+4, +11)` |
| `NomCarTurnRight_FCRO.png` | `NomCarTurnRight_FCRO` | `18×67` | `(226, 222)` | `(228, 233)` | `(+2, +11)` |
| `NomCarTurnRight_FORC.png` | `NomCarTurnRight_FORC` | `27×72` | `(224, 217)` | `(226, 228)` | `(+2, +11)` |
| `NomCarTurnRight_FORO.png` | `NomCarTurnRight_FORO` | `25×72` | `(226, 217)` | `(228, 228)` | `(+2, +11)` |
| `NomCarHighBeam.png` | `NomCarHighBeam` | `110×67` | `(151, 155)` | `(151, 149)` | `(0, -6)` |
| `NomCarLowBeam.png` | `NomCarLowBeam` | `106×75` | `(151, 155)` | `(151, 155)` | `(0, 0)` |
| `NomCarAmbient.png` | `NomCarAmbient` | `78×20` | `(165, 265)` | `(165, 265)` | `(0, 0)` |

---

## 3. 常用避坑提示
- 车模文件名后缀含义：`C` = Closed（关门），`O` = Open（开门）；`FCRC` = 前关后关，`FCRO` = 前关后开，`FORC` = 前开后关，`FORO` = 前开后开。
- 手机控台 `/api/assets/spec` 可直接返回本规格的 JSON，方便制作主题套装时对照核验。
- 自定义壁纸若上传到手机控台：固件 **v3.9+** 支持通过 `sub 26` 实时热推预览到仪表内存（`1280×480` 自动回退 `640×240`），但**断电重启不落盘**；满意后**建议在「③ 刷写」重新打包刷写固定到仪表 ROMA 分区**。
