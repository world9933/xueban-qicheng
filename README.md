# 学伴 · 启程

**一台可以放下手机继续用的专注计时器。** 在 Android 端安排复习任务，把清单同步到桌面终端。放下手机后，仍能在触摸屏上选题、计时、暂停和结束。手机重新连接时，再把这一轮的结果带回 App。

### [▶ 观看实机演示 · 1 分 54 秒](https://world9933.github.io/xueban-qicheng/)

[![点击播放团队参赛演示，手机 App 与桌面终端同框](docs/poster.jpg)](https://world9933.github.io/xueban-qicheng/)

团队参赛演示中可以看到手机与终端同步任务、抽屉开合、专注计时和学习记录回传。视频展示的是参赛时的实物，仓库中的 V3 前面板修订仍待试装。

[同步任务 00:38](https://world9933.github.io/xueban-qicheng/#t=38) · [收起手机与计时 01:00](https://world9933.github.io/xueban-qicheng/#t=60) · [查看完成记录 01:33](https://world9933.github.io/xueban-qicheng/#t=93) · [下载 MP4](https://world9933.github.io/xueban-qicheng/demo.mp4)

### 项目资料

[Android 应用](android) · [ESP32-S3 固件](firmware) · [外壳与打印工程](mechanical) · [构建和验证](docs/build.md)

| 桌面终端 · 选中任务 | 专注进行中 |
| :--: | :--: |
| ![星空营地首页与三个示例任务](images/ready.png) | ![专注计时和任务列表](images/focus.png) |

两张界面图使用项目的 LVGL 代码和示例任务在电脑上渲染，分辨率为 800 × 480。

## 一次复习如何在两端接力

<table>
<tr>
<td width="24%" align="center"><img src="images/phone.png" alt="开发阶段 Android 星图界面" width="180"><br><sub>Android 原型的星图页</sub></td>
<td valign="middle">

**安排。** 在 App 里把「复习数学错题」放进清单，通过蓝牙低功耗连接把任务传到终端。终端先暂存新清单，收到提交指令后才切换，避免半份数据覆盖现有任务。

**专注。** 终端独立计时，周期性保存进度。屏幕显示剩余时间和当前任务。继电器只负责输出控制信号，界面不能据此判断盒盖是否锁好。

**回顾。** 手机重新连接后，App 按事件 ID 识别重复记录，等 Room 事务提交成功再发送确认。终端以 NVS 保存事件，另用 TF 卡归档，分别跟踪手机接收和归档进度。

</td>
</tr>
</table>

## 结构设计

| 整机装配预览 | 拆下后盖查看内部 |
| :--: | :--: |
| ![带抽屉的倾斜屏幕机身](images/enclosure.png) | ![机身内部位置关系](images/interior.png) |

外壳给触摸屏、主板和抽屉留出了独立空间。前面板修订时，把四个支撑点移到了屏幕四角附近裸露的 PCB 边缘。四个垫块的接触位置和玻璃齐平程度仍要用实物试装确认。

- 用 **Blender** 检查整机装配，用 **Python 和 CadQuery** 生成前面板与承托垫的参数化几何。
- 通过 **Bambu Studio** 准备拓竹 P1S 打印工程。项目保留了可编辑的 3MF 和 STEP、STL 零件，另附 GLB 整机预览。

[查看前面板 STL](mechanical/front-panel/panel.stl) · [查看承托垫 STL](mechanical/front-panel/support.stl) · [下载整机 GLB](mechanical/assembly-preview.glb)

## 读代码

| 想了解的部分 | 入口 |
| --- | --- |
| 手机与设备怎样连接 | [Android BLE 网关](android/app/src/main/java/com/example/studyrpg/feature/device/AndroidBleDeviceGateway.kt) 和 [固件传输层](firmware/main/ble_transport.c) |
| 断连后如何同步 | [同步协调器](android/app/src/main/java/com/example/studyrpg/feature/device/FocusAccessorySyncCoordinator.kt) 和 [设备同步逻辑](firmware/main/focus_sync.c) |
| 专注如何计时和恢复 | [计时状态处理](firmware/main/focus_runtime_engine.c) 和 [本地存储](firmware/main/focus_storage.c) |
| 任务完成与归档如何测试 | [固件主机测试](firmware/tests/host) 和 [Android 单元测试](android/app/src/test) |

## 版本与范围

本仓库按 2026 年 10 月 8 日的无音频版原型整理，附 V3 四角承托候选结构。手机图来自开发阶段，外壳图来自数字模型。公开版保留源码、示例和可编辑结构工程，手机安装包、设备存档、签名材料和机器执行文件不随仓库分发。

本版本基于开发板。定制 PCB 尚处于预研阶段。现有测试不能代替实物承托、触摸、蓝牙长时间重连和带载锁控的验收。
