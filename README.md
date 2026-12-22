# ScreenKeeper 息屏守护

用 Shizuku 提供的 ADB 权限，把手机物理显示面板关掉，同时让指定应用继续在前台运行。

不是黑色遮罩，是真的关面板 —— 和 scrcpy 的 `--turn-screen-off` 同一套机制。

## 原理

```
App ──Shizuku binder──> IShizukuService.newProcess
                          │
                          ▼
                    app_process (shell uid=2000)
                          │
                          ▼
              SurfaceControl.setDisplayPowerMode(token, POWER_MODE_OFF)
```

关的是 SurfaceFlinger 层的显示电源，不是 `PowerManager` 的系统睡眠。所以：

- 面板不发光、不耗电、不烧屏
- 系统仍是 Awake，应用保持 resumed
- 输入注入照常，脚本/连点器都能用

取 display token 按版本分两条路：

- Android 10~13：`SurfaceControl.getPhysicalDisplayIds` / `getPhysicalDisplayToken`
- Android 14+：通过 `ClassLoaderFactory` 从 `SYSTEMSERVERCLASSPATH` 加载
  `com.android.server.display.DisplayControl`，再调同名静态方法

## 功能

- 真·面板断电，不是假黑屏
- 目标应用保活（Doze 白名单 / appops / standby bucket）
- 本 App 自保活，防止前台服务被杀
- 目标掉后台自动拉回前台
- 息屏时长可自定义，支持无限制
- 按电源键退出，并自动撤销全部保活
- 运行日志导出到 `Download/`

## 使用

1. 安装 APK
2. 手机上 Shizuku 已启动服务
3. 首次打开走引导页，按顺序给权限
4. 选目标应用 → 点「开始息屏保活」

退出方式：按电源键 / 底栏进主页点停止 / 从最近任务划掉。

## 构建

```bash
bash build-server.sh   # 编译 app_process 端 dex → app/assets/keeper-server.jar
bash build.sh          # 编译 + 对齐 + 签名 → build/ScreenKeeper.apk
```

需要 Android SDK（build-tools 35+、platform android-36）和 JDK 17。

`libs/` 下的 Shizuku AAR 需自行下载：

```bash
mvn dependency:get -Dartifact=dev.rikka.shizuku:api:13.1.5
mvn dependency:get -Dartifact=dev.rikka.shizuku:provider:13.1.5
mvn dependency:get -Dartifact=dev.rikka.shizuku:aidl:13.1.5
mvn dependency:get -Dartifact=dev.rikka.shizuku:shared:13.1.5
```

## 致谢

技术方案参考 [scrcpy](https://github.com/Genymobile/scrcpy)（Apache-2.0），ADB 权限由 [Shizuku](https://github.com/RikkaApps/Shizuku)（MIT）提供。
本项目为独立实现，未包含第三方源代码。

## 许可

[PolyForm Noncommercial 1.0.0](LICENSE)

可自由使用、修改、分发，**不得用于商业用途**，须保留版权声明。

## 获取页面启动（2.9）

主页「目标应用」卡片新增 **获取页面启动** 按钮：用无障碍 + 悬浮窗抓取目标应用某个页面的 Activity，之后守护时用 `am start -n 包名/Activity` 精确拉起。

流程：

1. 点「获取页面启动」→ 弹出须知（**仅第一次显示**）
2. 开启无障碍（`KeeperAccessibilityService`）和悬浮窗权限
3. 打开目标应用的目标页面
4. 点屏幕右上角的「抓取当前页面」悬浮按钮
5. 自动记录包名 + Activity，回到应用

`KeeperAccessibilityService` 监听 `TYPE_WINDOW_STATE_CHANGED`，记录当前包名和类名；
悬浮窗只负责显示那个"抓取"按钮（它本身读不到 Activity）。
