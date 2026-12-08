# 社团活动 · Android 套壳

用 WebView 把 `campus-club-app` 的网页包成一个可安装的 App。
不引入任何第三方依赖，APK 约 862 KB。

## 前提

电脑上先把服务跑起来：

```powershell
cd "..\campus-club-app"
.\gradlew.bat run
```

## 装到手机（最快）

`dist\campus-club-debug.apk` 已经是构建好的 debug 包，传到手机安装即可。
第一次打开会让你填服务器地址：

```
http://<电脑的局域网 IPv4>:8080
```

查 IP：电脑 cmd 里 `ipconfig`，看「无线局域网适配器 WLAN」下的 IPv4。
手机和电脑要在同一个 Wi-Fi，Windows 防火墙要允许 Java 访问专用网络。

## 自己构建

需要 Android SDK（platform 36 + build-tools 36）：

```powershell
$env:ANDROID_HOME = "C:\Android\sdk"
$env:JAVA_HOME    = "C:\Program Files\Java\jdk-21.0.12.1"
.\gradlew.bat assembleDebug
```

产物：`app\build\outputs\apk\debug\app-debug.apk`

或者用 Android Studio 打开本目录，等 Gradle Sync 完成后点 ▶ Run。

## 改默认服务器地址

首次启动的对话框会记住地址；想改，可以在连不上时的弹窗里点「改地址」，
或者清除应用数据（设置 → 应用 → 社团活动 → 存储 → 清除数据）。

默认值在 `MainActivity.kt` 的 `DEFAULT_URL`，只在第一次弹窗时作为预填内容。

## 结构

```
app/src/main/
├─ AndroidManifest.xml            INTERNET、明文 HTTP、Activity
├─ java/edu/swjtu/clubapp/
│  └─ MainActivity.kt             WebView 全部逻辑（约 190 行）
└─ res/
   ├─ layout/activity_main.xml    WebView + 顶部进度条
   ├─ values/                     标题、配色、主题
   ├─ drawable/、mipmap-anydpi-v26/  自适应图标
```

## 注意

- 这是 debug 包，用公共调试证书签名，**不能直接分发**；正式发布要自己生成 keystore。
- App 里开着 `setWebContentsDebuggingEnabled(true)`，发布前改成 `BuildConfig.DEBUG`。
- 页面走 HTTP 明文，正式部署请上 HTTPS 并去掉 `usesCleartextTraffic`。
- 尚未在真机上运行验证过（构建机没有设备/模拟器），第一次装机的排错顺序见 `../04-Android套壳指南.html`。
