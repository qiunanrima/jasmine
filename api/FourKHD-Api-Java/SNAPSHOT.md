# FourKHD 源码快照

来源：2026-12-04 工作区相邻目录 `F:/projects/Java/FourKHD-Api-Java`，包含本轮已完成的 API 修复。来源 Git 仓库没有提交和 remote，因而没有可记录的上游 commit 或发布地址。本目录用于使干净 CI 能使用可审查的实际源码，不依赖虚构的发布坐标。

最近同步于 2026-12-31。修复了 WordPress 图片代理限流时的原图加载，并按主机分别记录 HTTP 429 冷却。源码、测试、脚本、构建文件和 README 共 12 个文件与相邻项目逐字节一致。已验证离线回归以及 Android 模拟器上的目录、章节和翻页。

`src/main`、`src/test`、`tests/run-offline.ps1`、`build.gradle`、`settings.gradle` 和 `README.md` 原样保留来源内容。来源目录未附带 LICENSE/COPYING 文件，源码没有额外版权或许可声明；此快照不新增或推定其他许可。将来来源新增许可、版权或归属声明时，应一并保留。

根工程 settings 默认优先使用相邻 FourKHD 项目；找不到时使用本目录。CI 通过 `apiSourcesDir=_api` 使用四个固定 SHA 的公开 API 基线，并应用 `api/patches/manifest.json` 中带哈希及 Git tree 校验的修复补丁；FourKHD 回退到本目录，无需额外仓库变量。

更新快照时：

1. 完成并复核相邻库修复，确认该目录仍是实际来源；如已有公开上游，记录真实 URL 和 commit。
2. 逐文件比较并同步上述源码、测试、构建文件和原始 README，保留全部许可/归属声明；仅复制明确列出的文件，不复制 `.git`、`.gradle`、`.kotlin`、`build`、机器专用 `gradle.properties` 或凭据。
3. 更新本说明中的日期和来源，检查完整 diff，运行离线回归。Windows 可用 `powershell -File api/FourKHD-Api-Java/tests/run-offline.ps1`，它只使用已有缓存的 Kotlin 编译器和依赖，不启动 Gradle；需要 JDK 和脚本中指定版本的依赖缓存。
4. 由正常 CI 验证组合构建及 App 构建，确认本地相邻库与本快照的行为一致。
