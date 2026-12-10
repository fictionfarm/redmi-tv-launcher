# redmi-tv-launcher

给 Redmi 电视 MiTV-ASTR0（HyperOS 3，Android 14）重做的主屏幕，由开源项目
[cleanyourtv](https://github.com/Gathin23/cleanyourtv) 的桌面改出来，改动都在 `launcher/` 里。

A home screen for the Redmi TV MiTV-ASTR0 (HyperOS 3, Android 14), built on the cleanyourtv launcher.
Unofficial; the notes below are in Chinese.

> 个人项目，不是小米、Redmi 的官方软件，也不是 cleanyourtv 的官方版本。只在一台 MiTV-ASTR0 上测过，别的型号没有验证。
> 没有现成的安装包，需要自己编译。

## 有什么

- **照片主页**：全屏照片做背景，定时轮换。第一排图标选中时放大浮起；按下键进应用列表时，右上角的卡片和左上角的状态栏一起淡出。
- **时间天气卡**：右上角一张玻璃卡片，显示日期、时间、天气、全天温度曲线和 PM2.5。
- **状态栏**：左上角显示网络和 HDMI 设备的连接状态，只在主页显示。
- **玻璃质感**：卡片和面板是半透明的玻璃，材质、边缘和动效可以在设置里换。
- **设置页**：外观、应用、画面与声音、网络、输入源、遥控器与设备、屏保与电源、系统。背光、色温这类设置直接改电视本身。
- **控制中心**：长按主页键，在右上角打开：输入源、声音、画面模式、网络、屏保、睡眠和睡眠定时。要用到桌面的遥控键助手（无障碍服务）；有它时，看 HDMI 也能打开，画面和声音不会断。
- **航拍屏保**：主页闲置一段时间后，播放你放进电视的视频。
- **从电视里添加照片和视频**：设置 › 外观 › 壁纸，最后一张「从电视存储添加」；设置 › 屏保与电源 › 屏保视频。列出电视存储和
  U 盘里的照片、视频，按确认键加入，再按一次移出。桌面会复制一份到主题文件夹（照片缩到 1080p，按拍摄方向转正；视频原样复制），
  拔掉 U 盘也能用，原文件不动。加进来的照片不分时段，「跟随时间」的每个时段都会轮到。
- **字体和音效**：文字用电视自带的 MiSans；移动和打开有自己的提示音，跟着电视的按键音开关。
- **方向键不重复**：小米系统在一些视频应用里会短暂冻结后台进程，方向键会连按好几下。列在 `pause_key_filter_apps` 里的应用在前台时，助手暂停拦截按键。

这些外观选项在默认配置里都保持 cleanyourtv 原版的样子，要在主题里打开。

## 编译和安装

需要 JDK 17 和 Android SDK（platform 34），电视要打开 ADB 调试，并和电脑在同一个局域网。

在 `launcher/` 里编译：

    ./gradlew assembleRelease -PlauncherApplicationId=com.ts.launcher

小米电视只让白名单里的包名当主页。`com.ts.launcher` 在白名单里，但它是另一个应用的包名。装之前先运行
`adb shell pm path com.ts.launcher`：如果有输出，说明电视上已经装着那个应用，就别装了。

第一次安装、设成主页的步骤，见 cleanyourtv 给这款电视写的说明
[examples/xiaomi-mitv-astr0](examples/xiaomi-mitv-astr0/README.md)。要先确认新桌面已经是主页，再停用小米原来的桌面；
顺序反了，电视会黑屏。

以后更新，安装前后各按一次主页键（安装时桌面会被关掉，不按的话可能停在别的应用上）：

    adb shell input keyevent KEYCODE_HOME
    adb install -r app/build/outputs/apk/release/app-release.apk
    adb shell input keyevent KEYCODE_HOME

## 主题

[`themes/redmi-astr0/config.json`](themes/redmi-astr0/config.json) 是我电视上用的主题，去掉了照片列表。照片不在仓库里，要自己放：

- 在主题文件夹里建 `wallpapers/`，放 JPEG 照片，1920×1080 就够（桌面按 1080p 渲染）。
- 想显示每张照片的地点，把 `wallpaper_captions` 改成 `true`，再在 `wallpapers/captions.txt` 里一行写一张：`文件名<Tab>地点`。

推到电视上（在主题文件夹里运行）：

    adb shell mkdir -p /data/local/tmp/theme
    for f in config.json wallpapers/*; do
      b=$(basename "$f")
      adb push "$f" "/data/local/tmp/theme/$b"
      adb shell "content write --uri content://com.ts.launcher.theme/$f < /data/local/tmp/theme/$b"
    done

推完重装一次 APK（同上），桌面重启时会读进新主题。别用 `am force-stop` 关桌面，那样会把遥控键助手也关掉。

照片和视频也可以不走主题：拷进电视存储或插上 U 盘，在设置里添加（见上）。用 `adb push` 放进电视存储的文件，要让系统扫描一次
才会出现在列表里：

    adb shell content call --uri content://media/ --method scan_volume --arg external_primary

新加的键（`home_inset`、`weather_position`、`photo_home`、`liquid_glass`、`settings_hub`、`ui_font`、`ui_sounds`、
`pause_key_filter_apps` 等）的说明写在 [`config.xml`](launcher/app/src/main/res/values/config.xml) 的注释里。

## 联网和隐私

桌面只为天气联网：把所在城市的经纬度发给 [Open-Meteo](https://open-meteo.com/)，取天气和 PM2.5。不收集、不上传别的数据。

读取照片和视频的权限只给设置里的「从电视存储添加」和「屏保视频」用，第一次打开这两页时系统会问；不用这个功能，可以不给。

## 许可和来源

- 代码沿用 cleanyourtv 的 [MIT 许可](LICENSE)，原作者的版权声明保留在里面。
- 天气数据来自 [Open-Meteo](https://open-meteo.com/)，数据按 CC BY 4.0 许可；它的免费接口只给非商业用途。
- MiSans 是小米的字体，桌面读的是电视里自带的那份，仓库和安装包里都没有。
- 新加的图标是为这个桌面画的，提示音是合成的。

仓库里 `launcher/` 以外的部分（清理电视的工具、各型号的清单、文档、插件）都是 cleanyourtv 原有的内容，用法见
[原项目](https://github.com/Gathin23/cleanyourtv)。
