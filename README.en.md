# FlowTranslate

[简体中文](README.md) · [MIT license](LICENSE) · [Privacy](PRIVACY.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)

FlowTranslate is a manual region translator for Android 11 and newer. It translates between Simplified Chinese, English, Japanese, Russian, and French. Source detection is automatic, and the target defaults to Simplified Chinese.

Choose an APK from Releases, usually `arm64-v8a`. Updates require a compatible signing certificate. Download the desired offline models in app settings, then tap **Start** on the home screen and enable the Android accessibility service if prompted. Tap the floating ball, draw and adjust a region, and confirm. Review and edit OCR text when prompted. The expandable results sheet lets you copy the translation, change languages, or pick another region.

Use **Pause** on the home screen to hide the floating ball and **Start** to restore it. Android accessibility authorization is kept when you pause or end a session. Google Translate powers offline translation through ML Kit. Translation between non-English languages pivots through English. Optional AI refinement sends selected text to your configured endpoint after you confirm.

## Build and test

Use JDK 17, Android SDK Platform 36, and Build Tools 35.0.0.

~~~powershell
cd android
.\gradlew.bat assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug
~~~

Use `sh ./gradlew` on Linux and macOS. The APKs are under `android/app/build/outputs/apk/debug` and use the build environment’s debug signing key. The first build needs network access to resolve dependencies. If a Windows test worker cannot load GradleWorkerMain from a non-ASCII path, use an ASCII checkout or a drive alias. See the [Chinese README](README.md#构建与测试) for the on-device OCR, 20-direction offline translation and quality comparison commands.
