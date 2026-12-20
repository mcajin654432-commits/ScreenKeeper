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

display 电源控制的**技术方案**参考了 [scrcpy](https://github.com/Genymobile/scrcpy)（Apache-2.0）。

本项目为独立实现，**未包含 scrcpy 的任何源代码**。反射调用的
`SurfaceControl.setDisplayPowerMode` 等均为 Android framework 公开 API，
不属于任何第三方项目的版权范围。

ADB 权限由 [Shizuku](https://github.com/RikkaApps/Shizuku)（MIT）提供。

## 许可

本项目采用 [PolyForm Noncommercial License 1.0.0](LICENSE)。

### 你可以

- 自由使用、修改、分发本项目
- 用于个人学习、研究、实验、测试、私人娱乐、业余项目
- 用于慈善机构、教育机构、公共研究组织、公共安全/卫生组织、
  环保组织或政府机构（无论资金来源）

### 你不可以

- **将本项目用于任何商业用途**
- 用于预期有商业应用的产品或服务
- 去掉或修改版权声明

### 说明

PolyForm Noncommercial 是专为软件设计的许可证，条款比 Creative Commons
系列更贴合代码场景。它不是 OSI 认可的开源许可证，属于「源码可用」
（source-available）范畴。

## 免责声明

本项目涉及 Android 系统级操作（关闭物理显示面板、修改应用保活设置），
仅供个人学习与自用。使用前请了解相关风险：

- 可能导致屏幕暂时无法点亮（已内置超时保护与电源键退出）
- 会修改 Doze 白名单、appops、standby bucket 等系统设置（退出时会还原）
- 不同厂商 ROM 行为可能不同，未在所有设备上验证

使用本项目所产生的一切后果由使用者自行承担。
