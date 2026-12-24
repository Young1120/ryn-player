# Ryn Player

**Ryn Player，让播放更简单。**

Ryn Player — a clean IPTV player. 简洁清新的 Android IPTV 直播播放器，电视版与手机版两个独立应用，版本号同步。

> Ryn Player 只是一个播放器：它不提供、不存储、不分发任何直播频道或影视内容。频道列表来自用户添加的 M3U/TXT 订阅地址，播放内容来自订阅源指向的第三方服务器。

## 功能特性

- **电视版**（`com.ryn.tv`）：确认键纯选台面板（分组 | 频道 | 节目预览，分组栏不跳栏、→ 进频道栏）；播放中按 ↓ 呼出底部快捷工具条（节目指南/收藏/回切/刷新/比例/静音/切线路/设置/更多，即时生效不离开画面）；←→ 换台
- **手机版**（`com.ryn.app`）：单屏结构（播放区 + 频道/节目单/收藏/设置），全屏播放、手势调亮度音量、画中画
- 多订阅源聚合、同名频道多线路合并；添加方式：手动输入、扫码推送（手机扫码粘贴地址，临时页面 5 分钟自动关闭）、本地文件导入（m3u/txt）
- 自动切换线路：起播超时（10 秒）、持续卡顿（缓冲 8 秒或 30 秒内反复缓冲 3 次）自动换下一线路，先同线路重连一次；稳定播放 30 秒记住好线路，下次优先使用；可在设置「播放」关闭
- EPG 节目单（自动采用订阅 m3u 的 x-tvg-url，手动填写优先；本地缓存，断网也能看）、台标、频道搜索、收藏、最近观看
- 音轨/字幕切换（按频道记住选择）
- EPG 网格指南（频道 × 时间，日期切换、当前时间线；TV 播放工具条「节目指南」，手机节目单列表/网格切换）
- 节目搜索（搜节目名定位频道，正在播直接播放、已播可回看）
- 回看 catch-up（m3u catchup 属性，节目单已播节目可回看，返回直播一键切换）
- 频道隐藏/恢复、收藏排序、频道排序（默认/名称/收藏优先）
- 更新检查（设置「关于」手动检查，可选启动自动检查，默认关；先读仓库 version.json 的 jsDelivr 国内镜像、再兜底 GitHub Releases，国内网络可用；只跳转下载页不自动安装。仓库 https://github.com/Young1120/ryn-player）
- 本地备份/恢复：订阅、收藏、设置导出为 JSON 文件，换机可恢复
- 自定义 User-Agent / Referer（全局与频道级）
- 权限极简：仅联网与网络状态；不收集用户数据，无广告与统计 SDK
- 不执行订阅中的脚本频道（`javascript://` 自动跳过）；无常驻网页面板（扫码添加为限时一次性推送页，用完即关）、无云同步、无脚本引擎

## 截图

（待补：真机截图，电视版选台面板与播放工具条 / 手机版单屏与全屏）

## 系统要求

- Android 6.0（API 23）及以上
- 电视版适用于 Android TV / 电视盒子；手机版适用于安卓手机

## 使用说明

本应用不内置任何订阅源。首次打开时频道列表为空，请在「设置 → 订阅源」中添加自己的 M3U/TXT 订阅地址（格式示例：`https://example.com/iptv.m3u`），保存并刷新后即可观看；可添加多个订阅源并随时停用或删除。EPG 节目单地址默认自动采用订阅 m3u 头的 x-tvg-url/url-tvg，也可在设置中手动填写（手动优先，清空则回到自动；格式示例：`https://example.com/epg.xml`）。

4K/超高清频道需要足够的网络带宽（建议 25Mbps 以上）与设备解码能力；卡顿时请切换高清线路。频道名称中的画质标注来自订阅源，不代表实际播放分辨率。

不支持 RTMP、UDP 组播源，遇到时会自动切换到同频道的下一条线路。

MP2 音频（MPEG-1/2 Layer II）：多数设备没有 MP2 系统解码器，工程内已接
Media3 FFmpeg 软解扩展（`libraries/decoder-ffmpeg`，只开 `mp3` 解码器，
覆盖 MP1/MP2/MP3），设备解码器优先、软解只兜底；AC3/DTS 等仍需切线。
FFmpeg 原生库须按 `libraries/decoder-ffmpeg/BUILD-MP3.md` 另行编译
（FFmpeg 6.0，LGPL，见同目录 `FFMPEG-合规说明.md`），没编时 MP2 仍
无声并可能自动切线，不影响其他功能与出包。

## 从源码构建

需要 JDK 17 与 Android SDK（platform 35、build-tools 35.0.0）：

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew assembleTvRelease assemblePhoneRelease
```

双 flavor 共享源码，靠 `AppFlavor.IS_TV` 分发界面；minSdk 23，targetSdk 35，通用包同时包含 armeabi-v7a 与 arm64-v8a。

release 签名自备：把 `ryn-signing.properties`（含 `storeFile` / `storePassword` / `keyAlias` / `keyPassword`）放到工程目录之外的 `../hidden_files/`；没有该文件时 release 包不签名。签名文件与密钥切勿提交到仓库（`.gitignore` 已覆盖 `local.properties`、`*.keystore`、`signing.properties`、`ryn-signing.properties`）。

## 发版流程（维护者）

1. 双端同步升版（versionCode/versionName、`AppState.CURRENT_VERSION`、设置关于页版本号一致），构建 TV/手机两个 release APK 并核对签名与 SHA-256。
2. 同步更新仓库根目录 `version.json`（`version`、`name`、`notes`、`url`）——更新检查先读它的 jsDelivr 镜像（`cdn.jsdelivr.net/gh/Young1120/ryn-player@main/version.json`），漏改会导致用户查不到新版。
3. 提交推送后，在 GitHub 建 Release（tag 如 `v0.5.8`），上传双端 APK，发布说明与 `version.json` 的 notes 保持一致。

## 隐私说明

本应用不收集、不上传任何个人信息，不含广告与统计 SDK。订阅地址、收藏、观看记录仅保存在设备本地。报错日志（崩溃与关键错误）同样只保存在设备本地、不会自动上传，导出前已脱敏（订阅地址只保留域名），是否分享由你决定。播放时，直播源服务器会看到你的 IP 地址与所观看的频道，这是网络播放的正常行为；使用明文 HTTP 源时，同一网络内可被监听，请自行评估风险。

## 版权声明

Ryn Player 的源代码版权归其作者所有，按所附开源许可证授权使用（见仓库中的 LICENSE 文件）。

本应用中使用的第三方开源组件（包括但不限于 AndroidX、Jetpack Compose、Media3 ExoPlayer、FFmpeg）版权归其各自权利人所有，遵循其各自的开源许可证（主要为 Apache License 2.0；FFmpeg 音频解码库遵循 GNU Lesser General Public License v2.1，许可证文本见 FFmpeg 官网）。

「Ryn Player」名称与图标为本项目标识，未经许可不得用于冒充本项目的分发版本。频道名称、台标及节目内容涉及的商标与版权归其各自权利人所有，本项目与任何电视台、内容提供商无隶属或合作关系。

## 免责声明

1. 本软件仅为媒体播放工具，不提供、不存储、不分发任何直播或点播内容，也不内置任何订阅地址。频道列表与播放内容全部来自用户自行添加的订阅源，其内容、可用性与合法性由订阅源维护者与内容提供方负责，本项目不对其作任何保证。
2. 用户自行添加的订阅源及其播放内容，由用户自行判断其来源与合法性，并承担相应责任。请仅播放你有权观看的内容，遵守所在国家或地区的法律法规。
3. 本软件不提供绕过付费墙、DRM 或其他技术保护措施的功能；订阅中包含的脚本频道会被自动跳过、不予执行。
4. 本软件按「现状」提供，不作任何明示或暗示的担保，包括但不限于适销性、特定用途适用性与不侵权的担保。因使用或无法使用本软件造成的任何直接或间接损失（包括流量费用、设备问题、数据丢失），作者不承担责任。
5. 直播源的可用性、画质与节目单准确性取决于第三方服务器，可能随时变更或失效，与本软件无关。
6. 如权利人认为本项目仓库中的内容侵犯其合法权益，请通过仓库 Issue 或作者联系方式告知，我们将在核实后及时处理。

## 许可证

本项目采用 GNU General Public License v3.0（GPL-3.0）开源。你可以使用、复制、修改与分发本软件；分发本软件或其衍生作品时，须以相同许可证（GPL-3.0）开源，并保留版权声明与许可证文本。完整许可证文本见仓库 LICENSE 文件。软件按「现状」提供，不附带任何担保。
