# RianStudio 设计系统接入

Norvel 的产品界面使用 [RianStudio Design System](https://github.com/rianstudio/rianstudio-design-system)。Android 接入固定为 6.2.0（`e2f6a67644efc2bf1c3fef8ed1c6318d4fa9194f`）。设备端与原生客户端共用 `android/rian-theme` 内已有的 Compose 主题、字体与品牌图标，普通构建无需从私有仓库获取令牌。

- Android 使用现有 Compose BOM 解析的稳定 Material 3 1.5.0，采用上游 Expressive 主题、生成的颜色角色、Roboto Flex 和等宽机器值样式。`RianTheme.kt` 使用共享主题库的 Android 资源，`RianColorSchemes.kt` 包含重新生成的 Norvel 颜色角色。
- Norvel 使用独立的烟紫色，品牌主色 `#856B89`，浅色容器 `#ECDFF0`。低饱和度的紫色呼应个人 AI 陪伴和长期记忆的定位。Android 从 `Product.Norvel` 读取主题，主按钮、输入焦点和加载进度使用这一色系。保存和错误使用语义色与图标。启动图标沿用现有图形并使用同一组品牌色。
- 双 Android 应用（`app.rianstudio.norvel` 宿主端与 `norvel.client` 客户端）均已接入 RianStudio 6.2.0 主题仪器、33 个 Apache-2.0 开源矢量图标及 `RianStudioCard` 署名卡片：
  - `android/shared-ui` 提供统一外观偏好 `ThemePreference`（跟随系统 / 浅色模式 / 深色模式）与自适应骨架原语 `RianChrome`（`COMPACT` 手机端采用 `ShortNavigationBar`，`MEDIUM` / `EXPANDED` 平板端采用持续可见的 `WideNavigationRail` 与双栏 `NorvelListDetailPane`）。
  - Android 客户端（`ClientShell`）采用对话优先全屏布局：登录后直接全屏展示内嵌 `CompanionChatPane`（移除底栏与侧栏），右上角提供「任务」与「用户设置」入口按钮；「任务」页以分段控件切换「全部任务 / 复查清单 / 旧笔记」并在平板上保留左右分栏并排预览；「用户设置」承载宿主设备管理、通知/配对、外观主题、修改密码与隐私说明。
  - 主商业 Android 应用（`android/ai-device/app` 的 `DeviceShell`，已自 `debug` 迁入 `main`）采用消费级「对话 / 记忆 / 我的」三栏架构：登录后直接进入内嵌对话并附带云端模型状态条；「记忆」集中承载整理任务与复查、记忆与笔记、本地语音与单次视觉及本机工作区/任务归属控件；「我的」集中承载账号与模型管理、加密备份与恢复演练、系统提醒与主题切换，并将「高级 · 专用设备与伴侣模式（锁屏保持连接/底座模式）」默认折叠收起。设备 ID、记录 ID 与模型用量采用 `RianType.mono` 等宽样式与 `SelectionContainer` 可选中复制。
  - **2026-11-25 视觉细节与对话体验深化**：共享原语 [RianChrome.kt](../../android/shared-ui/src/main/kotlin/norvel/ui/RianChrome.kt) 新增品牌徽标 `NorvelBrandMark`、胶囊状态标签 `NorvelStatusPill` 与统一空状态卡片 `NorvelEmptyStateCard`，优化 `NorvelHeroCard` 标题图标/状态点层级并移除 `NorvelSegmentedItem` 对已弃用 M3 `ListItem` 的依赖；统一对话页 [CompanionChat.kt](../../android/account/src/main/kotlin/norvel/companion/CompanionChat.kt) 升级为非对称聊天气泡（含 Norvel 身份抬头与思考进度气泡）、`24.dp` 一体化圆角底部输入坞、带铃铛图标徽章的复查提醒条、品牌欢迎空态卡片，以及在「共同经历」引入 `RianSegmentMeter` / `RianRuler` 记忆窗口与档案容量仪表及带圆徽标的四维人物卡片（编辑态自动折叠概览卡保持 CTA 可见）；登录页 [AccountActivity.kt](../../android/account/src/main/kotlin/norvel/account/AccountActivity.kt) 与双端外壳 [DeviceShell.kt](../../android/ai-device/app/src/debug/java/norvel/aidevice/ui/DeviceShell.kt)、[ClientShell.kt](../../clients/android/src/main/java/norvel/client/ClientShell.kt) 同步接入居中品牌抬头、分组表单卡及 `NorvelEmptyStateCard` 空状态与断连引导。
  - **2026-11-27「Warm Companion / 温暖陪伴」消费级 UI 重构**：在 RianStudio 结构原语上吸纳 RikkaHub / Claude 极简阅读流与材质克制原则，对 Android 双端视觉与排版做全面重塑：
    - 浅色模式采用暖米白纸面 `#FAF7F2`、纯净卡片 `#FFFFFF`、温暖陶土主色 `#C65D3B`、暖沙用户气泡 `#EFE4D8` 与鼠尾草绿第三色 `#46735E`；深色模式采用暖炭黑 `#141210`、`#1E1B18` 卡片与柔亮陶土 `#E88867`（[RianColorSchemes.kt](../../android/rian-theme/src/main/java/com/rianstudio/designsystem/theme/RianColorSchemes.kt)）。
    - 引入 `dev.chrisbanes.haze:haze:1.7.3`（顶栏轻量毛玻璃）与 `io.github.kyant0:capsule:2.1.3`（G² 连续平滑圆角与胶囊按钮），在 `RianTheme.kt` 新增 `RianDefaults.hairlineBorder()` 与 `hazeBarStyle()`，并将 `MediaShape` 与 `rianSegmentShape` 升级为 `ContinuousRoundedRectangle`（[RianTheme.kt](../../android/rian-theme/src/main/java/com/rianstudio/designsystem/theme/RianTheme.kt)）。
    - [RianChrome.kt](../../android/shared-ui/src/main/kotlin/norvel/ui/RianChrome.kt) 新增 `NorvelCard` 并在顶栏/导航栏接入细边框与可选 `HazeState` 磨砂透传；[CompanionChat.kt](../../android/account/src/main/kotlin/norvel/companion/CompanionChat.kt) 改为“无边框编辑流式 AI 阅读 + 悬浮 G² 胶囊输入坞”；登录页与双端外壳同步迁移至 `NorvelCard` / `ContinuousRoundedRectangle`。
- 随 Android 包附带 Roboto Flex 的 SIL OFL 1.1 文本，以及从上游提取的矢量图标与 图标许可声明。
- Norvel 的产品色目前登记在本仓库。从上游固定版本的 `scripts/generate_color_schemes.mjs` 复制生成器，在 `PRODUCTS` 中加入 `norvel: { accent: '#856B89', soft: '#ECDFF0' }`，按上游说明使用 `@material/material-color-utilities@0.4.0` 及 esbuild 生成主题。Web 客户端复用同一色种生成的 [CSS 颜色令牌](../../clients/web/assets/web/themes.css)，支持浅色、深色和系统高对比度。
- macOS 与 iOS 共用的 [SwiftUI 颜色角色](../../clients/macos/Sources/RianAppearance/RianColors.swift) 来自同一组 CSS 令牌，随系统浅色、深色和提高对比度设置解析。界面使用系统文字样式，指纹、设备 ID 和核对码使用等宽字体。
- Linux 与 Windows 共用的 Swing 界面采用同一组浅色颜色角色，主操作使用高对比度烟紫色，列表选择使用浅紫容器。默认系统字体缺少中文时，界面使用已安装且可显示中文的系统字体。指纹和核对码使用等宽字体。 [共用界面](../../clients/desktop-shared/src/main/kotlin/norvel/client/NorvelDesktop.kt)

[上游 Android 接入说明](https://github.com/rianstudio/rianstudio-design-system) · [Material 3 1.5.0](https://developer.android.com/jetpack/androidx/releases/compose-material3) · [Roboto Flex](https://github.com/google/fonts/tree/main/ofl/robotoflex)

## 验证

macOS arm64，JBR 17.0.14，Gradle 9.6.0，AGP 9.5.1，Android SDK 37.1。

```sh
python3 work/rianstudio-design-system/rianstudio-design/skills/rianstudio-ui/scripts/lint.py android/shared-ui/src/main android/account/src/main android/ai-device/app/src/main android/ai-device/app/src/debug clients/android/src/main android/rian-theme/src/main
android/ai-device/gradlew -p android/ai-device :app:testDebugUnitTest :client:testDebugUnitTest :app:assembleRelease :client:assembleRelease :app:lintDebug :client:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :client:assembleDebug :client:assembleDebugAndroidTest --offline
```

设计系统 lint（`98` 个主/调试源文件）为 `0 FAIL, 0 WARN`；离线单元测试（`:app` 14 组 `69` 项、`:client` 7 组 `36` 项）全部通过，Release 与 `androidTest` 包编译通过，`:app:lintDebug` 与 `:client:lintDebug` SARIF 均 `0` 错误、`0` 警告（且无 `ListItem` 弃用告警）。在已解锁的Android 测试手机 真机上，隔离 `.debug` 仪器回归通过宿主 `8` 项（`25.691 s`）与客户端 `21` 项（`52.354 s`，覆盖 `CompanionChatTest` 全量 `17` 项及 `ClientShellTest` 非双栏 `4` 项）；因Android 测试平板 处于锁屏态且本机无模拟器系统镜像，平板 `>= 600dp` 双栏用例 `embeddedChatAndThreeTabAdaptiveShellWorkAcrossSections` 未实机复验，待解锁或就绪平板环境补跑。早期亦已在双实体真机通过正式 NAS + `gemini-3.8-flash` 实网交互、深浅外观与 200% 字号验收，详见[双端 UI 架构实机回归验收](VERIFICATION.md#PERSONAL-TRIAL.md#双-android-端-rianstudio-620-页面架构重构与实机回归验收2026-11-25)与[双端 UI 视觉重设计验收](VERIFICATION.md#PERSONAL-TRIAL.md#android-双端-ui-视觉重设计与体验深化验收2026-11-25)。
