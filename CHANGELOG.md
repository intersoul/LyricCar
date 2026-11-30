# 更新日志

## v2.6.3（2026-11-30）

这一版没有新玩法，修的是两个「用起来别扭」的地方，外加一个很多人问过的封面问题。

### 修复

- **选背景图选不出来**：BYD 的文件管理器回传的图片地址不带读权限，App 一读就抛
  `SecurityException: Permission Denial ... requires that you obtain access using ACTION_OPEN_DOCUMENT`。
  现在会按「授权成功率」依次尝试系统文档选择器、通用打开方式、图库，前一个拿到的地址读不了就自动换下一个；
  也可以在图库 / 文件管理器里选「分享 → LyricCar」把图片直接送进来。
- **重装后读不到播放器**：覆盖安装会清掉通知使用权，界面只会显示「先开一个系统权限」。重新授予后，在空界面点「重新检测」即可恢复采集，不用重启 App。

### 新增

- **没有封面时自动生成一张**：车机的蓝牙栈不实现 AVRCP 封面传输（下面有调查结论），所以没有专辑图时，
  用「歌手 / 专辑」算一个稳定的色相做渐变底，压上首字母 —— 中文取首字（环球新知 → 环），
  英文取前两个词的首字母（Michael Jackson → MJ），同一首歌永远同一个颜色。有真封面时照常显示真图，
  全程**不联网、不申请权限**。

### 调查：为什么蓝牙不显示专辑封面

见 #issue 讨论与实测：

- 应用层：MediaSession 里只有 7 个字段（`ARTIST / NUM_TRACKS / DURATION / TRACK_NUMBER / ALBUM / GENRE / TITLE`），
  没有 `ART` / `ALBUM_ART` / `ALBUM_ART_URI`；
- 系统日志：AVRCP 控制器只在读 AV/C 属性，全程没有 BIP/OBEX 图像传输（日志里的 `[BIP]` 是 MTK 网络接口的 netlink）；
- 拆包：`/system/app/MtkBluetooth` 的 vdex 里 `Avrcp*` 类齐全，但 `BipClient` / `BipServer` / `GetImageProperties` /
  `7163DD54`（AVRCP 1.6 封面用的 BIP UUID）命中数为 0。

结论：**协议支持，但这套蓝牙栈没实现封面这一半**；就算实现了，图片也只存在于 system uid 进程内，
Android 没有公开 API 交给普通应用。所以这里改用「离线生成封面」兜底。

### 其它

- 版本号 `versionCode 15 / versionName 2.6.3`。

---

## v2.6.2（2026-11-08）

- 悬浮歌词固定窗口宽度（30%~95%），长句在窗口内换行，窗口不再随歌词长短左右跳；
- 悬浮歌词文字黑边描边（无 / 细 / 粗），压在浅色导航地图上也清楚。

## v2.6.1（2026-11-06）

- 外观跟随系统深浅色（监听车机 `ui_night_mode`，比亚迪会吞掉非白名单 App 的 uimode 变更）；
- 歌词长句按宽度换行，不再截断；
- 悬浮歌词（桌面歌词）首版。
