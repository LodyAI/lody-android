# Android 图片加载迁移 Coil 3 方案

> 基于 `upstream/main` 提交 `b1f5d4b`（含 #187 本地附件持久预览、#197 有界 `Media` 自动重试、#216 折叠屏布局与 #217 披露切换无跳位优化）｜状态：Coil 3 迁移、`SessionThumbnailFetcher` 磁盘复用 / 卡片尺寸采样 / 150ms 防闪圈优化，以及会话电脑项目文件图片预览的进程内 SWR 缓存已完成；本地构建、单测与 Lint 通过，Coil 3 迁移另经 `Pixel_10_Pro` 模拟器含图会话重进、大图预览与冷重启磁盘缓存验证

---

## 1. 背景与现状盘点

当前客户端存在 **3 套独立的手搓图片加载与缓存管线**，各自维护解码逻辑与软件位图内存缓存：

| 维度 | 管道 A：公开头像 & 仓库图标 | 管道 B：会话远端图片（用户/Agent） | 管道 C：Composer 本地待上传图片 |
| :--- | :--- | :--- | :--- |
| **核心文件** | [`Avatar.kt`](../app/src/main/kotlin/app/lody/android/home/Avatar.kt)<br>`AvatarDiskCache.kt`（已移除）<br>[`RepositoryIcon.kt`](../app/src/main/kotlin/app/lody/android/home/RepositoryIcon.kt) | [`SessionImages.kt`](../app/src/main/kotlin/app/lody/android/chat/SessionImages.kt)<br>[`ImageViews.kt`](../app/src/main/kotlin/app/lody/android/chat/ImageViews.kt) | [`ComposerAttachments.kt`](../app/src/main/kotlin/app/lody/android/chat/ComposerAttachments.kt)（`LocalAttachmentImages`） |
| **数据源 / 网络** | `HttpURLConnection`（仅 HTTPS、禁跨协议重定向、2 MiB 上限） | `OkHttpClient` + `AccountController.withVerifiedAccount`（禁重定向、无 Cookie、32 MiB 上限） | 本地 `ContentResolver`（`content://` URI） |
| **内存缓存** | `LruCache(48)`（按条数计） | `LruCache` 48 MiB 位图 + 16 MiB 原图字节 | `LruCache` 12 MiB 缩略图 + 32 MiB 大图 |
| **磁盘缓存** | `avatars-v1`（16 MiB / 128 文件，24h SWR） | 无 | 无 |
| **EXIF 方向修正** | 无（`BitmapFactory` 直接解码） | 无（`BitmapFactory` 直接解码） | 有（API 28+ `ImageDecoder` / API 26–27 手写 `ExifInterface` 8 态） |
| **按显示尺寸采样** | 固定 `TARGET_PX = 128` | 固定 `maxSide = 1536` / `4096`（小缩略图 `112×76 dp` 也按 1536 解码） | 固定 `384` / `4096` |
| **登出清理** | 不清理（公开头像） | 未接入 `beforeAccountChange` | 已接入 `LocalAttachmentImages.clear()`（[`LodyApplication.kt`](../app/src/main/kotlin/app/lody/android/LodyApplication.kt#L145)） |
| **调用范围** | 9+ 页面（含 `TodayBars`、`WorkspaceMembersScreen` 等） | `ImageViews.kt`、`ImageDebugScreen.kt` | `ChatScreen` / `CreateSessionScreen` 的附件条与预览 |

### 现有实现主要痛点

1. **内存孤岛且不响应系统回收**：三套静态 `LruCache` 合计上限达 **`108 MiB + 48 条`**（全部为软件位图），彼此不共享配额，也不响应 `onTrimMemory` / 低内存回调；且管道 B 尚未接入登出清理。
2. **会话图片缺少磁盘缓存**：每次重启 App 后，历史会话中的图片都需要重新下载解码，首屏加载慢。
3. **能力缺失与重复造轮子**：管道 A/B 缺少 EXIF 方向修正与并发在途请求合并，小尺寸缩略图未按视图约束降采样；管道 C 单独维护了约 120 行 `ImageDecoder`（强制 `ALLOCATOR_SOFTWARE`）与 `BitmapFactory` + `ExifInterface` 回退逻辑（[`SessionAttachments.kt`](../app/src/main/kotlin/app/lody/android/chat/SessionAttachments.kt#L77) 的 `uploadImage` 也复用了 `decodeBitmap`）。

---

## 2. 迁移范围与非目标（Non-Goals）

### 纳入 Coil 3 的场景
- 公开头像、Workspace Logo 与 GitHub 仓库 Owner 图标（`Avatar`、`RepositoryIcon`）。
- 会话远端图片：消息内单图/堆叠卡片（`SingleImage`、`ImageStack`）、用户附件缩略图（`AttachmentImageTile`）、全屏预览（`ZoomablePage`）以及通过 Coil 磁盘缓存读取 Copy / Save / Share 所需的原图字节。
- Composer 本地已选图片缩略图（`ComposerImageTile`）与发送前全屏预览（`PendingImageViewer`）。
- 会话电脑上的项目文件图片预览（[`ProjectFiles.kt`](../app/src/main/kotlin/app/lody/android/chat/ProjectFiles.kt) 的 `ProjectFilesSheet`，由 Markdown / 文件路径链接或 More > Project files 打开）：`readFile` 返回的 base64 字节经 `ProjectImageCache` 进程内 SWR 缓存后交给 Coil 解码，不落磁盘。

### 不纳入 Coil 3 的场景
- 静态本地矢量图标（`LodyIcons`、`AgentLogo`、登录页第三方图标等 `painterResource` / `ImageVector`）。
- Mermaid 图表渲染（[`MermaidDiagrams.kt`](../app/src/main/kotlin/app/lody/android/chat/MermaidDiagrams.kt)）：QuickJS + AndroidSVG 矢量 `Picture` 直绘 `Canvas`，支持无损放大，保持现状。
- 对话分享长图导出（[`ChatShareImageExporter.kt`](../app/src/main/kotlin/app/lody/android/chat/ChatShareImageExporter.kt)）：离屏 Compose 分片光栅化与流式 PNG 编码，保持现状。

### 暂不开启的场景
- **Markdown 内联图片**：[`MarkdownRendering.kt`](../app/src/main/kotlin/app/lody/android/chat/MarkdownRendering.kt#L469) 已在 `ProvideLodyMarkdownLocals` 预埋 `LocalImageTransformer provides NoOpImageTransformerImpl()`，并在表格渲染中预留了 `cell.containsImage()` 兼容分支（[`MarkdownRendering.kt`](../app/src/main/kotlin/app/lody/android/chat/MarkdownRendering.kt#L1200-L1211)）。本次迁移暂不放开外部任意 Markdown URL 加载；未来启用前需单独评审 [`docs/rules/auth-network.md`](rules/auth-network.md#L11) 的端点限制与 [`docs/rules/transcript-markdown.md`](rules/transcript-markdown.md) 对 loopback / 未指定主机的 fail-closed 校验规则，并在 [`ChatShareCard.kt`](../app/src/main/kotlin/app/lody/android/chat/ChatShareCard.kt) / [`ChatShareImageExporter.kt`](../app/src/main/kotlin/app/lody/android/chat/ChatShareImageExporter.kt) 软件离屏绘制时禁用 Hardware Bitmap（`allowHardware(false)`）且预先等待图片加载完成。

---

## 3. 目标架构（原生 Coil 3 单 `ImageLoader` 方案）

### 3.1 依赖选型与平台兼容性

在 [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) 中锁定稳定版依赖（工程当前为 AGP `9.4.1`、Kotlin `2.4.21`、Compose BOM `2026.09.00`、OkHttp `5.2.1`、`minSdk = 26`，无需额外 `coreLibraryDesugaring`）：

- 必需：
  - `io.coil-kt.coil3:coil-compose`
  - `io.coil-kt.coil3:coil-network-okhttp`
  - `io.coil-kt.coil3:coil-network-cache-control`（配置 `CacheControlCacheStrategy`，使公开头像等网络图遵循标准 HTTP `Cache-Control` / `ETag`）
  - `io.coil-kt.coil3:coil-gif`（支持动图 GIF，以及 API 28+ 的动态 WebP / 动态 HEIF）
- 测试依赖：
  - `testImplementation("com.squareup.okhttp3:mockwebserver")`（版本对齐 `5.2.1`），用于拦截器跳转/超限中止测试与 Phase 0 兼容性冒烟验证。

> **阻断前置项（Phase 0 Spike）**：工程已锁定 `okhttp = 5.2.1`（Kotlin 重写版），而 `coil-network-okhttp` 通常针对 OkHttp 4.12 编译，可能调用了 OkHttp 5 有变更的内部 API（编译期不一定报错，首次加载网络图时可能抛 `NoClassDefFoundError` / `NoSuchMethodError`）。因此必须在 Phase 1 前先做 **Phase 0 冒烟验证**：用 `OkHttpNetworkFetcherFactory` + OkHttp `5.2.1` + `MockWebServer` 跑通一次真实 JVM 拉图单测以及 `:app:assembleRelease`。若不兼容，提前切换备选方案：（1）基于现有 OkHttp 5 客户端实现一层极薄 `NetworkClient` 接入 Coil `NetworkFetcher.Factory`；（2）对齐 `coil-network-okhttp` 所编译的 OkHttp 大版本；或（3）改用 `coil-network-ktor3`。

### 3.2 单例维护方式与注入缝（`SingletonImageLoader.Factory` + `LocalLodyImageLoader`）

按 Coil 3 官方推荐，让 [`LodyApplication.kt`](../app/src/main/kotlin/app/lody/android/LodyApplication.kt) 实现 `coil3.SingletonImageLoader.Factory`（`DebugLodyApplication` 自动继承，覆盖 `debug` / `m3e` / `release`），在 `newImageLoader` 的 `.components { ... }` 中同时注册 `OkHttpNetworkFetcherFactory` 与动图解码器（API 28+ 注册 `AnimatedImageDecoder.Factory()`，API 26–27 回退注册 `GifDecoder.Factory()`）：

```kotlin
open class LodyApplication : Application(), SingletonImageLoader.Factory {
    override fun newImageLoader(context: PlatformContext): ImageLoader = ...
}
```

- **懒加载**：仅在首次加载图片时触发构建，不拖慢冷启动。
- **可测试注入缝（`LocalLodyImageLoader`）**：定义 `LocalLodyImageLoader = staticCompositionLocalOf<ImageLoader?> { null }`，封装调用处（`TurnImages`、`ImageCard`、`ImageViewer`、`ComposerImageTile`、`PendingImageViewer`、`Avatar`、`RepositoryIcon`）统一按 `LocalLodyImageLoader.current ?: SingletonImageLoader.get(LocalPlatformContext.current)` 取 `ImageLoader`。正式页面零侵入使用全局单例，而离线探针 [`ImageDebugScreen.kt`](../app/src/main/kotlin/app/lody/android/chat/ImageDebugScreen.kt) / [`ImageStatesProbeActivity.kt`](../app/src/debug/kotlin/app/lody/android/diagnostics/ImageStatesProbeActivity.kt) 与 Compose 测试可通过 `CompositionLocalProvider(LocalLodyImageLoader provides ...)` 无痛注入离线 `ImageLoader`，避免打到真实网络。
- **统一入口**：原图缓存读取与登出清理均通过 `SingletonImageLoader.get(context)` 完成。

### 3.3 网络层分流与缩略图管线（`SessionThumbnailFetcher` + `OkHttpNetworkFetcherFactory`）

全链路直接传标准 `String` URL 或本地 `content://` `Uri`（不引入自定义 `SessionImageModel`）：在 `OkHttpNetworkFetcherFactory` 之前前置挂载轻量 `SessionThumbnailFetcher`（仅拦截自家 Worker `.../thumbnail?...` URL，通过 `SessionImageUrls.originalFromThumbnail` 还原带百分号编码的原图 URL；原图、公开头像、仓库图标全部返回 `null` 直通 `OkHttpNetworkFetcherFactory`，`content://` 走 Coil 内置 `ContentUriFetcher`），让 Coil 原生继续负责请求并发去重、流式落盘、按控件尺寸采样解码、EXIF 方向修正及 Hardware Bitmap。

```text
ImageRequest (rememberConstraintsSizeResolver / Size)
  ├── content:// Uri ──────────────────────────► Coil 内置 ContentUriFetcher
  └── https:// String URL
        ├── 自家 Worker /thumbnail?... ──────► SessionThumbnailFetcher（AuthSnapshot 门禁 + 磁盘复用/回退）
        │     ├── thumbDiskKey 命中 ───────────► 委托 OkHttpNetworkFetcherFactory 读盘（零网络）
        │     ├── originalDiskKey 命中 ────────► 二次核对 snapshot + <=32 MiB，直返 DataSource.DISK（零网络）
        │     └── 双盘未命中 ─► SessionThumbnailFailureCache 命中或 /thumbnail 可回退错误（如 502）
        │                       └─► 同次 fetch() 内回退拉取并落盘 originalDiskKey
        └── 其余 URL / 原图直连 ───────────────► OkHttpNetworkFetcherFactory (Call.Factory 按 URL 分流)
              ├── 命中自家后端鉴权图片路径 ────► authenticatedImageClient
              └── 其余外部公开 HTTPS 图片 ─────► publicImageClient（通用默认通道）
```

`OkHttpNetworkFetcherFactory` 显式接入按 URL 路由的 `CacheStrategy`（公网图使用 `CacheControlCacheStrategy` 遵循服务端 `Cache-Control` / `ETag` 与 `304 Not Modified`；鉴权会话图在 Phase 3 实施时核对后端 `session-images` 响应头，禁止不安全的 stale 服务并在工作区切换为非 plaintext 时阻止读盘），底层共享同一个基础 `OkHttpClient`（复用连接池与线程池，`CookieJar.NO_COOKIES`，`followSslRedirects(false)`）：

1. **通用默认通道 `publicImageClient`**（服务头像、仓库图标及未来其他公网图 / 动图）：
   - `followRedirects(true)` + `followSslRedirects(false)`（允许同协议 HTTPS 重定向，禁止 HTTPS→HTTP 降级）；
   - 遵循标准 HTTP 缓存头与 `ETag`（替代旧手写 24h `AvatarDiskCache` 刷新逻辑）；
   - 注册 **NetworkInterceptor** `PublicImageGuardInterceptor`（对每一跳重定向同样生效）：
     - 仅放行 `https://`，拒绝包含 `userInfo` 的 URL；
     - 拒绝携带认证或 Cookie 头；
     - 统一对响应体实施 **32 MiB fail-closed 超限报错中止**（`Content-Length > 32 MiB` 或流式读取累计超过 32 MiB 时立即抛 `IOException` 中止请求，绝不静默截断 EOF 产生半张/花屏图；取消此前针对头像的 2 MiB 特判，实施时同步更新 [`docs/rules/auth-network.md`](rules/auth-network.md#L11)）。
2. **特例鉴权通道 `authenticatedImageClient`**（仅服务自家后端会话图片）：
   - **结构路由分类器 `isAuthenticatedLodyImage(url)`**：仅承担 URL 路由职责——精确校验 `scheme + host + port` 是否等于编译期 [`BackendEnvironment.worker`](../app/src/main/kotlin/app/lody/android/BackendEnvironment.kt#L7)，且路径按段边界精确匹配 `/api/workspaces/{workspaceId}/session-images/...`（兼容 `SessionAttachmentUploads.segment()` 的百分号编码，同时拒绝 `session-images-extra`、`session-images.evil` 或路径穿越）。真正的权限与账号门禁由下面的拦截器承担；
   - **URL 构造兼容**：保留原 [`SessionImages.kt`](../app/src/main/kotlin/app/lody/android/chat/SessionImages.kt#L42-L44) 的 `segment()` 编码、`image.storageSessionId ?: sessionId` 以及 `?width=768&fit=scale-down&quality=85` 查询参数；
   - `followRedirects(false)` + `followSslRedirects(false)`（杜绝重定向泄露 Token）；
   - 注册 `SessionAuthInterceptor`：
     - **原子/volatile 状态发布前提**：当前 [`AccountController.kt`](../app/src/main/kotlin/app/lody/android/auth/AccountController.kt#L12-L60) 已将验证态收拢为 `@Volatile` 不可变快照 `AuthSnapshot`（含 `epoch`、`accountId`、`token`、`plaintextWorkspaceIds`，覆写 `toString()` 屏蔽明文 token），在 `accept()`、`logout()`、`cancel()`、`restore()`、`grant()` 失效、`forgetWorkspace()`、`refreshWorkspaceModes()` 等全部迁移点同步更新；
     - `SessionAuthInterceptor` 在 OkHttp 后台线程发出请求**前**、收到响应**后**及流读取**全程**基于该不可变快照校验 `epoch`、`accountId`、`token` 与 `plaintextWorkspaceIds`（保证 happens-before 语义，且避免每张图重复读磁盘），仅在发出请求的瞬间注入 `Authorization: Bearer <token>`（Token 绝不进入 Compose、URL、日志或磁盘缓存）；
     - 同样对响应体实施 **32 MiB fail-closed 超限报错中止**（超过 32 MiB 直接抛 `IOException`）。
3. **缓存命中的信任边界（重要）**：
   - Coil 命中 `MemoryCache` / `DiskCache` 时不经过 OkHttp 拦截器；
   - 因此缓存命中信任边界约定为“同一账号 + 同一 `workspaceId` 的 URL 作用域”：登出/切换账号清空全盘缓存；当 `refreshWorkspaceModes()` 将某工作区转为非 `PLAINTEXT`（如 `PLAINTEXT → E2EE`）时，同样触发图片缓存清理，并在会话图片展示层对 `PLAINTEXT` 准入做兜底校验。

### 3.4 缓存与生命周期

- **内存缓存**：使用 Coil 默认基于机型可用堆内存比例的 `MemoryCache`（含 `WeakMemoryCache`、API 26+ 默认 `HARDWARE` Bitmap、自动响应 `onTrimMemory`）。
- **磁盘缓存与缩略图原图磁盘复用**：统一启用 `DiskCache`，仅指定后端隔离目录 `.directory(cacheDir/images${BackendEnvironment.storageSuffix})`，**沿用 Coil 默认按机型磁盘空间比例计算容量的策略**（默认 `maxSizePercent = 0.02`，即可用磁盘空间的 2%，自动钳制在 `10 MB`–`250 MB` 之间），不硬编码固定容量：
  - 公开图片与会话远端图片统一由 Coil 流式直写落盘；
  - 当 `/thumbnail` 回退拉取原图后，原图文件会持久化在 `originalDiskKey` 下；再次请求 `thumbUrl` 且 `thumbDiskKey` 未命中时，`SessionThumbnailFetcher` 直接复用通过 `AuthSnapshot`（`epoch` / `accountId` / `plaintextWorkspaceIds`）与 `1..32 MiB` 校验的 `originalDiskKey` 快照返回 `DataSource.DISK`（零网络请求、不重复落盘）；仅当 `/thumbnail` 返回可回退的 HTTP 错误（如 `502` / 5xx）时写入 `SessionThumbnailFailureCache`（线程安全有界 LRU，上限 256 条、TTL 5 分钟），避免后续退避重试重复请求失败的缩略图端点，同时确保偶发网络 `IOException` 仅在当次请求回退而不会在 5 分钟内跳过缩略图；
  - 本地 `content://` 图片本身已在设备存储上，请求时统一设置 `diskCachePolicy(CachePolicy.DISABLED)`，避免在缓存目录重复拷贝。
- **项目文件图片预览（`ProjectFilesSheet`）**：`readFile` 返回的 base64 由 `ProjectImageCache` 按 `(accountId, workspaceId, sessionId, path)` 保存为字节（进程内 16 MiB 有界 LRU、不落磁盘），Coil 请求设置 `data = bytes`、`memoryCacheKey = 前缀 + 路径 + 单调递增版本`、`diskCachePolicy(CachePolicy.DISABLED)`，并按弹窗实际宽度通过 `rememberConstraintsSizeResolver()` 采样解码；`clearLodyImageCaches` 在登出 / 切号 / 失效 / 移除工作区 / `PLAINTEXT → E2EE` 降级时一并清空。
- **生命周期与账号 / 工作区清理策略**：
  - **同账号正常关闭 / 重启 App**：**不清理缓存**，所有会话远端图片与公开头像直接命中磁盘缓存秒开。
  - **同账号下切换 Workspace（工作区，仍为 PLAINTEXT）**：不触发 `beforeAccountChange`，**保留缓存**（会话图片 URL 自带 `/api/workspaces/{workspaceId}/...`，各工作区天然隔离，切换工作区同样秒开）。
  - **工作区模式变更为 E2EE（`PLAINTEXT → E2EE`）**：在 `refreshWorkspaceModes()` / `restore()` / `forgetWorkspace()` 检测到已确认的 `PLAINTEXT` 工作区降级或移除时触发 `onWorkspaceModeDegraded` 清理缓存，防止已落盘的旧会话图片在缓存命中路径上继续展示（同时 `SessionThumbnailFetcher` 与 `LodyImageCacheStrategy.read()` 在命中磁盘时再次核对活跃快照）。
  - **退出登录 / 切换到其他账号**：`beforeAccountChange` 运行在 `Dispatchers.Main.immediate`（同账号冷启动 `restore()` 也会触发），仅清空**已构造的** `initializedImageLoader?.memoryCache`，不在主线程触发 `SingletonImageLoader.get` 懒初始化也不清理磁盘缓存；全量清空（`appThumbnailFailures.clear()` + `ProjectImageCache.clear()` + `SingletonImageLoader.get` + `memoryCache` + `diskCache`）统一由 `onClearLocal` / `onWorkspaceModeDegraded` 经 `clearLodyImageCaches` 在 `withContext(Dispatchers.IO)`（带 `Mutex` 串行保护）执行，绝不阻塞主线程，且同账号重启保留磁盘缓存。

### 3.5 项目文件图片预览（进程内 SWR，不落磁盘）

`ProjectFilesSheet` 打开会话电脑上的图片时，字节来自运行时 `readFile`（base64），不是可交给网络 Fetcher 的 URL，因此单独包一层 stale-while-revalidate：

```text
ProjectFilesSheet 图片页（key = accountId + workspaceId + sessionId + path）
  ├── ProjectImageCache.get(key) ── 命中 ──► ImageRequest(data = bytes, memoryCacheKey = key#version)
  │                                             └─ Coil MemoryCache 命中即首帧出图（无 RPC 转圈）
  └── readFile(path)（每次打开都在后台重读）
        ├── 字节未变 ──► 复用原 entry / 原 version，不新增解码、不闪图
        └── 字节变化 ──► 存入新 entry（version 单调递增）──► Coil 用新 memory key 解码并替换
```

- **首开**：缓存未命中，`rememberAutoRefresh` 显示既有 loading，`readFile` 完成后解码并入库；与旧实现的首开耗时一致。
- **重开（同进程）**：`initial` 直接读取缓存字节，首帧交给 Coil 的显式 `memoryCacheKey`；即使 Coil 内存缓存已被 LRU 淘汰，也只需重新解码已有字节，在后台 `readFile` 返回前就能显示。
- **后台校验**：`rememberAutoRefresh(refreshWhileReady = true)` 在 `Ready` 状态上重读，可重试的瞬时失败保留旧图（不把已显示的图片换成本错误提示），回到前台会再尝试一次；文件不存在 / 无权限等永久失败才显示错误；只有字节内容变化才递增版本换新 memory key，避免 Agent 覆写同名截图后仍显示旧图。
- **解码收口**：删除 `ProjectFiles.kt` 的 `ImageDecoder` / `BitmapFactory` + `ExifInterface` 手写解码与 `4096` 固定上限，改由 Coil 按弹窗测量宽度采样解码（EXIF 方向、HEIC/HEIF、AVIF、动图由 Coil 解码器处理）。行为变化：旧手写解码只取首帧，GIF / 动态 WebP / 动态 HEIF 现在会真正播放动画（`AnimatedImageDecoder` / `GifDecoder`）；文件被覆写换图时，上一个版本的位图作为 `placeholderMemoryCacheKey` 留在屏上，等新字节解码完再替换，不会先闪空白。
- **换图提示**：后台读回不同字节、新图解码完成并显示后，标题行右侧显示 1.5 秒「已更新」绿色胶囊（`successSubtle` 底、`successOnSubtle` 字、`successDefault` 圆点，常驻容器的 `LiveRegionMode.Polite`），随后淡出；无缓存的首开、字节未变、解码失败、可重试失败回到旧图都不显示。判断依据是弹窗打开时已有的版本与 `ProjectFileImage` 实际解码成功的版本是否不同（`ProjectFiles.imageReplaced`，单测覆盖），因此字节变了但新图解码失败时不会误报。

---

## 4. 模块级改造清单

| 模块 / 文件 | 改造内容 |
| :--- | :--- |
| [`AccountController.kt`](../app/src/main/kotlin/app/lody/android/auth/AccountController.kt) | 将验证态、凭证、账号 epoch 及内存中已确认的 `plaintextWorkspaceIds` 改造为 `@Volatile AuthSnapshot`（覆写 `toString()` 屏蔽 token）；在登出/失效/移除/工作区降级为非 `PLAINTEXT` 时触发清理回调。 |
| `app/src/main/kotlin/app/lody/android/images/LodyImageLoader.kt`（新增） | 集中实现：`LocalLodyImageLoader`、`SessionImageUrls`（保留 `segment()` 编码、`storageSessionId ?: sessionId` 与 `?width=768&fit=scale-down&quality=85`）、结构分类器 `isAuthenticatedLodyImage`、`PublicImageGuardInterceptor`、`SessionAuthInterceptor`（均使用超 32 MiB 抛 `IOException` 的 fail-closed 限流 `ResponseBody`）、`LodyImageCacheStrategy`、`SessionThumbnailFetcher`（前置挂载于 `OkHttpNetworkFetcherFactory`：查 `thumbDiskKey` 命中即读盘；未命中且 `originalDiskKey` 已落盘且工作区仍为 `PLAINTEXT` 时零网络直读原图磁盘快照；否则请求缩略图并在 502 等可回退错误时透明回退拉取并落盘原图，其中仅 HTTP 错误写入 `SessionThumbnailFailureCache`）、`ImageLoader` 构建（禁用 `serviceLoaderEnabled`；项目文件预览使用 Coil 默认组件中的 `ByteArrayFetcher` 解码字节数据）、全量 IO 线程 `clearLodyImageCaches`（同步清理 `ProjectImageCache`）及基于 `DiskCache` 快照的原图读取 helper。 |
| `app/src/main/kotlin/app/lody/android/images/ProjectImageCache.kt`（新增） | 会话电脑项目文件图片的进程内 SWR 字节缓存：按 `(accountId, workspaceId, sessionId, path)` 键控、16 MiB 有界 LRU、相同字节复用 entry、变化时单调递增版本（供 Coil `memoryCacheKey` 换新）、`clear()` 随 `clearLodyImageCaches` 在登出/切号/失效/工作区降级时清空；不落磁盘。 |
| [`LodyApplication.kt`](../app/src/main/kotlin/app/lody/android/LodyApplication.kt) | 实现 `SingletonImageLoader.Factory` 并记录 `initializedImageLoader`；移除 `AvatarImages.initialize(this)`、`SessionImageHttp` 及 `LocalAttachmentImages.clear()`；`beforeAccountChange` 仅清已构造的内存缓存，全量内存/磁盘清理接入 `onClearLocal` 与 `onWorkspaceModeDegraded`。 |
| [`Avatar.kt`](../app/src/main/kotlin/app/lody/android/home/Avatar.kt)<br>[`RepositoryIcon.kt`](../app/src/main/kotlin/app/lody/android/home/RepositoryIcon.kt) | 内部改用 Coil（经 `LocalLodyImageLoader`）加载与展示，保留首字母 monogram / GitHub 图标回退以及 `RepositoryIcon` 的 `muted` 去饱和度 `ColorFilter` / `opacity`，外部 9+ 页面调用签名保持零改动；删除 `AvatarImages`、`AvatarDiskCache.kt` 及其单测 `AvatarDiskCacheTest.kt`（由 Coil `DiskCache` + `CacheControlCacheStrategy` 统一替代）。 |
| [`ImageViews.kt`](../app/src/main/kotlin/app/lody/android/chat/ImageViews.kt) | • **`ImageCard`（按布局约束采样 + 150ms 防闪圈）**：保留 `rememberAsyncImagePainter` 并引入 `rememberConstraintsSizeResolver()` 按卡片真实布局像素降采样（即使复用或回退原图也不会因默认 `SizeResolver.ORIGINAL` 全分辨率解码挤爆内存缓存）；依靠 Coil 3 `DeferredDispatch` 在首帧完成内存缓存命中，并将 `CircularProgressIndicator` 延迟 `150ms`（`LOADING_SPINNER_DELAY_MS`）展示，确保内存命中与快速读盘解码不闪转圈；移除 UI 层 `useOriginal` / `targetUrl` 切换状态，保留基于 `ReadBackoffPolicy.Media` 与 `OnForegroundReturn` 的有界退避重试与前台自愈（遵循 #197 无手动点击重试）。<br>• **`LocalAttachmentImageTile`（兼容 #187）**：待发送转轮中的本地附件图直接交由 Coil 3（`Uri.parse(uri)`、`memoryCacheKey = localAttachmentThumbKey`、`diskCachePolicy(CachePolicy.DISABLED)`）解码展示，失败回退名称+类型 chip。<br>• **`ZoomablePage`（150ms 防闪圈 + `Media` 重试）**：保留 `placeholderMemoryCacheKey`（命中卡片内存缓存无缝过渡）、`150ms` spinner 延迟与原图失败时 `.error { ... }` 保留缩略图；`ImageViewer` 接入 `ReadBackoffPolicy.Media` 与 `OnForegroundReturn`（`PendingImageViewer` 禁用网络自动重试）；手势缩放/平移/双击/长按菜单/下拉关闭逻辑保留。<br>• **`ImageActions`**：`ZoomablePage` 与 `SessionThumbnailFetcher` 回退原图统一落盘在 `originalDiskKey`；Copy / Save / Share 通过相同的 key 调用 `diskCache.openSnapshot(key)?.use { ... }` 直读原始缓存文件（未命中时先执行一次低像素有界磁盘落盘请求再读），保留原 MIME 探测、`FileProvider` 与 `MediaStore` 逻辑。 |
| [`SessionImages.kt`](../app/src/main/kotlin/app/lody/android/chat/SessionImages.kt) | 移除 `SessionImageHttp`、`SessionImageSource`、`SessionImageFailure`、`LocalSessionImages` 与 `48 MiB + 16 MiB` 手写缓存；保留轻量 `SessionImageContext` / `LocalSessionImageContext`，提供 `shouldFallbackToOriginal`（供 `SessionThumbnailFetcher` 判定缩略图回退）、`isRetryableImageError` 与 `nextImageErrorAction`（基于 `ReadBackoffPolicy.Media` 驱动有界重试，无 UI 回退状态）；URL 构造并入 `LodyImageLoader.kt`。 |
| [`ProjectFiles.kt`](../app/src/main/kotlin/app/lody/android/chat/ProjectFiles.kt)<br>[`ChatScreen.kt`](../app/src/main/kotlin/app/lody/android/chat/ChatScreen.kt) | 图片预览移除手写 `ImageDecoder` / `BitmapFactory` + `ExifInterface` 解码，改为 `ProjectImageCache` 保存 `readFile` 字节并由 Coil（`data = bytes` + 显式 `memoryCacheKey` + `rememberConstraintsSizeResolver()`）解码；`rememberAutoRefresh(refreshWhileReady = true)` 保留旧图并后台重读，字节变化换新版本 key，新图解码显示后在标题行提示 1.5 秒「已更新」（`ProjectFiles.imageReplaced`）；`ChatScreen` 以 `ProjectImageCache.keyPrefix(accountId, workspaceId, sessionId)` 传入 `ProjectFilesSheet`，两种入口（More > Project files、transcript 文件链接）共用。 |
| [`AutoRefresh.kt`](../app/src/main/kotlin/app/lody/android/chat/AutoRefresh.kt) | 新增 `refreshWhileReady`：`Ready` 状态下重读时不清空旧值，可重试失败保留旧值（stale-while-revalidate）并记录 `staleRetryableFailure`，回到前台会重新尝试；永久失败仍显示错误；默认 `false`，其余调用方行为不变。`AutoRefreshTest` 覆盖该状态机与默认路径。 |
| [`ImageDebugScreen.kt`](../app/src/main/kotlin/app/lody/android/chat/ImageDebugScreen.kt)<br>[`ImageStatesProbeActivity.kt`](../app/src/debug/kotlin/app/lody/android/diagnostics/ImageStatesProbeActivity.kt) | 在调试页局部 `remember` 一个挂载离线 `Fetcher.Factory<Uri>`（loaded = 合成 `Bitmap`、loading = `awaitCancellation()`、failed = 抛异常，禁用 `serviceLoaderEnabled` 与磁盘缓存）的临时 `ImageLoader`，通过 `CompositionLocalProvider(LocalLodyImageLoader provides debugLoader)` 穿透注入 `TurnImages` / `AttachmentImageTile` / `ImageViewer`，保持完全离线且不触发真实网络。 |
| [`ComposerAttachments.kt`](../app/src/main/kotlin/app/lody/android/chat/ComposerAttachments.kt)<br>[`SessionAttachments.kt`](../app/src/main/kotlin/app/lody/android/chat/SessionAttachments.kt) | • `ComposerImageTile` / `PendingImageViewer` 直接向 Coil（经 `LocalLodyImageLoader`）传入 `item.uri`（`diskCachePolicy(CachePolicy.DISABLED)`，`painter.restart()` 重试），删除 `thumbCache`（12 MiB）与 `fullCache`（32 MiB）；保留 `readBytes` 与 `openPendingFile`。<br>• 保留无缓存的纯 `decodeBitmap` helper 专供 `SessionAttachmentUploads.uploadImage` 上传前压缩使用，与 UI 图片加载彻底解耦（零上传回归风险）。<br>• `SessionAttachments.isImage` 平台门禁（HEIC API 28+ / AVIF API 31+）原样保留。 |
| [`docs/rules/auth-network.md`](rules/auth-network.md)<br>[`docs/rules/conversation.md`](rules/conversation.md) | 实施落地后已同步更新规则文档中对头像/会话图管线、32 MiB fail-closed 上限、缓存与清理周期的描述。 |

---

## 5. 分阶段实施路线（预计 1.5–2 天）

0. **Phase 0（约 0.5–1 小时，前置阻断验证 Spike）— Coil 3 × OkHttp `5.2.1` 兼容性冒烟**
   - 在 `libs.versions.toml`、`app/build.gradle.kts` 引入 Coil 3 必需依赖与 `okhttp3:mockwebserver:5.2.1`；
   - 编写一条最小 JVM 单测（用 `OkHttpNetworkFetcherFactory` + 工程内 OkHttp `5.2.1` 拉取 `MockWebServer` 图片字节）并跑通 `:app:assembleDebug :app:assembleRelease`；
   - 若验证存在二进制不兼容，在正式改业务代码前即切换为薄 `NetworkClient` 包装或调整依赖，不把风险带入后续阶段。
1. **Phase 1（约 0.5 天，零网络风险）— 基础设施 + 本地附件管道 C**
   - 实现 `LodyImageLoader.kt` 的基础骨架（含 `LocalLodyImageLoader`）与 `LodyApplication : SingletonImageLoader.Factory`；
   - 移除 `LodyApplication.kt` 旧 `LocalAttachmentImages.clear()`，`beforeAccountChange` 仅清已构造的内存缓存，`onClearLocal` / `onWorkspaceModeDegraded` 接入 `withContext(Dispatchers.IO)` 全量缓存清理；
   - 替换 `ComposerImageTile` 与 `PendingImageViewer`，删掉 `thumbCache` / `fullCache`（44 MiB 独立软件缓存）。
2. **Phase 2（约 0.5 天，低风险）— 公开头像管道 A**
   - 实现 `PublicImageGuardInterceptor`（fail-closed 32 MiB）、`publicImageClient` 与 `CacheControlCacheStrategy` 接入；
   - 重写 `Avatar` 与 `RepositoryIcon` 内部实现，删除 `AvatarImages`、`AvatarDiskCache.kt`、`AvatarDiskCacheTest.kt` 及 `HttpURLConnection` 代码，并同步更新规则文档中的头像缓存描述。
3. **Phase 3（约 0.5–1 天，中低风险）— 会话远端图片管道 B + 调试页适配**
   - 将 `AccountController` 状态发布改造为 `@Volatile` / `AtomicReference` 不可变快照（含 `plaintextWorkspaceIds` 及 `E2EE` 降级清缓存）；
   - 实现 `SessionAuthInterceptor`、`authenticatedImageClient` 与结构化 `isAuthenticatedLodyImage`，核对后端 `session-images` 响应头并确定其 `CacheStrategy`，并在 `OkHttpNetworkFetcherFactory` 之前接入 `SessionThumbnailFetcher` 与 `SessionThumbnailFailureCache` 负责磁盘原图复用及缩略图回退；
   - 改造 `ImageViews.kt`（接入 `rememberConstraintsSizeResolver()` 与 `150ms` spinner 延迟、对齐 `memoryCacheKey` / `placeholderMemoryCacheKey`、保留 `ReadBackoffPolicy.Media` 重试、`ImageActions` 读 `DiskCache` 原图快照）、移除 `SessionImageSource`；
   - 通过 `LocalLodyImageLoader` 适配 `ImageDebugScreen.kt`，补齐并发与集成单元测试并同步 `docs/rules/*`。

---

## 6. 验证清单

- **构建与静态检查**：运行 `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug`，确认 Coil 3 与 OkHttp `5.2.1` 依赖解析、无重复类冲突，以及 Debug / Release 均可正常打包与拉图冒烟（注：[`app/build.gradle.kts`](../app/build.gradle.kts#L63) 当前 `isMinifyEnabled = false`，未启用 R8）。
- **JVM 单元测试（基于 `okhttp3:mockwebserver:5.2.1` 与内存 Fake）**：
  - Phase 0 冒烟：`OkHttpNetworkFetcherFactory` + OkHttp `5.2.1` 拉取 `MockWebServer` 图片字节成功，确认无 `NoSuchMethodError` / `NoClassDefFoundError`；
  - `SessionImageUrls` 与 `isAuthenticatedLodyImage`：校验与原 `SessionImageHttp` URL 构造完全等价（`segment()`、query 参数、`storageSessionId ?: sessionId`），精确匹配 `BackendEnvironment.worker` scheme/host/port 与 `/session-images/` 段边界，拒绝伪造子域名、不同端口、`session-images-extra` 与路径穿越；
  - `PublicImageGuardInterceptor`（`MockWebServer`）：拒绝 `http://`、拒绝带 `userInfo` 的 URL、校验重定向降级拦截与超 32 MiB 抛 `IOException`（fail-closed）；
  - `SessionAuthInterceptor`（`MockWebServer` + 并发交错）：校验未登录 / 并发登出与切号 `epoch` 变化 / 非 `PLAINTEXT` 工作区拒绝、请求前后双重校验、`Authorization` 头注入（禁止重定向泄露）及超 32 MiB 抛 `IOException`；
  - 工作区 `PLAINTEXT → E2EE` 模式降级时触发缓存清理与准入拒绝；
  - `SessionThumbnailFetcher` 与 `SessionThumbnailFailureCache`（Robolectric + `MockWebServer` + 真实 `DiskCache`）：验证 `/thumbnail` 502 同次 `fetch()` 回退并落盘 `originalDiskKey`、清空内存后再次请求 `thumbUrl` 零网络直返 `DataSource.DISK`、含特殊字符的 `image.id`/`storageSessionId`（如 `img/1 2`、`s/a b`）落盘键与 `readCachedOriginalBytes` 零漂移零重下命中、工作区降级为非 `PLAINTEXT` 或切换账号时对磁盘原图快照 fail-closed 拒绝（0 网络请求）、`SessionThumbnailFailureCache` 仅记录 HTTP 失败（偶发网络 `IOException` 单次仍回退但不写失败缓存，下次重试仍优先走 `/thumbnail`）及其 256 条上限 / 5 分钟 TTL / `clear()` 行为、401/403/404/410 不回退，以及不吞 `CancellationException` / `Error`；
  - `ProjectImageCacheTest`（纯逻辑 + Robolectric）：相同字节复用同一 entry / version、内容变化版本单调递增、超 16 MiB 预算按 LRU 淘汰但保留最新项、单图超预算仍可预览、`clear()` 清空且版本仍单调、`keyPrefix` 区分账号/工作区/会话且不因标识符内 `:` 拆分碰撞，以及 Coil 默认 `ByteArrayFetcher` + 显式 `memoryCacheKey` 解码成功并从 Coil `MemoryCache` 命中；
  - `AutoRefreshTest`（纯状态机）：`refreshWhileReady` 重读时保留旧值、可重试失败保留旧值并记录、永久失败替换、成功后清除记录、回前台对失败/陈旧失败重新尝试，以及默认模式仍显示 Loading 并在重试失败时替换；
  - 保留并更新现有 [`ImageStackPresentationTest.kt`](../app/src/test/kotlin/app/lody/android/chat/ImageStackPresentationTest.kt)、[`ImageDebugStateTest.kt`](../app/src/test/kotlin/app/lody/android/chat/ImageDebugStateTest.kt)、[`SessionAttachmentsTest.kt`](../app/src/test/kotlin/app/lody/android/chat/SessionAttachmentsTest.kt)。
- **真机 / 模拟器验证**：
  - 运行 `ImageStatesProbeActivity` 验证通过 `LocalLodyImageLoader` 注入离线 Loaded / Loading / Failed / Stack 状态（确认无真实网络请求）；
  - 实测登录态会话缩略图加载、服务端缩略图失败回退原图、退出重进含图会话（命中缓存无 ~1s loading 转圈闪烁）、手机竖拍照片 EXIF 方向、GIF / 动态 WebP 动图播放、全屏零闪烁打开与 1–5× 缩放、Copy / Save / Share 原图文件；
  - 实测项目文件图片预览首次打开、关闭重开秒出（不重复 RPC）、同路径截图被 Agent 覆写后重开显示新图、登出/切号/工作区降级后缓存清空；
  - 实测杀进程冷重启及同账号切换 Workspace 后命中磁盘缓存秒开，以及登出/切换账号后缓存全部清空且不阻塞主线程；
  - 实测 Composer 本地拍照/图库/文件选图（含 HEIC/AVIF）缩略图、预览与上传发送。

---

## 7. 已确认决策与后续独立优化项

### 已确认决策

1. **头像缓存采用标准 HTTP 策略**：引入 `coil-network-cache-control`，将 `CacheControlCacheStrategy` 接入公网通道（遵循 HTTP `Cache-Control` / `ETag` 与 `304 Not Modified`），移除 `AvatarDiskCache.kt` 与 `AvatarDiskCacheTest.kt`，并在实施时同步更新 [`docs/rules/conversation.md`](rules/conversation.md#L47)（实施 Phase 3 时一并核对后端 `session-images` 响应头，按 URL 路由合适的 `CacheStrategy`）。
2. **引入 `coil-gif` 支持动图**：将 `io.coil-kt.coil3:coil-gif` 纳入必需依赖，API 28+ 注册 `AnimatedImageDecoder.Factory()`，API 26–27 回退 `GifDecoder.Factory()`。
3. **公网与鉴权通道统一采用 32 MiB fail-closed 报错中止**：取消针对头像的 2 MiB 特判，`publicImageClient` 与 `authenticatedImageClient` 统一在响应超过 32 MiB 时立即抛 `IOException` 中止请求（绝不静默截断造成花屏），实施时同步更新 [`docs/rules/auth-network.md`](rules/auth-network.md#L11)。
4. **缓存容量与 IO 线程清理策略**：内存与磁盘缓存均使用 Coil 按设备内存/存储比例自适应的默认容量（仅配置 `BackendEnvironment.storageSuffix` 隔离目录，不写死固定 MB）；同账号重启和切换 `PLAINTEXT` 工作区保留缓存，`beforeAccountChange` 仅清理已构造的内存缓存，退出登录、切换账号、鉴权失效、移除工作区或工作区降级为 `E2EE` 时通过 `onClearLocal` / `onWorkspaceModeDegraded` 在 `withContext(Dispatchers.IO)` 统一清空 `memoryCache` 与 `diskCache`（绝不阻塞主线程，且不吞掉 `CancellationException`）。
5. **上传前压缩与本次 Coil 迁移解耦**：[`SessionAttachmentUploads.uploadImage`](../app/src/main/kotlin/app/lody/android/chat/SessionAttachments.kt#L77) 保留无缓存的纯 `decodeBitmap(resolver, uri, 2048)` helper，不接入 Coil `ImageLoader`，确保现有上传压缩与格式处理链路零回归风险。
6. **项目文件图片预览采用进程内 SWR + Coil 解码**：`ProjectFilesSheet` 的图片按 `(accountId, workspaceId, sessionId, path)` 复用 `ProjectImageCache` 中的字节与 Coil 内存位图，**不落磁盘**；每次打开后台重读 `readFile`，内容未变不重解码、内容变化递增版本换新 key。缓存随 `clearLodyImageCaches` 在登出 / 切号 / 失效 / 工作区降级时清空；手写 `ImageDecoder` / `BitmapFactory` 解码删除。

### 后续独立优化项：上传前图片压缩升级（含 Luban 2 评估）

待 Coil 3 迁移主线完成并稳定后，作为独立后续任务评估优化上传压缩质量（尤其是超长截图目前按“最长边 `<= 2048 px`”等比缩放后宽度过窄、文字糊掉的问题），候选方案包括接入 **Luban 2**（`top.zibin:luban:2.0.3`）或微调现有基于 `ImageDecoder` 的缩放策略（如按总像素上限 + 短边基准缩放）。推进前需完成以下对比与兼容性验证：

- **清晰度与体积 A/B 实测**：采集普通照片、代码/终端截图、超长截图样本，对比 **现状（最长边 2048） vs 纯像素上限/短边微调 vs Luban 2** 的文件大小、视觉文字清晰度与模型识别效果，确认长截图压缩后无明显锯齿或色度模糊。
- **HEIC / AVIF 与回退边界**：验证对 Android 9+ HEIC 与 Android 12+ AVIF 的解码兼容性，并确保不会因“压缩膨胀回退原图”导致非 `png/jpeg/webp/gif` 格式原样直传给后端。
- **16 KB 页对齐（`targetSdk = 36`）**：若引入携带 `libjpeg-turbo` native `.so` 的 Luban 2，须校验 AAR 内所有 `.so` 均满足 Android 15+ 16 KB ELF 页对齐要求，并评估包体积增量。
- **临时文件生命周期**：若压缩产物写入磁盘临时文件，须在上传完成/失败/取消后立即删除，并在启动或登出路径兜底清理，防止用户私密原图残留。
