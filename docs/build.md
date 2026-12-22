# 构建和验证

## 本次复核结果

| 部分 | 结果 |
| --- | --- |
| Android | 已构建调试 APK。39 个测试类共 339 项单元测试通过 |
| ESP32-S3 | 使用 ESP-IDF 5.4 编译通过，应用镜像大小为 5,364,784 字节 |
| 终端交互 | 触摸手势测试 27 项全部通过，LVGL 渲染了 6 张 800 × 480 的示例界面 |

本次在 Windows 上运行。Gradle 的测试进程未能加载启动类，改用 JUnitCore 直接运行 Gradle 编译出的测试类，沿用相同的依赖。上述结果来自电脑上的构建和测试，未重新烧录设备、连接手机或试装外壳。

## Android

采用 Kotlin、Jetpack Compose、Room、Gradle 9.2.1 和 Android SDK 36.1。使用 Android Studio 打开 [android](../android)，在本机设置 SDK 路径并选用 JDK 21。可在工程目录执行以下命令。

~~~powershell
.\gradlew.bat testDebugUnitTest assembleDebug
~~~

macOS 和 Linux 可执行 `sh gradlew testDebugUnitTest assembleDebug`。调试包输出到 `app/build/outputs/apk/debug/`。手机安装和 BLE 联调需要独立的设备测试。

## ESP32-S3

使用 ESP-IDF 5.4。激活开发环境后，进入 [firmware](../firmware)。Windows 建议把项目放在纯英文短路径下。

~~~powershell
idf.py --no-ccache build
~~~

工程保留 SDK 配置和分区表，构建命令只生成文件。所用 LVGL 8.3.10 源码的许可信息见 [LICENCE.txt](../firmware/components/lvgl/LICENCE.txt)。

## 在电脑上验证终端逻辑

主机测试使用 Python 3、Zig 0.16.0 的 C 编译器和工程中的 C 源码。将 Zig 加入 PATH，设置 IDF_PATH 指向 ESP-IDF 5.4 根目录，归档用例需要其中的 cJSON 源码。从 firmware 目录执行以下命令。

~~~powershell
python tools/test_star_timer.py --host
python tools/test_board_sd.py --host
python tools/test_star_archive.py --host
python tools/test_star_animation.py --host
python tools/test_task_row_gestures_host.py
python tools/render_ui_host.py
~~~

这些步骤覆盖计时、暂停、存储、完成事件、TF 归档、触摸手势和界面渲染。测试使用模拟数据，无需连接串口。终端上的实际触摸和继电器动作仍需在对应硬件上核对。
