# Jasmine 并行缺陷审查

审查基线：`e8bf25a88` 及审查开始时工作区已有的未提交改动。

范围：App、domain/data、公共组件，以及通过 `includeBuild` 接入的 PicACG、JMComic、CT、E-Hentai 和 FourKHD API 库。采用 15 个独立审查任务，主任务复核结论、执行可用检查并去重。

本报告记录具体触发条件与代码证据，不代表已经找出所有缺陷。下文问题描述保留审查时的触发条件与位置；之后已进入修复阶段，当前验证状态见下表，原审查阶段测试不能证明修复后的代码通过。

## 修复进度（2026-12-04）

| 范围 | 当前处理 | 修复后验证 |
| --- | --- | --- |
| DATA-01/02/04/05/06、BACKUP-01 | 已实现事务同步、来源字段独立更新、显式清扫描组、获取时间窗口、历史依赖章节；补齐事务内重读替换状态、共同备份快照及继续阅读边界 | data 10 项、domain 相关回归及 App 空库恢复/备份失败传播测试通过 |
| TRACK-01/02、DATA-03、PLATFORM-03 | 已实现远端进度保护、稳定跟踪主键、统一有效间隔及版本逐段比较 | SQLite 5 项、间隔/版本回归及 App 跟踪 4 项通过 |
| APP-DL-01～04 | 已实现最新状态检查、提交失败保护、Worker 令牌所有权及缓存重建；补齐列目录故障、旧缓存写盘和队列失败保留；提供可等待下载清理 | App 下载 24 项故障与时序测试通过；真实 Worker/SAF 待设备验证 |
| MIG-01/02 | 已实现失败传播、收藏事务提交、失败任务保留、手选目标保护、原子防重提交及取消任务身份保护；提交后清理失败重试仅清理 | App 迁移及真实远端更新 29 项通过；清理重试会话仅在当前界面生命周期保留，不跨进程 |
| BROWSE-01～07、UI-01～09、SOURCE-PICA-01～03、SOURCE-JM-01～03、SOURCE-EH-01 | 已实现搜索合并、选择边界、分页提交、评论请求代次、内置源契约、保留具体类型的筛选快照及 EH 历史身份复用 | App 搜索、筛选、章节选择、评论、来源和 EH SQLite 身份测试通过；Compose 设备交互待验证 |
| READER-01～08 | 已实现重试缓存清理、请求取消、loader 释放、归档边界、EPUB URI、计时与顺序持久化 | 7 项独立 Kotlin 回归、App 顺序进度 3 项及 core/archive 4 项通过；Coil/native/实际阅读交互待设备验证 |
| CORE-01～04、PLATFORM-01/02、APP-UPD-01 | 已实现 Cookie 延迟初始化/清理、WebView 幂等释放、SAF 卷定位、直接分享、安装授权及新标题传播；补齐无安装器/授权处理器异常 | core/common 11 项、App WebView 生命周期 3 项通过；分享、安装、存储平台行为待设备验证 |
| BUILD-01 | 工作流检出四个固定 API 基线并应用仓库内完整修复补丁，校验补丁 SHA-256 和结果 Git tree；FourKHD 使用仓库内实际源码快照；移除 Windows JDK/本机代理配置，CI 安装 JDK 17/21；修复完整格式及 Release 构建阻断 | 独立源码目录 App/数据层 233 通过、1 跳过，四个 API 的 Gradle JUnit 172 项通过；完整 spotlessCheck/assembleRelease 通过，五个 APK 验签通过；GitHub runner 尚未执行 |

修复保留用户原有未提交改动；原工作区和 API 仓库没有提交、推送或线上写操作。独立临时验证目录有本地源码快照提交，用于构建版本识别。API 工程的修复和验证分别记录在 [BUG_AUDIT_API.md](BUG_AUDIT_API.md)。

### 修复后构建记录

- 格式调整后的最终组合 Gradle **BUILD SUCCESSFUL in 2m 39s**。XML 汇总：App **128 项通过、1 项跳过**；domain **80/80**、data **10/10**、core/common **11/11**、core/archive **4/4**；合计 **233 项通过、1 项跳过、0 失败/错误**。唯一跳过项是缺少本机外部备份文件的 `PicacgBackupVerifyTest`，不计为通过。
- 复跑命令：`.\gradlew.bat "-Dhttp.proxyHost=" "-Dhttps.proxyHost=" "-DsocksProxyHost=" :app:testDebugUnitTest :domain:testDebugUnitTest :data:testDebugUnitTest :core:common:testDebugUnitTest :core:archive:testDebugUnitTest :data:verifySqlDelightMigration --offline --continue --console=plain`。App Debug 主代码、测试代码及五个本地 API 主代码编译通过；SQLDelight Debug/Release 迁移验证通过。data 包含真实 SQLite 章节替换、最新用户状态、嵌套更新失败回滚及获取时间窗口测试。
- 前轮 5 项失败均来自新增测试夹具：下载 provider 默认参数依赖和章节选择过滤的 Context/AppGraph 初始化；补齐真实依赖后全部通过，未删断言或跳过失败项。
- 独立执行 `data/src/test/sqlite/TrackIdentityTest.ps1`：5 项 SQLite 跟踪主键断言通过。
- 本地与仓库内 FourKHD 快照的 5 个生产源码文件 SHA-256 一致；快照与相邻库均已有独立离线编译回归通过。
- 初轮格式检查因离线缺少工具依赖，曾使用同版本真实 `ktlint-cli 1.8.0` 检查 **102 个已修改/新增 Kotlin 文件**。后续补齐全仓库格式修复，真实 **`spotlessCheck` 已通过，BUILD SUCCESSFUL in 57s**，108 项任务（2 执行、106 up-to-date），包含 build-logic、全部 Kotlin/Kotlin Gradle/XML/SVG；最终构建配置变更后的独立目录检查见下文。
- CI 修复可复现性：`api/patches/manifest.json` 记录四个固定基线、完整补丁 SHA-256 和预期结果 Git tree。checkout action 应用后逐项验证，修复无需先发布到 API 远端；打包与发布工作流共用此 action。补丁覆盖四库所有已改/新增源码和测试；E-Hentai 包含旧 CI 基线之后已有的本地提交。`manage.py` 使用临时 Git index 导出，保留原仓库暂存区。
- 独立检出验证目录：`C:/Users/QiuNan/AppData/Local/Temp/opencode/mihon-ci-verified-20261204`。由 `uv run --offline --no-project python api/patches/verify-clean.py <新目录> --api-sources ..` 生成 App 源码快照并重新 clone API Git 基线，未复制任何项目 build/.gradle/.kotlin/local.properties；允许复用全局依赖和 JDK 缓存。四份补丁的结果 tree 全部符合清单，开启 `--no-build-cache` 后从源码执行 300 项任务，App/数据层 **233 通过、1 跳过**，SQLDelight Debug/Release 迁移通过。首轮 API 测试因离线缓存缺少测试 JAR 中断，正常解析依赖后 API Gradle **BUILD SUCCESSFUL in 1m 16s**，JUnit **171 通过、0 跳过/失败**；同目录 E-Hentai Python **25 通过**。
- 独立目录组合命令（设置 `JAVA_HOME` 为 JDK 21+、`ANDROID_HOME` 为 SDK）：`.\gradlew.bat -PapiSourcesDir=_api -I gradle/api-regression.init.gradle :app:testDebugUnitTest :domain:testDebugUnitTest :data:testDebugUnitTest :core:common:testDebugUnitTest :core:archive:testDebugUnitTest :data:verifySqlDelightMigration :PicACG-Api-Java:test :CT-Api-Java:test :Ehentai-api-Java:test :JMComic-Api-Java:jmcomic-core:test --offline --no-build-cache --continue --console=plain`。JM Kotlin/Java 此次均由干净 Gradle 编译，不再依赖相邻库已有 Kotlin 产物。
- 上述组合命令最终 **BUILD SUCCESSFUL in 2m 10s**，308 项任务（8 执行、300 up-to-date），复用了同一独立目录前两轮的本轮构建结果。App/数据层和四库 Gradle XML 合计 **404 通过、1 跳过、0 失败/错误**；加同目录 Python 25 项共 **429 通过、1 跳过**。日志：`C:/Users/QiuNan/.local/share/opencode/shell/cdd4a3cb9b49de97c38324b531f72995cb4c3a68/sh_23ff8af5e001FaTxvb73VFs54Q.out`。
- 新增补丁工具真实 Git 回归 **5 项通过**，覆盖二进制新增/删除、保留用户暂存区、篡改/错误基线/脏目录/重复应用拒绝；与 API 用例分开计数。GitHub Build 工作流执行 API Gradle 回归及固定 Python 依赖版本的 E-Hentai 回归。
- 最终组合回归（新增 JM JVM 图片测试及 Android 变体后）**BUILD SUCCESSFUL in 9m 26s**，309 项任务（252 执行、57 up-to-date），SQLDelight Debug/Release 迁移通过。XML：App/数据层 **233 通过、1 跳过**，PicACG **36**、CT **28**、EH **64**、JM **44**，Gradle 共 **405 通过、1 跳过、0 失败/错误**；加此前同目录 Python 25 项，共 **430 通过、1 跳过**，相同用例多次执行不重复累计。补丁工具在独立目录再次 **5/5 通过**，另计。最终组合日志：同上日志目录 `sh_24018a6b9001Nq6aKNPInkMRPQ.out`。
- 完整 `spotlessCheck` 和 `assembleRelease -Pdist=ci` 的新增阻断现已解决，独立 Windows 源码目录实际构建与 APK 验证通过，详见下文。GitHub Linux runner 和设备测试仍未执行。

### 完整 CI 检查发现的阻断（2026-12-04）

- 独立目录运行 `spotlessCheck --no-build-cache --continue --console=plain`：全部模块的 XML/Kotlin Gradle 格式检查及 build-logic 检查已执行，仅 `:app:spotlessKotlinCheck` 失败，提示 18 个文件有自动可修复格式问题。原先仅对 102 个变更文件运行独立 ktlint 的证据不足以代表全仓库检查；完整检查额外覆盖了此前未修改的文件。随后在主工作区执行真实 Spotless 自动修正，并手工展开其报告的另 4 处超长行（登录框、来源工具栏、FourKHD 搜索签名、Library BackHandler），共 22 个 Kotlin 文件。已复核 diff 仅含导入排序、空白、等价换行/括号，并同步独立目录后重新检查。
- 首轮同目录运行 `assembleRelease -Pdist=ci --no-build-cache --continue --console=plain`：**BUILD FAILED in 4m 5s**，486 项任务（442 执行、44 up-to-date）。`:app:processReleaseGoogleServices` 明确报错 `No matching client found for package name 'com.jasmine'`。提交的上游 `app/google-services.json` 仅包含 `app.mihon` 和 `app.mihon.debug`，而应用包名为 `com.jasmine`。未伪造 Firebase 客户端或修改包名规避。
- 仓库内修复：Jasmine 的 `Config.includeTelemetry` 现在默认 false，包括 CI/GitHub 分发，避免 Fork 构建依赖或向上游 Firebase 项目上报；安装匹配实际 application ID 的自有配置后，可通过 `-Pinclude-telemetry=true` 显式启用。`CONTRIBUTING.md` 已说明该行为变化。这改变了默认分发功能：默认产物没有 Firebase 分析/崩溃上报，不能把后续构建通过解释为 Firebase 集成通过。同时修正 no-op 分支 Manifest 路径的 `AndroidManifext.xml` 拼写错误。R8、资源压缩和更新器仍开启，CI 命令无需额外禁用参数。
- Release 同轮的 `:telemetry:compileReleaseKotlin` / `extractReleaseAnnotations` 另因 Maven Central DNS 下载失败，缺少 `guava:31.1-android`、`checker-qual:3.12.0`、`j2objc-annotations:1.3` JAR。改默认值之前单独复跑 `:telemetry:compileReleaseKotlin -Pdist=ci --no-build-cache --console=plain` 后依赖成功解析，**BUILD SUCCESSFUL in 1m 16s**，排除了 Firebase 分支的 Kotlin 编译错误；重新显式启用 Firebase 时仍需匹配包名的真实配置。
- 首次命令还受到用户级失效代理 `127.0.0.1:7897` 影响；后续命令通过 `-Dhttp.proxyHost= -Dhttps.proxyHost= -DsocksProxyHost=` 仅关闭本进程代理，不修改用户配置。
- 完整格式失败日志：`C:/Users/QiuNan/.local/share/opencode/shell/cdd4a3cb9b49de97c38324b531f72995cb4c3a68/sh_23ffecc65001RkD54W376m0tt5.out`；Release 失败日志：同目录 `sh_23ffecc66001sj8m7XA1WukIC3.out`。该 Release 未生成本轮可供验签的 APK，R8/最终打包仍未验证。
- 随后在改默认值前执行补充命令 `assembleRelease -Pdist=ci -Pinclude-telemetry=false --offline --no-build-cache --continue --console=plain`：**BUILD FAILED in 8m 42s**，515 项任务；App Release Kotlin/Java 编译、R8 代码/资源压缩均实际完成，失败任务为 `:app:produceReleaseComposeMapping`，离线缓存缺少 `compose-group-mapping:2.4.20` 和 `asm-tree:9.9.1`。R8 另明确警告 JM 的 AWT 实现与桌面 WebP ImageIO 插件引用 Android 不存在的类，正在通过 Android 专用 API/runtime 变体隔离，保留 JVM 默认实现，不添加 `dontwarn` 掩盖。这轮使用额外遥测开关且没有 APK，不作为原始 CI 打包通过证据。日志：同目录 `sh_2400868f3001AUkrkZh60FqojD.out`。
- JM 变体修复已完成，真实 `checkAndroidImageBoundary` 通过；`dependencyInsight --dependency jmcomic-core --configuration releaseRuntimeClasspath -Pdist=ci` 确认 App 直接依赖及 `android-support → core` 传递依赖均选择 `androidRuntimeElements`。新增 JVM PNG 回归 **1 项通过**，逐像素检查实际十段重组；默认 JVM AWT fallback 未改。四份 API 在独立构建目录的完整源码 tree 再次与 manifest 一致，JM 最终为 `f89da51aa3e57706fb7e1302f4fa3b97d2177100`；1447 个非 Markdown App 源码/构建/CI/工具文件与主工作区逐字节规范换行比较一致。
- 最终配置在独立目录执行 `spotlessCheck :app:produceReleaseComposeMapping -Pdist=ci --no-build-cache --continue --console=plain`：**BUILD SUCCESSFUL in 7m 11s**，356 项任务（331 执行、25 up-to-date）。完整格式检查和 Compose mapping 依赖均已解决。工具仍提示 `BaseUpdatesGridGlanceWidget.provideGlance` 的 Compose 栈映射收集失败，这是非阻断工具警告，不等于该方法已获得完整诊断映射。日志：同目录 `sh_240113943001vZsWnz2GVP7J0g.out`。

### 最终 Release 与产物验收（2026-12-04）

- 独立源码目录执行 `./gradlew.bat -PapiSourcesDir=_api -Dhttp.proxyHost= -Dhttps.proxyHost= -DsocksProxyHost= spotlessCheck assembleRelease :JMComic-Api-Java:jmcomic-core:checkAndroidImageBoundary -Pdist=ci --no-build-cache --continue --console=plain`：**BUILD SUCCESSFUL in 10m 45s**，626 项任务（280 执行、346 up-to-date）。未传额外遥测禁用开关，实际完成 Release R8、资源压缩、Compose mapping、L8 及最终打包；本轮日志没有此前 JM AWT/ImageIO 缺失类警告。日志：`C:/Users/QiuNan/.local/share/opencode/shell/cdd4a3cb9b49de97c38324b531f72995cb4c3a68/sh_240163318001LhrVhnoKLdHfEN.out`。
- 五个 APK 位于独立目录 `app/build/outputs/apk/release/`：arm64-v8a、armeabi-v7a、x86、x86_64 和 universal。逐个执行 Android build-tools 36.0.0 的 `apksigner verify --verbose`、`zipalign -c 4`、`aapt dump badging`，全部通过：包名 `com.jasmine`，版本 `0.20.4`/30，无 debuggable 标记，APK v2 签名有效。使用本机 **Android Debug 证书**，不是正式发布签名，证书 SHA-256 为 `473d29cc87a81cbc9e32204079fb7fa8b855d9fcc095e0263281ef06833715e1`；未提交或发布产物。
- 逐个解析五个 APK 的 DEX 类定义及 ZIP：包含 `AndroidImageProcessor` 和正确 SPI descriptor，不含 `AwtImageProcessor`、桌面 WebP provider 类和 Firebase 类；四个分架构包各只含对应 ABI native 库，universal 含四种 ABI。此检查证明打包内容，不能替代设备上的 SPI 加载及图片解密验证。默认 Firebase 分析/崩溃上报关闭。
- arm64-v8a APK 为 25,818,123 字节，SHA-256 `5ef3a64d889a435752d3ba9ba620e41a56ce18fd9b74e81a4896470c2b7c068a`；universal 为 61,342,935 字节，SHA-256 `0f661060e8382fc7556d44b6f68a845d8da0712bef2250439d89bb70a7a57fc7`。五个 APK 的完整 hash、大小和内容断言保存在独立目录 `apk-verification.json`；R8 输出位于 `app/build/outputs/mapping/release/`。
- 保留非阻断限制：Compose 工具未收集一个 Glance 方法的完整栈映射；部分已有 native 库无法 strip，按原样打包；Gradle 有弃用提示。GitHub Linux runner、真实 Android 设备、线上账号和自有 Firebase 配置均未验证，不据此宣称这些环境通过。

优先级：P1 表示应优先处理的数据损失、核心功能或构建阻断；P2 表示特定场景下的功能错误；P3 表示较低影响问题。

## 结果与处理顺序

| 范围 | 定位条目 | P1 | P2 | P3 |
| --- | ---: | ---: | ---: | ---: |
| App、数据层与构建 | 55 | 9 | 45 | 1 |
| 五个 API 工程 | 49 | 4 | 40 | 5 |

数量表示带触发条件的定位条目，包含仅供独立库调用者使用的接口和异常响应条件；不能解释为 104 个已经在生产环境复现的独立根因。

建议首先处理：DATA-01/02（进度和章节数据丢失）、APP-DL-01/02（受保护下载被删与错误提交）、MIG-01/02（失败迁移和错误目标）、API EH-01（可选服务转发 Cookie）、API JM-01/03（账号缓存与非幂等重试）、API FK-01（已有公开 404 样本）。每项均应补充针对其故障条件的回归验证。

## 原审查阶段验证（修复前基线）

- 绕过不可用代理后的本轮 Gradle 重试已完成：`BUILD SUCCESSFUL in 15m 1s`，App Debug 主代码及测试代码编译成功。2026-12-04 新生成的 XML 确认：domain 58 项通过，core/common 3 项通过，App 26 项通过、1 项跳过；合计 87 项通过、1 项跳过、零失败、零错误。跳过项为 `PicacgBackupVerifyTest.testDecodePicacgBackup`，不计为通过。该命令未执行完整 APK 打包、Release 构建或设备测试。
- 本轮命令：`.\gradlew.bat "-Dhttp.proxyHost=" "-Dhttps.proxyHost=" "-DsocksProxyHost=" "-Dorg.gradle.internal.http.connectionTimeout=10000" "-Dorg.gradle.internal.http.socketTimeout=10000" :app:testDebugUnitTest :domain:testDebugUnitTest :core:common:testDebugUnitTest --console=plain`。此前离线重试缺 Kotlin 2.2.21 依赖，联网重试遇到不可用代理 `127.0.0.1:7897`，另一次运行被服务重启取消；最终通过本轮命令完成上述验证。
- 检查期间保留原有未提交改动，不调用线上写接口。
- 本地 Java 最小验证：`ByteBuffer.wrap(array,8,4)` 经 `clear()` 后允许访问整个 16 字节数组，证实归档流的范围丢失；此验证不包含 Android native 归档层。
- 本地 SQLite 使用仓库实际 `manga_sync` schema 和 INSERT：重复插入使主键从 1 变为 2，旧 ID 查询为空，证实离线跟踪队列标识失效的基础条件。
- 本地 SQLite 使用仓库实际 chapters schema/update：构造先保存新进度、再提交旧元数据快照的顺序后，read/bookmark/last_page_read 从 `1/1/20` 回退到 `0/0/0`；scanlator 显式传 NULL 后仍为 OldGroup。验证未包含 Android 调度和完整触发器。
- 独立算术验证：当前版本比较将 `0.19.5` 判为比 `0.20.4` 新；更新间隔样本把下次更新算到今天之前 44 天。两者均未运行完整 Android 业务。
- API 库的独立问题和证据记录在 [BUG_AUDIT_API.md](BUG_AUDIT_API.md)。API 条目明确区分当前 App 调用路径与仅独立库使用者受到的影响。

## 已复核问题

以下条目为修复前审查记录，行号也对应当时版本；不表示相关旧代码仍存在。修复处理以顶部状态表及修复后测试结果为准。BROWSE-03 的处理适配当前仅内置源架构：数字来源 ID 精确筛选，旧扩展包名明确提示不支持，不再静默搜索全部来源。SOURCE-EH-01 复用同来源历史 gallery 身份，保留既有 URL、ID 和关联数据；已存在的重复记录不会被强制合并或删除。

### APP-DL-01：延迟删除使用缺失书签状态的章节对象（P1）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadPendingDeleter.kt:134`、`:149`；`DownloadManager.kt:422`。
- 触发：开启读后删除，章节进入延迟删除队列后给它添加书签，再退出阅读器；关闭“删除已收藏章节”。
- 原因：队列仅保存 id、url、name 和 scanlator，重建的 `Chapter` 使用默认 `bookmark=false`、`read=false`。删除时直接依据重建对象过滤，没有读取数据库最新状态，导致已加书签的下载仍被删除。分类排除依赖的 read 状态也会丢失。
- 建议：真正执行删除前按章节 ID 查询最新状态，再计算书签与分类保护。
- 验证：已复核序列化字段、重建函数与删除过滤代码；未在设备执行删除。

### APP-DL-02：最终重命名失败仍宣告下载成功（P1）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/download/Downloader.kt:402`、`:619`。
- 触发：图片写入成功，但存储提供方最终 `renameTo()` 返回 false。
- 原因：普通目录与 CBZ 分支均忽略返回值，随后更新下载缓存并设为 DOWNLOADED。CBZ 分支还删除原始图片目录，最终仅留下无法按正常路径发现的临时归档。
- 建议：校验最终提交结果；失败时保留原始文件并报告可重试错误，仅在归档提交成功后删除图片目录。
- 验证：已复核归档与状态提交顺序；尚未使用故障存储提供方实测。

### APP-UPD-01：更新标题后仍按旧标题下载新章节（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/library/LibraryUpdateJob.kt:277`、`:284`、`:356`。
- 触发：启用自动更新元数据、更新漫画标题及自动下载；来源同时返回新标题和新章节。
- 原因：远端更新返回的新漫画对象被丢弃，只保留新章节；下载入队仍使用旧 manga，而下载目录由标题决定。已重命名的旧目录可能再次出现，新下载与数据库标题对应的目录不一致。
- 建议：传播更新后的漫画对象，用它进行过滤、入队与通知。
- 验证：已复核后台更新调用与返回值处理；未执行线上更新。

### BUILD-01：CI 未准备必需的相邻 API 工程（P1）

- 位置：`settings.gradle.kts:55`；`.github/workflows/build.yml:29`、`:48`。
- 触发：在干净 GitHub Actions runner 上执行当前 Build & Test 流程，或只克隆本仓库后构建。
- 原因：settings 无条件 includeBuild 五个相邻目录，但 workflow 只检出当前仓库，没有准备这些目录；Gradle 在配置阶段即要求 included build 存在。
- 建议：在工作流中显式检出对应版本的 API 工程，或使用可解析的发布依赖并提供受控的本地替换配置。
- 验证：已对照全部 workflow，未发现准备这些相邻工程的步骤。当前本机目录存在，不能用本机目录状态代替干净 runner 的验证。

## 下载与后台任务的其他问题

### APP-DL-03：Worker 结束与实际下载生命周期分离（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadJob.kt:77`；`Downloader.kt:93`。
- 触发及证据：下载时系统取消 Worker，进程仍存活。Worker 的 `coroutineScope` 等待无限网络流，无法正常进入下面的完成检查；取消也没有 finally 停止独立 SupervisorJob 中的下载器。下载可能继续脱离 Worker 运行，后续 Worker 又因下载器已运行而启动失败。
- 建议：明确等待下载完成，退出时取消监听并停止对应下载任务。

### APP-DL-04：取消索引任务后不能立即重建缓存（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadCache.kt:325`、`:398`。
- 触发及证据：索引中切换存储目录或使索引失效。取消旧任务会在完成回调中无条件把 `lastRenew` 写成当前时间，随后的重建又被一小时间隔检查挡住；没有补偿重试。
- 建议：只在成功提交索引后更新时间，串行取消、等待和重建，并防止旧任务回写。

## 数据库、同步与备份

### DATA-01：元数据同步覆盖并发更新的阅读进度（P1）

- 位置：`app/src/main/java/eu/kanade/domain/chapter/interactor/SyncChaptersWithSource.kt:133`、`:224`；`domain/src/main/java/tachiyomi/domain/chapter/model/ChapterUpdate.kt:22`。
- 触发及证据：同步读取章节快照后，阅读器先保存新进度，同步随后提交来源字段变化。`toChapterUpdate()` 同时携带旧 read、bookmark、lastPageRead 和 version，后提交者恢复旧用户状态。
- 建议：来源同步仅更新来源拥有的字段，避免提交用户状态快照。

### DATA-02：章节替换删除与插入不在同一事务（P1）

- 位置：`app/src/main/java/eu/kanade/domain/chapter/interactor/SyncChaptersWithSource.kt:214`、`:220`；`data/src/main/java/tachiyomi/data/chapter/ChapterRepositoryImpl.kt:28`。
- 触发及证据：来源变更章节 URL；旧章删除后，新章插入失败或进程退出。插入事务不能回滚已完成的删除，历史记录随旧章级联删除；插入异常还被转换为空列表。
- 建议：在统一仓储事务中完成删除、插入与更新，失败整体回滚。

### DATA-03：扩大检查间隔后下次更新日期落在过去（P2）

- 位置：`domain/src/main/java/tachiyomi/domain/manga/interactor/FetchInterval.kt:113`、`:118`。
- 触发及证据：原间隔 7 天，距上次变化 100 天。周期除数扩大为 14，但日期偏移仍乘 7，算出第 56 天，而今天已是第 100 天，降频失效。
- 建议：周期计算和日期偏移使用同一个有效间隔。

### DATA-04：来源无法把扫描组从非空清为 NULL（P2）

- 位置：`data/src/main/sqldelight/tachiyomi/data/chapters.sq:117`；`domain/src/main/java/tachiyomi/domain/chapter/model/ChapterUpdate.kt:17`。
- 触发及证据：来源移除旧扫描组。同步传入 NULL，但 `coalesce(:scanlator,scanlator)` 保留旧值，导致错误过滤及反复检测变化。
- 建议：区分未更新与明确清空，提供显式清空语义。

### DATA-05：更新列表漏掉最近获取的旧上传日期章节（P2）

- 位置：`data/src/main/sqldelight/tachiyomi/view/updatesView.sq:31`、`:37`、`:82`。
- 触发及证据：今天补录的章节，其上传日期早于三个月前。视图按获取时间识别更新并排序，时间窗口却按上传日期过滤，因此记录被排除。
- 建议：更新窗口与展示、排序统一使用获取时间。

### DATA-06：历史当前章被扫描组过滤后，继续阅读跳过首个候选（P2）

- 位置：`domain/src/main/java/tachiyomi/domain/history/interactor/GetNextChapters.kt:40`、`:55`。
- 触发及证据：历史当前章属于已排除组，`onlyUnread=false`。当前章索引变成 -1，剩余列表仍被无条件 `drop(1)`；若只剩一个可读章节，会返回空列表。
- 建议：在未过滤列表定位当前章节，对不存在索引单独处理。

### TRACK-01：自动跟踪把远端较新进度回退（P2）

- 位置：`app/src/main/java/eu/kanade/domain/track/interactor/TrackChapter.kt:40`、`:42`。
- 触发及证据：本地缓存进度 5，其他设备已上报 20，本机读到 6。刷新拿到 20 后仍无条件复制为 6 并上传。
- 建议：自动上报在刷新后再次比较，以远端进度与本次进度的最大值决定更新。

### TRACK-02：刷新跟踪记录改变主键，离线进度队列被清空（P2）

- 位置：`data/src/main/sqldelight/tachiyomi/data/manga_sync.sq:18`、`:44`；`app/src/main/java/eu/kanade/domain/track/service/DelayedTrackingUpdateJob.kt:44`。
- 触发及证据：离线进度按 track.id 入队；用户在重试前刷新跟踪面板。不含主键的 INSERT 触发 REPLACE，产生新主键；后台查不到旧 ID，直接删除队列项。本地 SQLite 已确认此主键变化。
- 建议：使用保留主键的 UPSERT，或让队列使用稳定的漫画与跟踪服务组合键。

### BACKUP-01：允许导出无法在空库恢复的“仅历史、不含章节”组合（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/backup/create/creators/MangaBackupCreator.kt:40`、`:70`；`restore/restorers/MangaRestorer.kt:331`。
- 触发及证据：选中历史、取消章节后导出，再在空数据库恢复。历史按章节 URL 找不到对应章节而被静默丢弃，后续刷新不会补恢复。
- 建议：导出历史时包含必要章节信息，或约束该选项依赖。

## 迁移、搜索与书架

### MIG-01：迁移失败被吞掉，且清理下载早于迁移提交（P1）

- 位置：`app/src/main/java/mihon/domain/migration/usecases/MigrateMangaUseCase.kt:109`、`:133`、`:134`。
- 触发及证据：网络、封面复制或数据库失败。异常被吞掉，调用方继续按成功移除任务；若下载已清理而后续封面或收藏更新失败，会留下部分迁移和缺失下载。
- 建议：传播失败，界面保留失败项；先提交迁移结果，再清理原下载。

### MIG-02：自动搜索覆盖手动指定的迁移目标（P1）

- 位置：`app/src/main/java/mihon/feature/migration/list/MigrationListViewModel.kt:173`、`:232`。
- 触发及证据：自动搜索未结束时手动选定目标，旧自动搜索最后返回。两者无代次校验地写同一 searchResult，后续迁移可能使用非用户选定作品。
- 建议：手动选择取消对应自动任务，提交结果时验证代次。

### BROWSE-01：筛选草稿与已应用请求共享可变对象（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/browse/SourceFilterDialog.kt:93`；`BrowseSourceViewModel.kt:198`。
- 触发及证据：应用一次后再次修改筛选。原地修改相同 FilterList，使 StateFlow 和 distinctUntilChanged 无法识别新请求；旧 Pager 又会在后续页读取修改后的条件，造成不刷新或混合不同筛选的分页。
- 建议：使用独立编辑草稿，应用时生成不可变快照。

### BROWSE-02：并发全局搜索丢失其他来源的完成结果（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/globalsearch/SearchViewModel.kt:188`。
- 触发及证据：两个来源近乎同时完成。它们在 state.update 外读取同一个旧 Map，分别整表覆盖，后提交者可能把另一个来源恢复为 Loading。
- 建议：在同一次 state.update 内读取、合并与排序当前 Map。

### BROWSE-03：指定扩展的全局搜索忽略扩展筛选参数（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/globalsearch/GlobalSearchViewModel.kt:52`。
- 触发及证据：通过 INTENT_SEARCH_FILTER 进入。参数被接收保存，但实际选择来源时没有使用，仍搜索全部启用来源。
- 建议：在来源选择阶段组合扩展过滤与置顶过滤。

### BROWSE-04：搜索 ViewModel 专用线程池没有释放（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/globalsearch/SearchViewModel.kt:49`。
- 触发及证据：反复进入并执行全局或迁移搜索。每个实例创建五线程 dispatcher，但销毁时不 close；取消 viewModelScope 不会关闭外部 executor。
- 建议：销毁时关闭，或使用共享的受限调度器。

### BROWSE-05：书架筛选移除选择锚点后范围选择越界（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryViewModel.kt:675`、`:684`。
- 触发及证据：选择 A，再筛选隐藏 A，随后长按 B。indexOf 返回 -1，范围遍历会访问 items[-1]。
- 建议：按 ID 重算锚点；锚点不存在时退化为单项选择。

### BROWSE-06：更新列表缩短后保留旧选择下标（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/updates/UpdatesViewModel.kt:379`、`:390`。
- 触发及证据：已选择较后位置，过滤后列表缩短并保留其他选项，再长按范围选择。selectedPositions 仍使用旧下标，直接索引新列表而越界。
- 建议：使用稳定章节 ID，列表变化后重算或清除范围状态。

### BROWSE-07：分页失败后的重试被提前提交的去重状态吞掉（P2）

- 位置：`data/src/main/java/tachiyomi/data/source/SourcePagingSource.kt:65`。
- 触发及证据：网络成功但随后入库失败。URL 已加入 seenManga，重试同一页时全部被排除，可能返回成功空页并跳到后页。
- 建议：入库成功后才提交去重集合，失败不改变去重状态。

## 内置来源适配

### SOURCE-PICA-01：升序章节违反来源顺序契约（P2，已有未提交改动）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/picacg/PicacgSource.kt:555`。
- 触发及证据：多话作品使用按来源排序。返回 [1,2,3] 后 sourceOrder 依次为 0、1、2，而阅读升序按 sourceOrder 降序得到 [3,2,1]；继续阅读从最后一话开始。SyncChaptersWithSource:187 明确要求新到旧返回。
- 建议：来源恢复倒序；详情页展示方向由 UI 排序决定。

### SOURCE-PICA-02：空关键词多选分类仅应用第一个（P2，已有未提交改动）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/picacg/PicacgSource.kt:500`。
- 触发及证据：不输入关键词，勾选两个以上分类。UI 收集完整列表，但非关键词请求仅取 firstOrNull，其他条件被静默丢弃。
- 建议：使用支持完整分类的入口，或明确限制单选；空关键词高级搜索是否受服务端支持仍需确认。

### SOURCE-PICA-03：评论权限失败后不能随详情刷新恢复（P2，已有未提交改动）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/picacg/PicacgSource.kt:324`；`ui/manga/MangaScreen.kt:99`。
- 触发及证据：首次权限请求暂时失败，随后同页面详情刷新成功。失败被折叠成 false；权限缓存虽更新，LaunchedEffect 的 manga ID/source 键不变，评论入口仍隐藏。
- 建议：将权限变为可观察状态，并区分明确禁止与加载失败。

### SOURCE-JM-01：默认公开 baseUrl 缺协议（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/jmcomic/JmcomicSource.kt:45`、`:584`。
- 触发及证据：默认域名下长按详情网页按钮。继承的 getMangaUrl 构造无协议 URL，OkHttp 抛异常；复制路径未捕获，打开和分享路径则失效。
- 建议：公开 baseUrl 规范化为含协议 URL，SDK 所需纯域名单独保存。

### SOURCE-JM-02：客户端重建后沿用旧认证标记（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/jmcomic/JmcomicSource.kt:410`、`:544`。
- 触发及证据：登录后修改代理、域名或模式。新客户端拥有新 CookieManager，但 authenticatedAccount 未清除，ensureLoggedIn 跳过登录；HTML 收藏还依赖新客户端未设置的用户名。
- 建议：认证状态绑定具体客户端实例，重建时同步失效。

### SOURCE-JM-03：评论分页混淆总条数和当前页条数（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/jmcomic/JmcomicSource.kt:260`；API 库 `jmcomic-core/src/main/java/io/github/jukomu/jmcomic/core/parser/HtmlParser.java:727`。
- 触发及证据：HTML 模式多页评论。解析器 total 为当前页条数，适配器按全局总数及每页 20 计算，通常第一页就判定没有下一页；API 模式 PAGE_SIZE_FORUM 实际为 10，也不匹配。
- 建议：分别定义 HTML/API 分页契约，获取真实 next 信息或保留继续探测能力。

### SOURCE-EH-01：收藏与搜索使用不同作品主键（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/source/builtin/ehentai/EhentaiSource.kt:141`、`:548`。
- 触发及证据：从搜索和远程收藏先后打开同一作品。前者保存 /comic/gid_token，后者保存完整 /g/gid/token/ URL；数据库按 source+url 区分，生成重复漫画并拆分进度。
- 建议：入口统一为一个稳定作品键，并为已有重复数据提供合并迁移。

## 详情、评论及远程收藏状态

### UI-01：评论分页的加载状态使请求取消自身（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/comment/MangaCommentScreen.kt:125`、`:159`、`:169`。
- 触发及证据：到底部请求下一页并发生挂起。isLoading 作为 LaunchedEffect 的键，loadComments 修改它引发 effect 重启，取消其正在执行的请求；finally 恢复状态后可能反复重试。
- 建议：滚动观察使用稳定 effect，加载状态纳入 snapshotFlow；分页 Job 独立管理并透传取消异常。

### UI-02：远程收藏旧分页混入新排序，产生重复 key（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/favorites/BaseRemoteFavoritesScreen.kt:193`、`:383`、`:420`。
- 触发及证据：旧排序分页未完成时切换排序，新首页先返回，旧页后追加。没有取消或请求代次校验，交集作品使用重复 URL key，可能导致 Compose 布局异常。
- 建议：刷新使旧页失效，校验代次并按 URL 去重。

### UI-03：选择章节把完整状态替换成过滤后列表（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/MangaViewModel.kt:982`、`:1035`。
- 触发及证据：启用章节过滤后长按选择。复制 processedChapters 并写回 chapters，隐藏章节从内存完整状态消失，直到数据库再次发射；继续阅读及包含隐藏章节的下载操作可能漏章。不会因此删除数据库章节。
- 建议：仅按 ID 更新完整列表中的选择状态。

### UI-04：评论刷新与分页无请求代次保护（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/comment/MangaCommentScreen.kt:129`、`:192`。
- 触发及证据：连续刷新或分页时刷新。独立 scope.launch 写同一 comments、currentPage 与 hasNextPage，旧响应可覆盖新首页或追加到错误列表，加载标记也会提前解除。
- 建议：统一管理刷新与追加任务，仅接收当前代次响应。

### UI-05：回复成功后已展开子回复仍用旧缓存（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/comment/MangaCommentScreen.kt:431`、`:613`。
- 触发及证据：展开回复后发送新回复，刷新首页。loadedReplies 只 remember(comment.id)，不随刷新失效；重新展开又仅在空列表时请求，新回复不出现。
- 建议：父列表刷新时显式失效或刷新对应回复缓存。

### UI-06：点赞状态仅保存在列表项，滚动后回退（P2，已有未提交改动）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/comment/MangaCommentScreen.kt:847`、`:857`。
- 触发及证据：PicACG 点赞成功后滚出组合范围再返回。仅按钮本地 displayedComment 改变，顶层 comments 未更新，重新组合恢复旧值；再次点击可能与服务端实际切换相反。
- 建议：成功后立即按 ID 更新共享评论状态，再显示提示。

### UI-07：发送成功回包会清空后来编辑的新草稿（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/comment/MangaCommentScreen.kt:252`、`:279`。
- 触发及证据：发送 A 期间继续编辑 B 或切换回复目标。A 成功后无条件清空当前 inputText 与 replyTarget，导致尚未发送内容丢失。
- 建议：仅在当前草稿仍等于发送快照时清空，或发送期间禁用编辑。

### UI-08：跟踪搜索旧查询覆盖新结果（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/manga/track/TrackInfoDialog.kt:783`、`:796`。
- 触发及证据：连续提交 A、B，B 先返回。旧任务未取消，A 后返回时覆盖结果及选择，界面查询与结果不一致。
- 建议：取消旧任务并验证查询代次。

### UI-09：要求登录的收藏页创建两个登录对话框（P3）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/favorites/BaseRemoteFavoritesScreen.kt:333`、`:455`。
- 触发及证据：未登录时打开要求登录的来源收藏页；return@Scaffold 只退出内容 lambda，外层第二个登录对话框仍执行。
- 建议：保留单一登录对话框状态与入口。

## 阅读器与归档

### READER-01：分享图片协程内异常没有被捕获（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt:890`。
- 触发及证据：已显示页的缓存被清除，或分享目录写入失败后分享/复制。try/catch 在 launchNonCancellable 外，无法捕获协程体内 page.stream()/ImageSaver 异常，进入未捕获异常处理。
- 建议：在协程体内捕获并报告失败。

### READER-02：解码失败页点击重试不重新下载（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/HttpPageLoader.kt:51`、`:118`；`viewer/pager/PagerPageHolder.kt:261`。
- 触发及证据：HTTP 成功但内容不可解码。页已标为 Ready，解码错误未改状态；retryPage 仅将 Error 改为 Queue，重试页被队列过滤丢弃。
- 建议：显式重试允许重置解码失败的 Ready 页并清除坏缓存。

### READER-03：条漫旧图片请求写入复用后的新页面（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/ReaderPageImageView.kt:301`、`:164`。
- 触发及证据：慢解码 A 页的 holder 回收并绑定 B 后，A 请求最后完成。Coil Disposable 被丢弃，recycle 不取消它；旧 target 向当前 view 写入 A 图片。
- 建议：保存并取消请求，回调校验页标识或加载代次。

### READER-04：章节加载失败后重试泄漏旧 loader（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/ChapterLoader.kt:46`；`model/ReaderChapter.kt:39`。
- 触发及证据：创建 loader 后 getPages 或空页检查失败，再重试。旧 loader 被覆盖但未 recycle，ArchivePageLoader 的映射及 HttpPageLoader 的独立 scope 无法由最终 unref 释放。
- 建议：失败时释放本次 loader，替换前明确释放旧实例。

### READER-05：归档 InputStream 忽略 off/len（P2）

- 位置：`core/archive/src/main/kotlin/mihon/core/archive/ArchiveInputStream.kt:38`、`:45`。
- 触发及证据：read(ByteArray(16),8,4)。wrap 正确设置 [8,12)，随后的 clear 却恢复 [0,16)，可能破坏调用者缓冲区并消费过多数据；len=0 也不再受保证。已用本地 Java 复现边界变化，未加载 native 归档库。
- 建议：传递受限 slice 并保持长度边界，处理零长度及参数校验。

### READER-06：EPUB 百分号编码资源路径无法定位（P2）

- 位置：`core/archive/src/main/kotlin/mihon/core/archive/EpubReader.kt:78`、`:109`。
- 触发及证据：归档实际文件含空格，manifest 或 img 引用使用 %20。路径仅文件拼接而不做 URI 解码，精确匹配失败；XHTML 路径还通过 !! 抛异常。
- 建议：按 EPUB URI 规则解析及解码，避免将加号误作空格。

### READER-07：工具栏切章把阅读时长记到下一章（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt:401`；`ReaderActivity.kt:750`。
- 触发及证据：在 A 阅读后用工具栏切到 B，再退出。此切章入口不调用自然切章路径的 updateHistory/restartReadTimer，A 的累计时长最终保存到 B。
- 建议：统一所有切章入口的旧章结算和新章计时。

### READER-08：并发翻页持久化允许旧页覆盖新页（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt:484`、`:569`。
- 触发及证据：快速翻页时多个独立 IO 不可取消协程乱序执行，旧事件可覆盖 currentPage、SavedState 及 last_page_read；数据库串行事务不保证事件顺序。
- 建议：翻页事件顺序更新内存，并由单消费者串行持久化；不能简单取最大值，否则破坏向后翻页。

## 公共网络、存储与平台兼容

### CORE-01：WebView 提供程序不可用导致应用启动崩溃（P1）

- 位置：`core/common/src/main/kotlin/eu/kanade/tachiyomi/network/AndroidCookieJar.kt:10`；`app/src/main/java/eu/kanade/tachiyomi/App.kt:112`。
- 触发及证据：WebView 被禁用、缺失或暂不可用。启动 eager 注入 NetworkHelper，CookieManager.getInstance 立即抛异常，早于 WebViewUtil 中的可用性检查。
- 建议：延迟并保护初始化，使用可控错误状态。

### CORE-02：清 Cookie 未匹配 Domain/Path，且名称未 trim（P2）

- 位置：`core/common/src/main/kotlin/eu/kanade/tachiyomi/network/AndroidCookieJar.kt:45`、`:47`。
- 触发及证据：在 www.example.com/account/profile 清除父域 example.com、Path=/ 的 Cookie。写入仅带名称的过期 Cookie 不匹配原作用域，仍保持登录；分号后空格还会妨碍 cf_clearance 名称匹配。
- 建议：trim 名称，采用能够正确处理 Cookie 作用域的清理策略。

### CORE-03：退出内置浏览器不销毁仍在窗口栈中的 WebView（P2）

- 位置：`app/src/main/java/eu/kanade/presentation/webview/WebViewScreenContent.kt:236`、`:349`。
- 触发及证据：关闭页面时栈未清空，onDispose 发现实例仍在栈中，只修改 content，跳过 destroy。使用的 compose-webview 释放回调不会额外销毁这些实例。
- 建议：组件退出时统一停止并销毁全部窗口，窗口切换与整体退出分别管理。

### CORE-04：SAF 目录可用空间检查被跳过（P2）

- 位置：`core/common/src/main/kotlin/eu/kanade/tachiyomi/util/storage/DiskUtil.kt:80`；`app/src/main/java/eu/kanade/tachiyomi/data/download/Downloader.kt:325`。
- 触发及证据：content:// 存储卷剩余不足 200 MiB。将 URI path 当文件系统路径交给 StatFs 失败返回 -1，下载器把 -1 当未知而继续，低空间保护不起作用。
- 建议：解析真实存储卷或查询提供方空间信息，不能直接使用 URI path。

### PLATFORM-01：图片分享通知通过广播启动 Activity（P2）

- 位置：`app/src/main/java/eu/kanade/tachiyomi/data/notification/NotificationReceiver.kt:133`、`:373`。
- 触发及证据：Android 12+ 点击图片已保存通知的分享操作。PendingIntent 广播中再 startActivity，受通知跳板限制拦截。
- 建议：直接使用 PendingIntent.getActivity。

### PLATFORM-02：更新安装入口缺少安装来源权限（P1）

- 位置：`app/src/main/AndroidManifest.xml:5`；`app/src/main/java/eu/kanade/tachiyomi/ui/more/NewUpdateScreenModel.kt:98`。
- 触发及证据：Android 8+ 中启用 updater 的构建下载完成后点击安装。Manifest 未声明 REQUEST_INSTALL_PACKAGES，安装调用链未检查或申请来源授权。Permissions.kt 虽有 canRequestPackageInstalls 封装，但没有调用者；五个 included API 工程是 JVM 库，不能补入 Android 权限。已有合并清单同样缺失该权限，但没有重新构建清单。
- 建议：声明安装权限，并在安装入口处理未知来源授权和返回后继续安装。

### PLATFORM-03：版本比较忽略高位下降（P2）

- 位置：`domain/src/main/java/tachiyomi/domain/release/interactor/GetApplicationRelease.kt:47`。
- 触发及证据：当前 0.20.4，远端 0.19.5。比较到 19<20 不结束，继续遇到 5>4 返回 true。本地独立演算已确认；短版本段还可能索引越界。
- 建议：第一个不同版本段立即决定大小，并规范化缺失段。

## 未计入确定缺陷的事项

- **笔记恢复：已撤回原 P1 判定。** 漫画 version 不代表笔记版本，copyFrom 与其他用户字段使用同一既有规则。旧 schema 缺失 notes 时清空本地笔记是可确认行为，但是否违反恢复语义需要明确产品约定。
- **手动数字滚轮：已撤回。** 依赖字节码显示 TextFieldState.text 的正常输入路径底层为 String，不能用声明的 CharSequence 类型推断比较必然失败。
- **评分首项：已撤回。** 首项表示未评分，打开时默认中值可能是既定交互，取消不会写远端；不足以证明错误覆盖有效评分。
- **深链接异常路径：当前内置来源均未实现 ResolvableSource。** DeepLinkViewModel 未捕获异常确实存在，但本应用当前来源无法到达网络解析分支，不计为当前可触发崩溃。直接分享链接退回关键词搜索属于能力缺口。
- **CT 不继承 App DoH/Cookie 配置：** 实现差异可确认，但需要结合站点解析失败或验证样本界定实际故障。
- 下载暂停/排序后旧任务尚未 join 即启动新任务，可能重叠写临时目录；需要可控并发复现。
- 归档映射关闭与活动流的 native 读取、阅读模式 runBlocking 与主线程事件消费、长图峰值内存，仍需设备及 native 验证。
- JM 评论 UP 是否支持取消点赞、评论楼层与服务端排序契约，缺少服务端语义证据，不作确定结论。

## 尚待完成的验证

- 已通过的 87 项现有测试不覆盖本报告全部触发场景；跳过的备份解码测试、完整 APK 打包和 Release 构建尚未验证。
- Android 设备上的 Worker 取消、Compose 重组/分页、存储重命名失败、WebView 不可用、通知跳板及安装权限复现。
- 五个 API 库的未覆盖线上响应、身份切换竞态与故障注入。完整覆盖不等同于已找尽所有 bug。
