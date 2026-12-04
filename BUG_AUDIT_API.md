# API 源码审查

本报告是 [App 审查报告](BUG_AUDIT.md) 的补充。五个 API 工程由主项目 settings.gradle.kts 第 55–59 行 includeBuild 接入，各安排一个独立 subagent 审查。

下文保留审查时的问题与触发条件；随后五个 API 工程已进入修复阶段。除明确注明的 4KHD 公开只读请求与离线验证外，未调用真实账号或线上写接口。条件输入类问题不代表当前上游一定返回该输入；“库接口”表示未发现当前 App 使用对应方法。

## 修复进度（2026-12-04）

| 范围 | 当前处理 | 修复后验证 |
| --- | --- | --- |
| PICA-01～10 | 已实现会话代次、配置快照、签名规范化、载荷/分页校验、日志处理及聊天串行生命周期；补齐锁外监听器通知、持久化成功后提交会话 | 主任务重新编译生产及全部离线测试，36/36 项 JUnit 通过；排除明确的线上 RealApiProbeTest |
| JM-01～14 | 已实现跨会话缓存隔离、收藏失效、禁止写操作重放、Cookie 作用域恢复、退出清理、响应校验及下载故障传播；GET 节点失败后独立认证再恢复，旧响应禁止写新会话 Cookie；Android 变体排除桌面图片实现 | 最终独立目录 Gradle JUnit 44/44 通过；节点恢复使用两个本地合成节点；含 JVM PNG 逐像素回归，Android/JVM JAR 与依赖边界检查通过 |
| CT-01～09 | 已实现响应 URL 解析、业务结构校验、Failure 边界、安全下载目录、来源校验及原子配置 | 主任务重新编译生产及全部测试，28/28 项 JUnit 通过，包含九类故障回归及六份 HTML 样本；脚本关闭线程资源 |
| EH-01、07～11 | 已实现逐跳目标/认证校验、真实预览页映射、缺页失败、嵌套 URL 编码、游标隔离及关键词单次解码 | 25 项 Python 离线测试通过，包含 9 项代理安全测试 |
| EH-02～06 | 已实现认证清理、Future 完成、共享元数据路由、错误页拒绝及 viewer 图片解析；补齐继承认证兼容、跨域敏感头及二进制图片类型回退 | 主任务从源码编译全部生产及测试 Java/Kotlin，64/64 项 JUnit 离线测试通过，0 失败/跳过 |
| FK-01～05 | 已实现原图保留、完整 URL 去重、客户端继承、子路径回退及错误对象拒绝 | 主任务重新编译当前源码并运行离线回归通过；CI 内快照也已编译回归通过 |

原工作区和 API 仓库的修改尚未提交或发布；App 默认本地组合构建使用相邻工作区源码。CI 通过 `api/patches/manifest.json` 对四个固定远端基线应用完整修复补丁，校验补丁 SHA-256 和结果 Git tree，因此无需等待远端 API 发布即可取得本轮完整修复。FourKHD 使用仓库内源码快照。

### 修复后可复跑入口

以下命令分别在对应 API 工程根目录执行；使用本地合成响应或已记录 HTML，不需要真实账号。

| 工程 | 命令 | 当前证据 |
| --- | --- | --- |
| PicACG | `powershell -NoProfile -ExecutionPolicy Bypass -File tests/run-offline-junit.ps1` | 主任务复跑 36 项通过；含原 16 项回归，排除 RealApiProbeTest；保留 tests/run-offline.ps1 最小入口 |
| CT | `powershell -NoProfile -ExecutionPolicy Bypass -File tests/run-offline-kotlin.ps1` | 主任务复跑 28 项通过；保留 src/test/run-offline-regression.ps1 九类故障/六份样本最小入口 |
| EH Python | `uv run --offline --no-project --with requests --with flask --with beautifulsoup4 --with pillow --with cachetools python -m unittest discover -s tests -v` | 主任务复跑 25 项通过 |
| EH Kotlin/Java | `tests/run-offline-kotlin.ps1 -CacheRoots @("$env:USERPROFILE/.gradle/caches/modules-2/files-2.1", "$env:USERPROFILE/.m2/repository", "$env:LOCALAPPDATA/Temp/opencode")` | 主任务复跑 64 项通过；JDK 17、真实 MockWebServer/JUnit，禁止非本机网络；执行策略仅当前进程 Bypass，详见库内 tests/README.md |
| JM | `powershell -NoProfile -ExecutionPolicy Bypass -File tests/run-offline.ps1` | 主任务复跑 43 项通过；脚本复用已有 core Kotlin 编译产物，Java API/core 从源码编译 |
| FourKHD | `powershell -NoProfile -ExecutionPolicy Bypass -File tests/run-offline.ps1` | 相邻库、仓库内快照均编译回归通过；5 个生产源码文件 hash 一致 |

API 主代码也经 App 组合 Gradle 构建编译通过。新增独立检出验证：从固定基线重新 clone 并应用上述补丁，不复制原项目编译产物，`--no-build-cache` 从源码编译 Kotlin/Java；App/数据层 233 通过、1 跳过。四库实际 Gradle 测试 `BUILD SUCCESSFUL in 1m 16s`，XML 确认 PicACG **36**、CT **28**、EH **64**、JM **43** 项通过、无失败/跳过。同目录 Python 25 项通过，使用 `api/patches/eh-test-requirements.txt` 固定实际验证的依赖版本。Gradle 命令和目录见 [App 构建记录](BUG_AUDIT.md#修复后构建记录)。首次离线执行仅因缺少测试依赖 JAR 失败，随后正常解析依赖完成测试。

App 与 API 的最终组合命令（含新增 JVM PNG 回归）**BUILD SUCCESSFUL in 9m 26s**，309 项任务（252 执行、57 up-to-date）；总体 XML 为 **405 通过、1 跳过、0 失败/错误**。加此前同目录 Python 25 项，共 **430 通过、1 跳过**，未将多次执行相同用例重复累计。补丁工具的 5 项 Git 回归另计，已在独立目录再次全部通过。最终组合日志为 App 报告所列 `sh_24018a6b9001Nq6aKNPInkMRPQ.out`。

随后完整 CI 检查发现的全仓库格式问题已修正，真实 `spotlessCheck` 通过；Jasmine 默认关闭上游 Firebase，安装自有配置后显式启用。Release R8 又确认 JM 携带桌面 AWT/ImageIO 依赖，现已新增 Android 专用 API/runtime 变体：Android JAR 排除 AWT、依赖排除桌面 WebP，默认 JVM 保留二者。真实 `checkAndroidImageBoundary` **BUILD SUCCESSFUL in 36s**，检查两份 JAR 和实际依赖图；CI 已接入。另新增真实 PNG 像素重组回归，验证默认 JVM 无 Android 支持时的处理器加载。JM 补丁新增 `jmcomic-core/build.gradle`，在新 clone 固定基线后 SHA-256 / Git tree 校验通过，结果 tree 为 `f89da51aa3e57706fb7e1302f4fa3b97d2177100`。App 的 Release 编译和运行时依赖图已分别确认选择 `androidApiElements`、`androidRuntimeElements`，包含直接和经 android-support 的传递路径。最终完整 `spotlessCheck assembleRelease -Pdist=ci` **BUILD SUCCESSFUL in 10m 45s**；五个 APK 验签通过，DEX 含 Android 处理器、不含 AWT/桌面 WebP/Firebase 类，正确 SPI descriptor 保留。产物是本机 debug 证书签名的 Release，设备 SPI 加载未验证。详见 [最终产物验收](BUG_AUDIT.md#最终-release-与产物验收2026-12-04)。

JM 的 Gradle 回归仅包含 `*RegressionTest`、`RequestRetrySafetyTest`、`ClientInitializationRetryTest`；PicACG 排除 `RealApiProbeTest`，仍不声称所有线上诊断均通过。单元测试与上述实际 Release 构建分别记录；GitHub Linux runner 和设备验证仍未执行。下文是原审查记录，位置行号对应修复前版本；以顶部状态表及后续测试证据判断当前状态。

修复后实际执行汇总：PicACG 36、CT 28、EH Kotlin/Java 64、JM 44 项 JUnit，加 EH Python 25 项，共 **197 项通过、0 失败/跳过**；FourKHD 为独立断言回归，不混计 JUnit 数量。JM 运行选定离线回归，未运行 `RawApiDumpTest`、`ImageLoadDiagTest` 等线上诊断，也不是 JM 全量测试。所有持久脚本均校验编译/测试退出码；CT、PicACG、EH 全测试入口使用 JDK 17 限制连接到 loopback。

JM 节点恢复仅适用于 GET、会话代次未变化且当前进程仍持有登录密码的情况；候选节点使用空 CookieJar 独立认证，成功后发布会话。POST 及仅通过 Cookie 恢复、没有密码的会话不会自动重登。恢复期间登录/退出可能等待候选请求超时；直接修改公开 CookieManager 不受内部会话代次约束。

优先级采用与主报告相同的 P1/P2/P3；同一根因在 API 与 App 层有不同后果时交叉引用，不能把条目数量直接等同于独立根因数量。

## PicACG

根目录：`F:/projects/Java/PicACG-Api-Java`。下列 Kotlin 文件均相对 `src/main/kotlin/com/picaapi/`。

### PICA-01：迟到的登录恢复已注销会话或覆盖新账号（P2，App 可达）

- 位置：`PicaClient.kt:420`；`PicaAsyncClient.kt:53`；`Pica.kt:104`。
- 触发及证据：登录 A 未完成时注销或改登 B，A 最后返回。成功处理无条件更新 authorization；全局入口还使用当前 tokenStore/client 持久化旧响应，没有会话代次检查。
- 建议：登录、注销与初始化统一维护会话版本，迟到响应不得修改当前会话。

### PICA-02：配置、请求地址与网络客户端不是一致快照（P2，App 可达）

- 位置：`PicaClient.kt:103`、`:133`、`:214`。
- 触发及证据：请求构建或排队时修改服务器、DNS 或 TLS 配置。config 与 httpClient 分步替换，签名拦截器又重新读取当前 config，旧地址可能因不匹配新前缀而不签名，新地址可能使用旧网络策略。
- 建议：原子发布配置和客户端，请求及签名使用同一份捕获状态。

### PICA-03：合法但未规范化的 baseUrl 导致跳过签名（P2，条件输入）

- 位置：`PicaClient.kt:135`；`PicaConfig.kt:55`。
- 触发及证据：配置 `https://EXAMPLE.COM:443/`。OkHttp 规范化域名和默认端口，结果与原字符串 startsWith 比较失败，API 请求不再注入签名。
- 建议：入口转换为 HttpUrl，使用规范化 origin 与路径匹配。

### PICA-04：空载荷被包装为非空类型 Success（P2，App 可达、条件响应）

- 位置：`PicaClient.kt:265`、`:320`。
- 触发及证据：需要载荷的接口返回空 2xx、data:null 或缺失 data。强转 null as T 后返回 Success，调用方 getOrThrow 不报协议错误，随后访问字段才空指针；登录还会在包装之外访问 token。
- 建议：只有明确的 Unit 接口允许空响应，其他接口验证载荷及登录 token。

### PICA-05：图片分页异常被当成完整成功结果（P2，App 可达、条件响应）

- 位置：`PicaClient.kt:668`。
- 触发及证据：中间页缺分页对象/docs，或声明仍有后页却返回空 docs。循环直接 break 后返回 Success(allPages)，App 阅读器得到残缺章节且不重试缺页。
- 建议：校验分页结构与一致性，异常时返回 Failure，不能静默提交部分结果。

### PICA-06：自定义图片 CDN 与 path 直接拼接（P2，库配置接口）

- 位置：`PicaImages.kt:29`。
- 触发及证据：CDN 前缀 `https://cdn.example.com`、path 为 `abc.jpg`，生成错误主机地址；配置完整 CDN 时仍提前要求 fileServer 非空。当前 App 默认未设置自定义 imageServer。
- 建议：规范化分隔符，选择 CDN 后再验证回退地址需要的字段。

### PICA-07：BODY 日志包含密码与令牌（P2，需启用日志）

- 位置：`PicaClient.kt:122`。
- 触发及证据：enableLogging=true 后登录。未脱敏的 BODY 拦截器记录登录密码、响应 token 和鉴权头。默认关闭，当前 App 没有开启此开关。
- 建议：排除鉴权请求/响应体，对 authorization 脱敏。

### PICA-08：全局初始化用空存储覆盖显式令牌（P2，库配置接口）

- 位置：`Pica.kt:80`。
- 触发及证据：调用 Pica.init，config 提供 authorization，而 tokenStore 为空。构造后立即 updateAuthorization(null)，丢失调用者令牌。
- 建议：明确配置与存储优先级，存储为空时保留显式配置。

### PICA-09：聊天室并发连接遗留失去引用的 socket（P2，仅库聊天室）

- 位置：`ChatroomClient.kt:90`、`:118`。
- 触发及证据：两个 connect 交错完成各自 disconnect 后创建 socket，后者覆盖字段，前者仍连接；后续 disconnect 只能关闭一个，旧回调还能修改共享状态。
- 建议：串行管理连接生命周期，回调校验连接实例或代次。当前 App 未使用聊天室。

### PICA-10：解析失败丢失已经收到的 HTTP 状态（P3）

- 位置：`PicaClient.kt:272`、`:331`；`PicaResult.kt:40`。
- 触发及证据：HTTP 响应已收到，但 JSON 损坏或类型错误。外层 catch 返回 httpCode=null，被 isNetworkError 误归类为连接故障。
- 建议：响应读取后保留状态和脱敏诊断信息，独立表示协议解析失败。

## JMComic

根目录：`F:/projects/Java/JMComic-Api-Java`。`core/` 以下代表 `jmcomic-core/src/main/java/io/github/jukomu/jmcomic/core/`；`api/` 代表 `jmcomic-api/src/main/java/io/github/jukomu/jmcomic/api/`。

### JM-01：账号切换复用旧账号详情和收藏缓存（P1，App 可达）

- 位置：`core/client/AbstractJmClient.java:1306`、`:1325`；`core/client/impl/JmHtmlClient.java:185`。
- 触发及证据：A 获取详情/收藏后，同客户端登录 B。缓存仅按漫画 ID 或目录/页码区分，登录/登出不失效；App 根据旧 isFavorite 决定是否 toggle，可能跳过操作或反向修改 B 的收藏。
- 建议：按账号与会话版本隔离缓存，防止旧请求写回。

### JM-02：HTML 收藏成功后详情缓存未失效（P2，App 默认模式可达）

- 位置：`core/client/impl/JmHtmlClient.java:90`、`:376`；App `JmcomicSource.kt:599`。
- 触发及证据：详情先缓存，收藏 toggle 成功后 App 再次校验。API 不更新或失效缓存，校验必然仍读旧状态并报 favorite state did not update；远端可能已成功。
- 建议：变更成功后失效详情与收藏列表，再获取最终状态。

### JM-03：自动重放非幂等 POST（P1，App 可达）

- 位置：`core/net/interceptor/RetryAndDomainRedirectInterceptor.java:46`、`:128`；`core/client/impl/JmApiClient.java:891`。
- 触发及证据：服务端已提交收藏 toggle/评论，但响应丢失或返回可重试错误。拦截器不判断方法或幂等性直接重发，可能重复评论或再次 toggle 抵消首次操作。
- 建议：仅默认重试幂等请求，写操作使用幂等键、显式目标状态或事后查询。

### JM-04：登录绑定节点后网络故障不再切换（P2，API 模式可达）

- 位置：`core/client/impl/JmApiClient.java:408`；`core/client/AbstractJmClient.java:1252`；`core/net/interceptor/RetryAndDomainRedirectInterceptor.java:49`。
- 触发及证据：登录节点 A 随后不可达而 B 正常。URL 被固定为 loginHost，拦截器只对占位符选择节点，于是持续重试 A；业务“请先登录”恢复逻辑不处理网络故障。
- 建议：故障时重新选节点并建立对应会话，再重建原请求。

### JM-05：会话导出丢 Cookie 域，恢复后不发送（P2，仅库会话接口）

- 位置：`core/client/AbstractJmClient.java:1161`、`:1141`。
- 触发及证据：extractSession 后 restoreSession。版本 0 Cookie.toString 仅含名称和值，恢复 add(null,cookie) 丢失域关联；本地 JDK 合成 Cookie 验证请求头为空，而库仍标记已登录。
- 建议：结构化保存 Cookie 的域、路径、期限、安全属性及节点。App 当前不调用该接口。

### JM-06：远端退出失败后本地鉴权 Cookie 未清除（P2，仅库退出接口）

- 位置：`core/client/AbstractJmClient.java:1228`；`core/client/impl/JmApiClient.java:670`；`JmHtmlClient.java:566`。
- 触发及证据：logout 网络失败。finally 清用户名/密码缓存，但不清 Cookie、节点和用户缓存，后续请求仍可能以旧身份鉴权。App 当前退出流程不调用该方法。
- 建议：无论远端结果如何都清除本地会话和用户缓存。

### JM-07：资源不存在异常被同方法解密 catch 吞掉（P2，App API 模式可达）

- 位置：`core/net/model/JmApiResponse.java:52`；`api/exception/ResourceNotFoundException.java:9`。
- 触发及证据：解密数据满足不存在检测，如 name:null、images:[]。主动抛出的 ResourceNotFoundException 继承 JmComicException，被后面的同类 catch 捕获，详情/图片可继续按空数据解析。
- 建议：将不存在检测移出解密异常范围，用 JSON 字段判定。

### JM-08：全节点失败的状态回退修改不可变 Map（P2，仅库状态接口）

- 位置：`core/client/AbstractJmClient.java:323`。
- 触发及证据：所有节点探测失败，allDeadFallback 对 Map.copyOf 的 entry 调用 setValue(-1)，抛 UnsupportedOperationException。JDK 合成 Map 已验证不可变行为。
- 建议：构造最终 Map 或先使用可变副本。

### JM-09：小说列表忽略页码（P2，仅库小说接口）

- 位置：`core/client/impl/JmApiClient.java:953`。
- 触发及证据：请求第 2 页等后页，实际只提交排序和时间戳，没有 page，所有页表达相同列表位置。
- 建议：传递页码并验证响应页码。

### JM-10：图片网络 IOException 跳出全部 CDN 候选（P2，仅库下载器）

- 位置：`core/download/task/ImageDownloadTask.java:156`、`:188`。
- 触发及证据：首个 CDN 连接或读取抛 IOException，后续 CDN 正常。候选循环只捕获 ResponseException/NetworkException，普通 IOException 直接退出，不会切换。
- 建议：网络 IO 失败进入候选切换，取消/暂停则立即终止。

### JM-11：章节详情失败不计入整本下载失败（P2，仅库下载器）

- 位置：`core/client/AbstractJmClient.java:802`、`:911`；`api/download/DownloadResult.java:45`。
- 触发及证据：getPhoto 失败仅记日志并 continue，没有失败项；即使全部章节失败，也可能以零文件零失败返回 isAllSuccess=true。
- 建议：结果包含章节级失败并参与整体成功判定。

### JM-12：业务错误码被 HTTP 200 替代（P2）

- 位置：`core/net/model/JmApiResponse.java:42`；`core/net/model/JmResponse.java:50`。
- 触发及证据：HTTP 200、JSON code 非 200。子类判失败，父类用 HTTP code 构造 ResponseException，导致 errorCode=200，丢失业务分类。
- 建议：分别保存 HTTP 状态、业务码及错误消息。

### JM-13：纯 URL 图片下载进入解密时解析空 ID（P2，仅库下载器）

- 位置：`core/client/AbstractJmClient.java:527`；`jmcomic-android-support/src/main/java/io/github/jukomu/jmcomic/android/support/AndroidImageProcessor.java:28`。
- 触发及证据：纯 URL 接口构造空 photoId/scrambleId，普通非 GIF 图片进入处理器后 parseInt 空值，抛 NumberFormatException。
- 建议：纯 URL 模式只下载原图，或显式要求解密元数据。

### JM-14：节点列表与计数表分步更新，读端可见空项（P2，库并发条件）

- 位置：`core/net/provider/JmDomainManager.java:114`、`:70`。
- 触发及证据：更新节点列表与 getBestDomain 并发，新节点尚未建立计数时被读取并解引用 null。未发现 App 正常界面主动刷新节点列表。
- 建议：构建完整不可变节点状态后原子替换。

## CT / CosplayTele

根目录：`F:/projects/Java/CT-Api-Java`。文件相对 `src/main/kotlin/com/ctapi/`。

### CT-01：相对链接和镜像域名被过滤（P2，App 可配置触发）

- 位置：`CTParser.kt:32`、`:65`。
- 触发及证据：自定义镜像返回自身域名文章或相对 href。Jsoup.parse 未传基址，abs:href 为空；绝对地址又要求包含硬编码 cosplaytele.com，最终成功空列表。
- 建议：使用实际响应 URL 作为基址，按配置校验主机。

### CT-02：详情图片保留相对 URL（P2，条件页面）

- 位置：`CTParser.kt:266`、`:290`。
- 触发及证据：img src 或链接为 /uploads/a.webp、//cdn.example/a.webp。虽然 DOM 有基址，仍取原属性，App 原样传给 OkHttp，无法构建有效请求。
- 建议：所有图片统一解析为绝对 HTTP(S) URL。

### CT-03：200 维护/验证页被当成成功业务数据（P2，条件响应）

- 位置：`CTClient.kt:130`；`CTParser.kt:138`。
- 触发及证据：列表无文章时成功空列表，详情任意 h1/title 均可生成正常标题，不验证业务 DOM。App 接受并标记已初始化，可能覆盖元数据或生成无图片章节。
- 建议：识别错误页，区分合法无结果与不可识别响应。

### CT-04：热门接口解析异常绕过 Failure（P2，App 可达、条件响应）

- 位置：`CTClient.kt:235`；`CTParser.kt:377`；`CTResult.kt:143`。
- 触发及证据：HTTP 200 非 JSON、link:null 或错误类型。结果 map 的解析在传输 catch 之外，异常直接抛出或异常完成 future，而不返回 CTResult.Failure。
- 建议：解析边界捕获协议错误并保留 HTTP 状态，验证 null/类型。

### CT-05：标题为点路径时下载越出父目录（P2，仅库下载器）

- 位置：`CTDownloader.kt:79`、`:247`。
- 触发及证据：post.title=".."，净化后仍为 ..，File(parentDir,folderName) 指向父目录外，图片及 info.txt 可写到错误位置。本地路径计算已验证。
- 建议：拒绝点路径，并验证规范化目标严格位于根目录内。

### CT-06：重名目录静默复用其他相册的图片（P2，仅库下载器）

- 位置：`CTDownloader.kt:247`、`:204`。
- 触发及证据：同名文章或净化后同名，如 A:B、A?B。目录只依赖标题，图片按序号，已有非空文件直接跳过；第二篇元数据更新但图片仍属第一篇。
- 建议：目录加入稳定文章 ID，断点恢复验证来源身份。

### CT-07：并发更新配置留下持久混合状态（P2，库并发条件）

- 位置：`CTClient.kt:66`。
- 触发及证据：A 发布配置后慢建客户端，B 完成配置与客户端，A 最后覆盖客户端，留下配置 B+客户端 A。volatile 不保证两个字段组合原子性；App 存在更新入口，但正常 UI 是否并发尚未复现。
- 建议：构建后原子发布配置与客户端整体快照。

### CT-08：完整详情 URL 的查询值被末尾斜杠改变（P3，仅完整 URL 输入）

- 位置：`CTClient.kt:416`。
- 触发及证据：输入 https://cosplaytele.com/post-a?preview=1，字符串末尾补 / 后查询变 preview=1/。App 通常传 slug，影响较小。
- 建议：通过 HttpUrl 单独修改路径。

### CT-09：热门文章 ID/日期实际来自封面附件（P3，仅相关字段消费者）

- 位置：`CTParser.kt:403`；`CTClient.kt:231`。
- 触发及证据：从 featuredmedia 的 id/date 填入文章 CTPost.id/date，两者分别是附件身份与上传日期。App 列表当前不使用这些字段。
- 建议：读取文章顶层字段，缺失时保留空值。

## E-Hentai

根目录：`F:/projects/Java/Ehentai-api-Java`。Kotlin 文件相对 `src/main/kotlin/com/ehapi/`；`index.py` 位于工程根目录，是可选自建服务，不等于默认直连模式。

### EH-01：图片代理向任意目标地址转发认证 Cookie（P1，可选自建服务）

- 位置：`index.py:636`、`:559`、`:1011`。
- 触发及证据：携带账号 Cookie 请求 /image/proxy?url=外部地址。get_request_context 把完整 Cookie 放进普通 headers，requests.get 将其发送给传入 URL，没有目标域限制。图片 CDN 与任意可控目标均可能收到凭据。
- 建议：图片代理默认剥离认证 Cookie，认证仅发送给明确允许的官方域；限制目标及重定向。未发送真实 Cookie 验证。

### EH-02：清空 Cookie 后共享 CookieJar 重新带入旧鉴权（P2，App 配置路径可达）

- 位置：`EhClient.kt:122`、`:95`。
- 触发及证据：继承 jar 存在旧认证项，调用 updateCookie(null) 或新串缺少旧字段。仅移除 supplied 中同名项，旧鉴权仍可由 CookieJar 写回请求头。App 使用共享 network.client；其 logout 另有清理，不能断言正常 logout 必然失败。
- 建议：认证字段使用唯一来源，清除时排除 inheritedJar 中全部认证字段。

### EH-03：异步 body 读取异常使 Future 永不完成（P2，仅库异步接口）

- 位置：`EhClient.kt:228`、`:243`。
- 触发及证据：头已收到，body.string 超时或读取失败。读取在解析 catch 之外，onResponse 未处理，future.complete 无法执行。App 目前主要使用同步入口。
- 建议：覆盖读取与解析全过程，保证每条路径完成 Future，并绑定取消。

### EH-04：异步元数据未处理 Ex 路由与条目错误（P2，仅库异步接口）

- 位置：`EhAsyncClient.kt:179`、`:190`；对照 `EhClient.kt:643`、`:657`。
- 触发及证据：Ex 专属画廊或 gmetadata 条目含 error。异步固定使用 officialApiUrl，且可把错误条目解析为成功对象，同步实现已经区别处理。
- 建议：共享路由与元数据校验实现。

### EH-05：200 错误页被解析成正常画廊或空搜索（P2，App 可达、条件响应）

- 位置：`EhClient.kt:371`、`:436`；`parser/EhParser.kt:148`。
- 触发及证据：登录、权限、维护、风控页面返回 200。缺少业务结构检查，详情可默认 Gallery gid、0 页、1 章，元数据失败还回退到此解析。
- 建议：验证必要 DOM，保留鉴权和限流失败，避免伪造成功结果。

### EH-06：库下载器将 viewer HTML 写成图片（P2，仅库下载器）

- 位置：`EhDownloader.kt:202`；`parser/EhParser.kt:257`。
- 触发及证据：getComicImages 返回 /s/... 阅读器 URL，downloadChapter 直接下载，不调用 resolveViewerImage 或验证图片类型。App 自有 reader 已专门解析 viewer URL。
- 建议：解析最终图片地址，验证 Content-Type，再保存。

### EH-07：Python 固定每预览页 20 张导致虚拟章节跳页（P2，可选自建服务）

- 位置：`index.py:536`、`:577`。
- 触发及证据：账号设置每预览页 40 张，虚拟章仍 20 张。第二章请求 p=1 并取前20张，得到41–60，漏21–40；Kotlin 直连已动态计算。
- 建议：按真实预览页大小推导页号和偏移。

### EH-08：Python 解析失败图片被静默删掉（P2，可选自建服务）

- 位置：`index.py:529`、`:546`。
- 触发及证据：某 viewer 请求超时/限流/解析失败，None 被过滤；返回成功短列表，上层还可能把数量不足视为章节结束。
- 建议：保留页号与失败信息，缺页时返回失败或允许逐页重试。

### EH-09：代理 URL 未编码嵌套图片 URL（P2，可选自建服务）

- 位置：`index.py:527`、`:897`。
- 触发及证据：原图地址查询含 & 或 fragment，直接拼接到 ?url= 后，Flask 解析时截断嵌套参数，丢失图片签名或路径语义。
- 建议：所有代理 URL 通过 urlencode 构造。

### EH-10：搜索游标缓存跨身份与站点复用（P2，可选自建服务）

- 位置：`index.py:864`、`:868`。
- 触发及证据：不同账号或 E/Ex 搜索同词，缓存仅按关键词与页码区分，后者用前者边界 ID 翻页，造成漏项/重复/提前结束。不能据此推断泄露另一账号受限内容。
- 建议：按身份、站点及完整筛选隔离游标，刷新第一页时使后续游标失效。

### EH-11：关键词重复 URL 解码改变搜索内容（P3，可选自建服务）

- 位置：`index.py:54`、`:860`。
- 触发及证据：用户输入字面 literal%41，Flask 已完成传输解码，后续再次 unquote 将其改为 literalA。
- 建议：直接使用 request.args 提供的字符串，不重复启发式解码。

## FourKHD

根目录：`F:/projects/Java/FourKHD-Api-Java`。文件相对 `src/main/kotlin/com/fourkhd/`。

### FK-01：强制换图片 CDN，把有效图片变为 404（P1，App 可达、公开样本已观测）

- 位置：`FourKhdClient.kt:109`、`:111`；App `FourKhdSource.kt:94`。
- 触发及证据：公开文章 ID 75092 正文首图，原 i0.wp.com/pic.4khd.com 地址 GET 200、image/jpeg，强制替换的 img.uuss.uk 地址 GET 404；加文章 Referer 仍 404。App 只获得替换地址，重试仍访问同一坏地址。
- 建议：保留原 URL；备用 CDN 作为失败后可切换候选，不能覆盖唯一原地址。
- 观测限制：发生于本会话，环境日期 2026-12-04，未保存具体时间戳；不保证未来请求仍相同。未访问账号或写接口。

该公开样本的完整地址如下。此前 GET 使用源码默认 User-Agent；第三次请求额外带文章 Referer。另一文章只做过 HEAD，不计为第二个 GET 样本。

```text
原地址（GET 200，image/jpeg）：
https://i0.wp.com/pic.4khd.com/-k5RT1aVDZbk/aw_VUhBahLl/AAAAAAAE3iE/73hy8eWcC4o8_cgNft1MfgQ7NrD4UP_7ACNcBGAsYHQ/w1300-rw/-cheongsam-4khd.com-001.webp?w=1300

改写地址（GET 404，text/html; charset=UTF-8；增加 Referer 后仍为 404）：
https://img.uuss.uk/-k5RT1aVDZbk/aw_VUhBahLl/AAAAAAAE3iE/73hy8eWcC4o8_cgNft1MfgQ7NrD4UP_7ACNcBGAsYHQ/w1300-rw/-cheongsam-4khd.com-001.webp?w=1300
```

### FK-02：按去掉全部 query 的 URL 去重，丢失不同图片（P2，条件输入）

- 位置：`FourKhdClient.kt:102`、`:117`。
- 触发及证据：正文同时含 image.jpg?page=1 和 image.jpg?page=2，canonicalUrl 删除 query 后 distinctBy 只保留一张。本地内存响应验证；未确认当前站点使用此类地址。
- 建议：按完整 URL 去重，至多删除明确不影响身份的参数。

### FK-03：更新配置丢失注入网络客户端（P2，仅库更新配置接口）

- 位置：`FourKhdClient.kt:24`。
- 触发及证据：构造时传入 baseClient，updateConfig 调用 buildClient(newConfig,null)，注入的代理、DNS、CookieJar 和拦截器丢失。内存验证拦截器由1变0；App 当前未调用 updateConfig。
- 建议：保存并继承原基础客户端。

### FK-04：旧 REST 路由回退丢失安装子目录（P2，App 自定义镜像可达）

- 位置：`FourKhdClient.kt:127`。
- 触发及证据：baseUrl=https://example.test/blog 且只能使用旧路由。首次为 /blog/wp-json/...，回退却变为 /index.php?...，丢失 /blog；本地拦截器已捕获两次请求。
- 建议：按配置基础路径构建 index.php，保留查询参数。

### FK-05：200 JSON 错误对象变成成功空列表（P3，条件响应）

- 位置：`FourKhdClient.kt:43`。
- 触发及证据：返回 {"code":"blocked","message":"error"}，对象无 id，parsePost=null 后 listOfNotNull 变为空列表，成功返回；本地内存响应验证，未在线上观察此样本。
- 建议：列表端点校验数组，错误对象转 Failure。

4KHD 本地运行验证使用已有 `build/libs/fourkhd-api-1.0.0.jar`。后续 javap 核对上述分支与当前源码语义一致，未重新构建整个 JAR；本次核对文件 SHA-256 为 `3B79BDC479146E17B40FEF144D8BCB00F3D7FCB3CEDDE7516A002D55F763542C`。不能把此哈希当作历史执行时文件身份的独立证明。

## 待验证或未计为确定缺陷

- PicACG/CT 的异步 Future 取消不传递到底层 Call：行为可确认，但未明确取消契约，记录为生命周期风险；当前 App 主要使用同步接口。
- PicACG 自定义 DNS 覆盖 CDN 的部署兼容性、重定向签名；缺少当前服务端或配置样本。
- JM 服务端时间偏移未用于签名、Android 图片处理异常路径 Bitmap 回收；需要服务端时间窗口或设备证据。分块余数算法未发现确定错误。
- CT 图片无条件去掉尺寸和 -scaled 后缀：需确认原始文件不存在的样本；验证 Cookie 是否必需也未证实。
- E-Hentai category 查询语法、配额占位图、身份切换后在途请求写回游标，需要脱敏真实响应或竞态验证。
- 4KHD srcset/无扩展名/混合图片链接的解析覆盖、缺少 X-WP-TotalPages、title:null 的错误包装：特定输入可以展示边界行为，但未确认现有文章/标准响应出现这些输入。
- 普通响应关闭路径大多使用 use。未把“没有显式 close 但读取方法已经关闭资源”误报为泄漏。
