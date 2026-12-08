# 答案之书

面向华为 MatePad Paper 的 Android 手写问答应用:用 M‑Pencil 写下问题,视觉模型转写笔迹,回答模型生成一句简短的答案。

**当前状态:UI 已按 Potion Craft 的莎草纸美术风格重写**(橄榄绿暗纹壁纸、编织纹边框、莎草纸页面、铜版雕刻插画),
含主页手写问答、摊开的历史书页、设置三页;随包字体为霞鹜文楷(SIL OFL 1.1,许可见 `app/src/main/assets/licenses`)。
核心逻辑(设置/历史存储、OpenAI 兼容客户端、提问流程)、墨屏刷新控制和设备诊断页保持不变。
技术约束(墨屏、固件协议、API、数据安全)见 [docs/功能说明.md](docs/功能说明.md)。
诊断页可用 `adb shell am start -n com.oracle.probe/com.oracle.probe.ProbeActivity` 打开,也可从设置页进入。

## 构建和配置

1. 安装 JDK 25（本项目使用 25.0.4.1 验证）、Android SDK Platform 37 和 Build Tools 36.0.0。用 Android Studio 打开项目，或设置 `JAVA_HOME` 和 `ANDROID_HOME`。
2. Windows 执行 `gradlew.bat :app:assembleDebug`，macOS/Linux 执行 `./gradlew :app:assembleDebug`。APK 位于 `app/build/outputs/apk/debug/`。
3. UI 重写后,在应用「设置」中填写 API 地址、模型名和 Key。转写模型必须接受图片。不要将凭据写入源码或提交本机 `local.properties`。

本仓库仅包含应用与构建源码,不包含设备日志、实笔数据或测试 APK。随包字体必须附带其许可文本(如 SIL OFL)。

各模块职责、依赖方向和设备约束记录在 [docs/功能说明.md](docs/功能说明.md),改代码前先读它和源码注释。
