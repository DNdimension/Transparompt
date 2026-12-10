# Transparompt

Transparompt 是一个 Android 悬浮提词器：把台词以透明悬浮窗的形式显示在任意应用之上，既可以手动上下滑动，也可以按设定的速度自动下滑。

## 功能

- **透明悬浮提词窗**：显示在相机、直播、会议等任意应用上层，背景透明度可调。
- **悬浮输入**：悬浮窗内的铅笔按钮会打开一个悬浮编辑框，可随时修改台词；主界面也可以直接输入或粘贴多行内容。
- **手动 / 自动下滑**：
  - 在悬浮窗文字区域上下滑动即可手动滚动；
  - 点击播放按钮自动下滑，再次点击暂停；
  - 手动触摸时会自动暂停，松手约 1.2 秒后继续。
- **样式设置**：字号（14–80 sp）、文字颜色（预设色板 + 自定义 HSV 取色）、悬浮窗背景透明度。
- **镜像模式**：文字水平翻转，适配提词器玻璃反光阅读。
- **可拖动窗口**：拖动悬浮窗左上角的九点把手移动位置，位置会被记住。
- **启动即收起**：启动悬浮窗后自动把应用切到后台，直接切换到目标应用即可使用。
- **前台服务**：通过常驻通知保证悬浮窗在切到其他应用后持续运行，通知栏可一键停止。

## 使用方式

1. 在主界面输入或粘贴台词。
2. 调整字号、文字颜色、背景透明度、自动下滑速度和镜像开关。
3. 点击「启动悬浮提词」，首次使用需要：
   - 授予「显示在其他应用上层 / 悬浮窗」权限；
   - Android 13 及以上会请求通知权限（用于前台服务通知，拒绝也不影响提词）。
4. 应用自动收起到后台，悬浮提词窗出现在屏幕上，切换到相机或其他应用即可使用。
5. 在悬浮窗中：
   - 左上角把手：拖动窗口；
   - ▶ / ⏸：开始或暂停自动下滑；
   - 铅笔：打开悬浮编辑框修改内容；
   - ×：关闭悬浮窗并停止服务。

## 项目结构

```
app/src/main/
├── AndroidManifest.xml
├── java/com/example/transparompt/
│   ├── MainActivity.kt          # 设置界面、权限流程
│   ├── TeleprompterService.kt   # 悬浮窗、滚动、悬浮编辑框、前台服务
│   └── AppSettings.kt           # SharedPreferences 配置（实时同步到悬浮窗）
└── res/
    ├── layout/activity_main.xml
    ├── values/strings.xml / colors.xml / themes.xml
    └── drawable/                # 图标
```

## 构建

环境：JDK 21、Android SDK Platform 37.1（项目使用 compileSdk 37.1 / targetSdk 36 / minSdk 24）。

```bash
# Windows
gradlew.bat assembleDebug

# macOS / Linux
./gradlew assembleDebug
```

生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

如果命令行构建时 Gradle 找不到 JDK 21，可临时指定 Android Studio 自带的 JBR：

```bash
# Windows (Git Bash)
JAVA_HOME="C:/Program Files/Android/Android Studio/jbr" ./gradlew.bat assembleDebug
```

也可以直接用 Android Studio 打开项目并运行。

## 说明

- 悬浮窗使用 `TYPE_APPLICATION_OVERLAY`，必须获得系统悬浮窗权限。
- 为保证切到其他应用后不被系统回收，悬浮窗运行在 `specialUse` 类型的前台服务中。
- 所有设置（字号、颜色、透明度、速度、镜像、位置、内容）通过 `SharedPreferences` 持久化；字号、颜色、透明度、速度、镜像在悬浮窗运行中修改会立即生效，内容可在悬浮窗内点击铅笔随时编辑。
