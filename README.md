# 答案之书

面向华为 MatePad Paper 的 Android 手写问答应用。用 M‑Pencil 写下问题，视觉模型转写笔迹，回答模型生成一句简短的答案，再逐字渐显。支持深浅主题、问答历史，以及自定义 OpenAI 兼容 API 端点；转写和回答可以使用一个模型，也可以分开配置。

在已验证机型 HMW-W09 上，「只认笔」和「手写笔直通」同时开启时使用华为原生直写：浅色黑墨、深色白墨。其他设备或开启手指输入时使用普通 Android 画布。深色原生路径已通过设备软件预检，实际跟手和抬笔刷新仍须使用实笔确认。

## 构建和配置

1. 安装 JDK 25（本项目使用 25.0.4.1 验证）、Android SDK Platform 37 和 Build Tools 36.0.0。用 Android Studio 打开项目，或设置 `JAVA_HOME` 和 `ANDROID_HOME`。
2. Windows 执行 `gradlew.bat :app:assembleDebug`，macOS/Linux 执行 `./gradlew :app:assembleDebug`。APK 位于 `app/build/outputs/apk/debug/`。
3. 安装后在应用「设置」中填写 API 地址、模型名和 Key。转写模型必须接受图片。不要将凭据写入源码或提交本机 `local.properties`。

本仓库仅包含应用与构建源码，不包含设备日志、实笔数据或测试 APK。随应用分发的霞鹜文楷 Lite 字体使用 [SIL OFL 1.1](app/src/main/assets/fonts/OFL.txt)。
