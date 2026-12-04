# 隐私与权限 · Privacy and permissions

FlowTranslate 无账号、广告或自有服务器。无障碍服务只在用户确认选区后读取该区域。需要 OCR 时，系统可能提供窗口或显示屏截图，应用在内存中裁剪选区，再识别其中的文字。应用会避开锁屏、识别到的密码和支付内容以及黑名单应用，并遵守系统截图限制。

会话开启时使用 Android 前台服务保留悬浮入口。关闭主界面会保留会话，暂停或结束会话会移除悬浮层和前台状态，同时保留系统无障碍授权。

仅在用户确认 AI 精译时，应用才向用户配置的 HTTPS 服务发送选区文字、语言及模型名。提供方的隐私和计费条款适用。API Key 和有容量上限的译文缓存通过 Android Keystore 加密，可在设置中删除。

Google ML Kit 在设备上处理翻译和识别输入。其 SDK 可联网下载模型，并按 Google 的说明发送诊断和使用指标。[ML Kit 服务条款](https://developers.google.com/ml-kit/terms) · [ML Kit 数据披露](https://developers.google.com/ml-kit/android-data-disclosure)

## English

FlowTranslate reads the region you confirm using Android Accessibility. For OCR, the system may supply a window or display image. The app crops it in memory before text recognition. The app respects system capture restrictions and avoids locked screens, detected sensitive fields, and blocked apps.

A foreground service supports the user-enabled session. Pausing or ending the session removes the overlay and foreground state while keeping Android accessibility authorization.

AI refinement sends selected text, languages and the configured model after you confirm. Provider terms apply. Android Keystore protects the API key and the bounded translation cache. Both can be cleared from Settings.

ML Kit processes translation and recognition inputs on-device. Its SDK can connect to download models and send diagnostics and usage metrics as described by Google. [ML Kit terms](https://developers.google.com/ml-kit/terms) · [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)
