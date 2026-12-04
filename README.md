# FlowTranslate

[English](README.en.md) · [MIT 许可证](LICENSE) · [隐私](PRIVACY.md) · [第三方声明](THIRD_PARTY_NOTICES.md)

FlowTranslate 是 Android 11 及以上的开源区域翻译工具。点悬浮球，框选屏幕上的文字，在底部面板读完译文。支持简体中文、英语、日语、俄语和法语互译。核心功能无需账号或订阅。

## 功能

- 手动框选、调整选区、OCR 原文复核、双语阅读和复制译文。
- 下载语言模型后可离线翻译。可自配兼容接口进行 AI 精译，每次发送选区文字前都会确认。
- 支持系统、浅色和深色主题，以及可调的字号、面板和悬浮球。

## 使用

1. 在 GitHub 仓库的 Releases 中选择适合设备的 APK，大多数手机使用 `arm64-v8a`。更新时使用相同签名的安装包。
2. 在「设置 → 翻译引擎与语言模型」下载所需模型，然后返回主页点「开始区域翻译」。首次使用时开启无障碍服务。俄语图片识别需要另外下载俄语 OCR 模型。
3. 单击悬浮球，拖动框选文字。可移动选区或拖动四角调整。点「翻译」确认。
4. OCR 回退时可先核对或编辑原文。完成后展开底部译文面板，也可以复制译文、切换语言或重新选区。

关闭主界面会保留会话。在主页点「暂停区域翻译」会隐藏悬浮球，再点「开始区域翻译」会恢复悬浮球。暂停和结束会话均会保留系统无障碍授权。系统强停或厂商清理后台后，先打开 FlowTranslate 检查状态。系统授权已撤销时才需要重新开启。

应用优先读取选区的无障碍文字，必要时使用无障碍服务的一次性截图能力并裁剪后做 OCR。设备上首次下载模型需要联网，离线译文由 Google Translate 通过 ML Kit 提供。两种非英语语言会经英语中转。AI 精译适用接口提供方的费用及隐私规则。[Google ML Kit 翻译说明](https://developers.google.com/ml-kit/language/translation)

## 构建与测试

使用 JDK 17、Android SDK Platform 36 和 Build Tools 35.0.0：

~~~powershell
cd android
.\gradlew.bat assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug
~~~

Linux 和 macOS 使用 `sh ./gradlew` 执行相同任务。APK 位于 `android/app/build/outputs/apk/debug`。首次构建需要联网获取依赖。自行构建和 GitHub Actions 生成的调试 APK 使用构建环境的签名，更新时需核对是否与已安装版本匹配。Windows 上的 Gradle 测试进程若因中文路径无法加载 GradleWorkerMain，请使用英文构建路径或临时盘符。

主机测试覆盖实际选区控件交互、布局、系统授权状态回读、段落切分和原样保留代码。真机安装对应 APK 和 android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk，可运行下列检查：

~~~powershell
adb shell am instrument -w -e phase models org.flowtranslate.test/org.flowtranslate.EngineChecks
adb shell am instrument -w -e phase offline org.flowtranslate.test/org.flowtranslate.EngineChecks
adb shell am instrument -w -e phase quality org.flowtranslate.test/org.flowtranslate.EngineChecks
~~~

先联网准备模型，再断网运行 offline 和 quality。前者检查五语 OCR 与 20 个离线方向。后者在同一模型上输出旧版碎片式输入和新版段落式输入的真实译文，用 shared/quality-samples.json 的参考译文核对否定、条件、指代、术语与保留项。真机界面验收还需检查横竖屏选区、锁屏恢复及机型后台策略。

## 图标

[512 × 512 PNG](branding/flowtranslate-icon.png) · [可编辑 SVG](branding/flowtranslate-icon.svg)
