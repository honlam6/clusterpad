# SGMW E260S (`HV10260P`) Verified `pkt10` & `pkt11` Signal Map

Every byte offset and bitfield below was verified directly from `analysis/app.asm` and `analysis/app_cluster.bin` (2024 Baojun Yep Plus / E260S AMT630HV100).

## 1. `pkt10` (`0x2207DF78`, 112 bytes LE)

### Warning & Status Tell-Tales (`+0x08` and `+0x0C`, 32-bit LE each)
Verified in `0x2018DCC4..0x2018F580`:

| Word Offset | Bit(s) | OEM Widget | Meaning |
|---|---|---|---|
| `+0x08` | `bit 0` | `ICON_READY` | Vehicle READY |
| `+0x08` | `bit 1` | `ICON_SideMarker` | Position / Side Marker Light |
| `+0x08` | `bit 2` | `ICON_LowBeam` | Low Beam Headlight |
| `+0x08` | `bit 3` | `ICON_HighBeam` | High Beam Headlight |
| `+0x08` | `bit 4` | `ICON_RearFog` | Rear Fog Light |
| `+0x08` | `bit 5` | `ICON_FrontFog` | Front Fog Light |
| `+0x08` | `bit 6` | `ICON_TrunLeft` | Left Turn Indicator |
| `+0x08` | `bit 7` | `ICON_TrunRight` | Right Turn Indicator |
| `+0x08` | `bit 8` | `ICON_DoorOpen` | Any Door Open Indicator |
| `+0x08` | `bit 9` | `ICON_HoodOpen` | Front Hood Open |
| `+0x08` | `bit 10` | `ICON_TrailDoorOpen` | Tailgate / Trunk Open |
| `+0x08` | `bit 11` | `ICON_ChargingLine` | Charging Gun Plugged In |
| `+0x08` | `bit 12` | `ICON_ChargingStatus` | Active Charging |
| `+0x08` | `bit 14` | `ICON_Battery12VFault` | 12V Battery Fault |
| `+0x08` | `bit 15` | `ICON_BatteryHeat` | Battery Heating / Preconditioning |
| `+0x08` | `bit 16` | `ICON_PowerRecycle` | Energy Regeneration Active |
| `+0x08` | `bit 18` | `ICON_BrakeSystem` | Brake System Fault (Red) |
| `+0x08` | `bit 19` | `ICON_BrakeSystemY` | Brake System Warning (Yellow) |
| `+0x08` | `bit 20` | `ICON_EPBWork` | EPB Electronic Parking Brake Engaged |
| `+0x08` | `bit 21` | `ICON_EPBFault` | EPB Fault |
| `+0x08` | `bit 22` | `ICON_AVHWork` | Auto-Hold Active |
| `+0x08` | `bit 23` | `ICON_AVHFault` | Auto-Hold Fault |
| `+0x08` | `bit 24` | `ICON_DrivingPowerLimit` | Power Limit (Turtle Lamp) |
| `+0x08` | `bit 25` | `ICON_VehicleInsulatedFalut` | HV Insulation Fault |
| `+0x08` | `bit 26` | `ICON_EVP` | Electric Vacuum Pump Fault |
| `+0x08` | `bit 27` | `ICON_EPSFault` | EPS Power Steering Fault |
| `+0x08` | `bit 28` | `ICON_TirePressure` | TPMS Warning Lamp |
| `+0x08` | `bit 29` | `ICON_ABS` | ABS Fault |
| `+0x08` | `bit 30` | `ICON_BrakeSystem` (alt) | EBD / Brake Fault |
| `+0x0C` | `bit 0` | `ICON_BatteryThermalRunaway` | HV Battery Thermal Runaway (Critical) |
| `+0x0C` | `bit 1` | `ICON_MotorOverHeat` | Motor Overheat |
| `+0x0C` | `bit 2` | `ICON_VehicleFault` | Vehicle System Fault |
| `+0x0C` | `bit 3` | `ICON_AirBag` | Airbag / SRS Fault |
| `+0x0C` | `bit 4` | `ICON_SeatBelt` | Driver Seatbelt Unbuckled |
| `+0x0C` | `bit 5` | `ICON_SeatBelt2` | Passenger Seatbelt Unbuckled |
| `+0x0C` | `bit 6` | `ICON_Antitheft` | Immobilizer / Anti-Theft |
| `+0x0C` | `bit 8` | `ICON_LAMOff` | Lane Assist / AEB Off |
| `+0x0C` | `bit 9` | `ICON_ESCWork` | ESC/ESP Active |
| `+0x0C` | `bit 10` | `ICON_ESCOff` | ESC/ESP Off |
| `+0x0C` | `bit 11` | `ICON_HV` | HV System Ready / Active |

### 13-Channel Car Model Doors & Lights (`+0x10`, 32-bit LE)
Verified in `0x20195814..0x201965A0`:

| Bit | OEM Layer | Meaning |
|---|---|---|
| `bit 0` | `NomCarDoorLeftF` | Front-Left Door Open |
| `bit 1` | `NomCarDoorRightF` | Front-Right Door Open |
| `bit 2` | `NomCarDoorLeftR` | Rear-Left Door Open |
| `bit 3` | `NomCarDoorRightR` | Rear-Right Door Open |
| `bit 4` | (Hood mirror) | Front Hood Open (also `+0x08` bit 9) |
| `bit 5` | `NomCarDoorTail` | Tailgate Open |
| `bit 6` | `NomCarLowBeam` | Low Beam On |
| `bit 7` | `NomCarHighBeam` | High Beam On |
| `bit 8` | `NomCarTurnLeft` | Left Turn Light On |
| `bit 9` | `NomCarTurnRight` | Right Turn Light On |
| `bit 10` | `NomCarPosition` | Position / DRL Light On |
| `bit 12` | `NomCarRearFog` | Rear Fog Light On |
| `bit 13` | `NomCarBrakeL/R/H` | Brake Lights On |
| `bit 15` | `NomCarReversingLight` | Reversing Light On |

### Core Driving & Powertrain (`+0x14..+0x44`)
- `+0x14` (`u32`): `ODO` (km)
- `+0x18` (`u32`): `Trip` (`0.1 km` units)
- `+0x1C` (`u32`): `bits [15:0]` = Speed (`km/h`), `bits [31:16]` = Motor RPM (`raw - 32768`)
- `+0x20` (`u32`): `bits [14:0]` = Power raw (`0.1 kW` with `+102.0 kW` offset → `(raw - 1020) * 0.1 kW`), `bit 15` = Power invalid flag, `bits [31:16]` = Battery Voltage (`V`)
- `+0x24` (`u32`): `bits [15:0]` = Battery Current (`raw - 1000` A), `bits [31:16]` = Remaining Range (`km`)
- `+0x28` (`u32`): `bits [15:0]` = Charging Remaining Minutes, `bits [23:16]` = `SOC` (`0..100%`)
- `+0x38` (`u32`): `bits [31:24]` = Drive Mode ASCII byte (verified in `DriveMode_EV` @ `0x2018f854`): `'N'=0x4E` 标准 Std, `'E'=0x45` 经济 ECO, `'e'=0x65` 经济+ ECO+, `'S'=0x53` 运动 Sport（旧数字仿真值 0..3 仍兼容）
- `+0x3C` (`u32`): `bits [7:0]` = Gear ASCII (`'P'=0x50`, `'R'=0x52`, `'N'=0x4E`, `'D'=0x44`)
- `+0x40` (`u32`): `bits [4:1]` = `subpage_idx`, `bits [13:6]` = `subpage_total` (EV=3)
- `+0x44` (`u32`): `bits [15:8]` = Charging screen flag (`3` = charging active；v6.1 起需同时满足插枪 `LAMP_CHRG_LINE` 或功率 `< -0.5kW` 才判定充电态，避免驻车误报)

### 4-Wheel TPMS (`+0x48` & `+0x4C`, verified in `0x20193C64..0x20194C00`)
- `+0x48` (`u32`):
  - `bits [2:0]` = LF status (`0=normal`, `1=low`, `2=high`, `3=fault`, `4=alarm`)
  - `bits [5:3]` = RF status
  - `bits [10:8]` = LR status
  - `bits [13:11]` = RR status
  - `bits [23:16]` = LF pressure raw (`pressure_kPa = raw * 138 / 100`; `raw >= 255` invalid)
  - `bits [31:24]` = RF pressure raw
- `+0x4C` (`u32`):
  - `bits [7:0]` = LR pressure raw
  - `bits [15:8]` = RR pressure raw
  - `bits [17:16]` = Multiplexed wheel index for tire temp (`0=LF, 1=LR, 2=RF, 3=RR`)
  - `bits [31:24]` = Tire temp raw (`temp_C = (raw * 65 / 100) - 40`)

### Theme (`+0x68`)
- `+0x68` (`u8`): `bits [5:0] == 1` → Night mode; otherwise Day mode.

## 2. `pkt11` (`0x2207E4AC`, 56 bytes LE)
Verified in `0x2018DA98`:
- `+0x04` (`u8`): Clock valid flag (`!= 0`)
- `+0x08` (`u8`): Clock Hour (`0..23`)
- `+0x09` (`u8`): Clock Minute (`0..59`)
