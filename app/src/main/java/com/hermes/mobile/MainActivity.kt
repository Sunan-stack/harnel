package com.hermes.mobile

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hermes.mobile.feature.diagnostics.DiagnosticsScreen
import com.hermes.mobile.feature.setup.SetupScreen
import com.hermes.mobile.runtime.DshServer
import com.hermes.mobile.runtime.EngineRuntime
import com.hermes.mobile.runtime.EngineService
import com.hermes.mobile.runtime.RuntimeLogger
import com.hermes.mobile.runtime.RuntimePaths
import com.hermes.mobile.ui.ServerGate
import com.hermes.mobile.ui.components.CardTitle
import com.hermes.mobile.ui.components.HermesCard
import com.hermes.mobile.ui.components.HermesOutlineButton
import com.hermes.mobile.ui.components.HermesPrimaryButton
import com.hermes.mobile.ui.theme.HermesColors
import com.hermes.mobile.ui.theme.HermesTheme
import com.hermes.mobile.ui.theme.chromeStyle
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {

    /**
     * 共享工作区要落在 /storage/emulated/0/Harnel，必须先拿到存储权限。
     * 授权后目录解析结果会变，需要重启 dsh 让 bind 指向新路径。
     */
    private val storagePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        RuntimePaths.resetSharedDir()
        RuntimeLogger.append(
            (if (granted) "已授予存储权限" else "未授予存储权限") +
                "，共享工作区：${RuntimePaths.sharedDir.absolutePath}",
        )
        if (granted && EngineRuntime.state.value.isReady) {
            DshServer.stop()
            DshServer.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBars()
        // dsh 启动要几十秒：已就绪时立刻拉起服务，让它和界面渲染并行，省下等待时间
        EngineRuntime.refresh()
        if (EngineRuntime.state.value.isReady) DshServer.start()
        requestStorageIfNeeded()
        setContent {
            HermesTheme { AppRoot() }
        }
    }

    private fun hasStoragePermission(): Boolean =
        ContextCompat.checkSelfPermission(this, STORAGE_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestStorageIfNeeded() {
        if (!hasStoragePermission()) storagePermission.launch(STORAGE_PERMISSION)
    }

    /**
     * 正常显示系统状态栏与导航栏（状态栏可见时间/电量），内容由系统自动避让。
     * 底色与图标明暗跟随页面当前主题，状态栏和页面之间就看不出接缝。
     */
    internal fun applySystemBars(
        statusColor: Int = android.graphics.Color.WHITE,
        lightStatusIcons: Boolean = true,
        navColor: Int = statusColor,
        lightNavIcons: Boolean = lightStatusIcons,
    ) {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        @Suppress("DEPRECATION")
        window.statusBarColor = statusColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = navColor
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightStatusIcons
            isAppearanceLightNavigationBars = lightNavIcons
            show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private companion object {
        const val STORAGE_PERMISSION = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
    }
}

private enum class Route { Home, Setup, Logs }

@Composable
private fun AppRoot() {
    val activity = LocalContext.current as? MainActivity
    val engine by EngineRuntime.state.collectAsState()
    val server by DshServer.state.collectAsState()
    var route by remember { mutableStateOf(Route.Home) }

    // 装好就直接拉起服务；服务常驻，页面重建不会重复启动
    LaunchedEffect(engine.isReady) {
        if (engine.isReady) DshServer.start()
    }

    // 日志页和重装页不是首页：系统返回键必须回到首页，否则会直接退出应用。
    // 安装进行中也要拦：安装协程挂在 ViewModel 上，Activity 一结束就被取消，
    // 解包会停在一半，用户下次进来还得从头再来。
    val context = LocalContext.current
    BackHandler(enabled = route != Route.Home || engine.isBusy) {
        if (route != Route.Home) {
            route = Route.Home
        } else {
            Toast.makeText(context, "正在准备运行环境，请稍候", Toast.LENGTH_SHORT).show()
        }
    }

    when (route) {
        // 服务启动失败后进来的都是「强制重装」入口
        Route.Setup -> SetupScreen(onReady = { route = Route.Home }, reinstall = true)
        Route.Logs -> DiagnosticsScreen(onBack = { route = Route.Home })
        Route.Home -> when {
            // 安装进行中也必须停在安装页：加 isBusy 判断的话，一开始安装就会跳到
            // 服务启动占位页，进度和实时输出全都没机会显示
            !engine.isReady -> SetupScreen(onReady = { route = Route.Home })
            server.phase == DshServer.Phase.Running && server.url != null -> {
                DshWebView(
                    url = server.url!!,
                    onPageChrome = { statusColor, lightStatus, navColor, lightNav ->
                        activity?.applySystemBars(statusColor, lightStatus, navColor, lightNav)
                    },
                )
            }
            else -> ServerGate(
                state = server,
                onRetry = { DshServer.retryNow() },
                onOpenLogs = { route = Route.Logs },
                onReinstall = { route = Route.Setup },
            )
        }
    }
}

/** dsh 前端用到了 `??=` 等 ES2021 语法，Chrome 85 以下的 WebView 连脚本都解析不了，只会白屏。 */
private const val MIN_WEBVIEW_MAJOR = 85

private fun webViewVersionName(): String? = runCatching {
    WebView.getCurrentWebViewPackage()?.versionName
}.getOrNull()

/**
 * 系统 WebView 是否可用：被停用/卸载时页面根本创建不出来，必须提前判定并给出提示。
 * 拿不到包信息时退回到「实际能否创建 WebView」，避免误判。
 */
private fun webViewUsable(context: Context): Boolean {
    val pkg = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull()
    if (pkg != null) {
        return runCatching {
            context.packageManager.getApplicationInfo(pkg.packageName, 0).enabled
        }.getOrDefault(true)
    }
    return runCatching { WebView(context).destroy() }.isSuccess
}

/** 直接加载 dsh 自己的 Web UI：界面、模型供应商配置全部是官方原版。 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DshWebView(
    url: String?,
    onPageChrome: (Int, Boolean, Int, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var recheck by remember { mutableStateOf(0) }
    var unavailable by remember { mutableStateOf(false) }
    var renderFailed by remember { mutableStateOf(false) }

    // 回到前台时重新检测：用户可能刚在系统设置里启用或更新了 WebView
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) recheck++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val versionName = remember(recheck) { webViewVersionName() }
    val major = remember(recheck) { versionName?.substringBefore('.')?.toIntOrNull() }
    val usable = remember(recheck) { webViewUsable(context) }

    LaunchedEffect(versionName) {
        RuntimeLogger.append("系统 WebView：${versionName ?: "未知"}")
    }

    val openSettings = {
        val pkg = runCatching { WebView.getCurrentWebViewPackage()?.packageName }.getOrNull()
        val intent = if (pkg != null) {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        } else {
            Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        Unit
    }

    // WebView 被停用或太旧时直接给出可执行的提示，而不是让用户对着白屏猜
    if (!usable || unavailable) {
        WebViewProblem(
            title = "系统 WebView 未启用",
            message = "本应用的界面由系统 WebView 渲染，停用后无法显示任何内容。\n\n" +
                "请到「系统设置 → 应用」中启用 Android System WebView" +
                (if (versionName != null) "（当前 $versionName）" else "（或 Chrome）") +
                "，然后回到本应用点「重新检测」。",
            onOpenSettings = openSettings,
            onRecheck = { unavailable = false; recheck++ },
        )
        return
    }
    if (renderFailed || (major != null && major < MIN_WEBVIEW_MAJOR)) {
        WebViewProblem(
            title = "系统 WebView 版本过低",
            message = "当前 WebView：${versionName ?: "未知"}，dsh 的界面需要 Chrome " +
                "$MIN_WEBVIEW_MAJOR 及以上才能运行。\n\n" +
                "请在应用商店更新「Android System WebView」（或 Chrome）后重新打开本应用。",
            onOpenSettings = openSettings,
            onRecheck = { renderFailed = false; recheck++ },
        )
        return
    }

    var webView by remember { mutableStateOf<WebView?>(null) }
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    var lastBackAt by remember { mutableStateOf(0L) }
    val localPage = remember { AtomicBoolean(false) }
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    val fileChooser = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = fileCallback
        fileCallback = null
        callback?.onReceiveValue(
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data),
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            fileCallback?.onReceiveValue(null)
            // 离开页面后系统栏恢复成宿主的白底
            onPageChrome(
                android.graphics.Color.WHITE,
                true,
                android.graphics.Color.WHITE,
                true,
            )
        }
    }

    // 只有进入外部账号授权页时才显示通知，回到本地界面后移除
    fun updateAuthNotification(url: String?) {
        val local = url != null && isLocalDshUrl(url)
        localPage.set(local)
        val external = !url.isNullOrBlank() &&
            (url.startsWith("http://") || url.startsWith("https://")) &&
            !local
        EngineService.setAuthNeeded(context, external)
    }

    BackHandler(enabled = webView != null && url != null) {
        val view = webView ?: return@BackHandler
        val home = url ?: return@BackHandler
        val current = view.url.orEmpty()
        when {
            // 授权页等外部页面优先后退：直接重新加载 dsh 会让未完成的授权流程再次跳转回来
            view.canGoBack() -> view.goBack()
            // 历史里没有 dsh 页面时（异常情况）才直接回到主界面
            !isLocalDshUrl(current) -> view.loadUrl(home)
            else -> {
                // dsh 是单页应用，内部导航不产生历史记录：先让页面收起浮层/侧栏/输入焦点，
                // 确实没有可收起的界面时，2 秒内再按一次才退出应用
                view.evaluateJavascript(BACK_JS) { result ->
                    if (result != "\"true\"") {
                        val now = System.currentTimeMillis()
                        if (now - lastBackAt < 2_000) {
                            (context as? Activity)?.finish()
                        } else {
                            lastBackAt = now
                            Toast.makeText(context, "再按一次退出", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            // 调试构建下允许用 DevTools 协议检查页面，便于排查白屏
            if (BuildConfig.DEBUG) {
                WebView.setWebContentsDebuggingEnabled(true)
            }
            val created = runCatching { HostWebView(ctx) }.getOrNull()
                ?: run {
                    unavailable = true
                    return@AndroidView View(ctx)
                }
            var scriptErrors = 0
            created.apply {
                // 固定从左到右：避免输入框继承到 RTL 方向后出现文字倒序输入
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                // 界面统一蓝白：WebView 不跟随系统深色，底色直接给白色，避免出现黑底
                setBackgroundColor(android.graphics.Color.WHITE)
                // 去掉 WebView 自己的滚动条和边缘辉光，页面和原生列表一样干净
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                // 长按不再弹出「复制/分享/打开链接」网页工具条；输入框保留，方便粘贴
                setOnLongClickListener { view ->
                    (view as WebView).hitTestResult?.type != WebView.HitTestResult.EDIT_TEXT_TYPE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    settings.setAlgorithmicDarkeningAllowed(false)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    settings.forceDark = WebSettings.FORCE_DARK_OFF
                }
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // 用页面自己的 viewport 声明决定布局视口，视口单位（vh/dvh）才不会算成 0
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                // 字号固定 100、禁止缩放：任何机型上都和网页版一模一样
                settings.textZoom = 100
                settings.setSupportZoom(false)
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                // dsh 的账号授权用 window.open 打开登录页：不接管新窗口的话，
                // 弹窗会变成 about:blank 白屏，并顶掉主窗口的历史
                settings.setSupportMultipleWindows(true)
                settings.javaScriptCanOpenWindowsAutomatically = true
                addJavascriptInterface(
                    PageBridge(context, { localPage.get() }, onPageChrome),
                    BRIDGE_NAME,
                )
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                        val text = message.message()
                        RuntimeLogger.append("web: $text")
                        // 脚本解析失败是「WebView 太旧」最直接的信号
                        if (text.contains("Uncaught SyntaxError")) scriptErrors++
                        return true
                    }

                    // 页面里的文件选择（上传附件等）交给系统选择器
                    override fun onShowFileChooser(
                        view: WebView?,
                        callback: ValueCallback<Array<Uri>>?,
                        params: FileChooserParams?,
                    ): Boolean {
                        val intent = params?.createIntent() ?: return false
                        fileCallback?.onReceiveValue(null)
                        fileCallback = callback
                        return runCatching { fileChooser.launch(intent) }.isSuccess.also { launched ->
                            if (!launched) {
                                fileCallback = null
                                callback?.onReceiveValue(null)
                            }
                        }
                    }

                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message?,
                    ): Boolean {
                        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                        // 临时窗口照常加载（dsh 靠它判断页面是否打开），地址同时交给主 WebView：
                        // 主窗口历史保留，返回键才能回到 dsh
                        val popup = WebView(ctx)
                        popup.settings.javaScriptEnabled = true
                        popup.webViewClient = object : WebViewClient() {
                            override fun onPageStarted(
                                popupView: WebView?,
                                popupUrl: String?,
                                favicon: android.graphics.Bitmap?,
                            ) {
                                if (popupUrl.isNullOrBlank() || popupUrl == "about:blank") return
                                // 非 Harnel 本地页面的弹窗交给系统浏览器，不在应用内打开
                                if (!isLocalDshUrl(popupUrl) && !isInternalWebUrl(popupUrl)) {
                                    openExternalUrl(ctx, popupUrl)
                                    popupView?.stopLoading()
                                    popupView?.post { runCatching { popupView.destroy() } }
                                    return
                                }
                                view?.loadUrl(popupUrl)
                                popupView?.stopLoading()
                                popupView?.post { runCatching { popupView.destroy() } }
                            }
                        }
                        transport.webView = popup
                        resultMsg.sendToTarget()
                        return true
                    }
                }
                setDownloadListener { downloadUrl, userAgent, disposition, mimeType, _ ->
                    if (!downloadUrl.startsWith("http")) return@setDownloadListener
                    runCatching {
                        val fileName = URLUtil.guessFileName(downloadUrl, disposition, mimeType)
                        val request = DownloadManager.Request(Uri.parse(downloadUrl))
                            .setTitle(fileName)
                            .setNotificationVisibility(
                                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
                            )
                            .setDestinationInExternalPublicDir(
                                Environment.DIRECTORY_DOWNLOADS,
                                fileName,
                            )
                        mimeType?.takeIf { it.isNotBlank() }?.let { request.setMimeType(it) }
                        userAgent?.takeIf { it.isNotBlank() }
                            ?.let { request.addRequestHeader("User-Agent", it) }
                        CookieManager.getInstance().getCookie(downloadUrl)
                            ?.let { request.addRequestHeader("Cookie", it) }
                        val manager = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                        manager.enqueue(request)
                        Toast.makeText(ctx, "已开始下载：$fileName", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(ctx, "下载失败", Toast.LENGTH_SHORT).show()
                    }
                }
                webViewClient = object : WebViewClient() {
                    /** 应用内只保留 Harnel 自己的本地页面，其余链接一律用系统浏览器打开。 */
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: android.webkit.WebResourceRequest?,
                    ): Boolean {
                        val target = request?.url?.toString().orEmpty()
                        if (request?.isForMainFrame != true) return false
                        if (target.isBlank() || isLocalDshUrl(target) || isInternalWebUrl(target)) return false
                        openExternalUrl(ctx, target)
                        return true
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        updateAuthNotification(url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        updateAuthNotification(url)
                        // 系统 WebView 会把视口高度单位算成 0，页面整屏塌陷成空白：
                        // 这里只修正单位换算，不改 dsh 的任何界面元素与配色
                        view?.evaluateJavascript(com.hermes.mobile.ui.VH_FIX_JS, null)
                        // 只读取 dsh 自己的主题变量来给系统栏取色，不改动页面的任何内容
                        view?.evaluateJavascript(CHROME_SYNC_JS, null)
                        // 对话里的本地文件链接改由宿主用系统应用打开（图片仍走官方大图预览）
                        view?.evaluateJavascript(MEDIA_LINK_JS, null)
                        // 聊天里的图片默认折叠成一行，点开展开
                        view?.evaluateJavascript(FOLD_IMAGES_JS, null)
                        // 版本号判断覆盖不到的旧内核：脚本已经报过语法错误、页面又一直是空白，
                        // 就按「WebView 不兼容」处理，避免用户对着白屏猜
                        view?.postDelayed({
                            runCatching {
                                view.evaluateJavascript(RENDERED_JS) { result ->
                                    if (result != "true" && scriptErrors > 0) renderFailed = true
                                }
                            }
                        }, 10_000)
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: android.webkit.WebResourceRequest?,
                    ): android.webkit.WebResourceResponse? {
                        // 仅调试包记录接口请求：正式包逐条打印会刷满日志并拖慢页面加载
                        if (BuildConfig.DEBUG) {
                            val requestUrl = request?.url?.toString().orEmpty()
                            if (!requestUrl.contains("/assets/") && !requestUrl.contains(".js") && !requestUrl.contains(".css")) {
                                RuntimeLogger.append("web ${request?.method} $requestUrl")
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: android.webkit.WebResourceRequest?,
                        errorResponse: android.webkit.WebResourceResponse?,
                    ) {
                        RuntimeLogger.append("http ${errorResponse?.statusCode} ${request?.url}")
                        // 主文档 401 说明 token 失效（服务重启过），让服务重新签发
                        if (errorResponse?.statusCode == 401 && request?.isForMainFrame == true) {
                            DshServer.retry()
                        }
                    }
                }
                // 必须等首次布局完成再加载：否则 Chromium 会把 vh/dvh 算成 0，
                // dsh 的整页布局会塌陷成白屏
                addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                    val ready = right > left && bottom > top
                    if (ready && url != null && loadedUrl != url) {
                        loadedUrl = url
                        loadUrl(url)
                    }
                }
                webView = this
            }
        },
        update = { view ->
            // url 从「未就绪」变成真实地址时触发加载（WebView 已提前建好并完成布局）
            if (view is WebView && url != null && loadedUrl != url && view.width > 0 && view.height > 0) {
                loadedUrl = url
                view.loadUrl(url)
            }
        },
        onRelease = { view ->
            if (view is WebView) {
                view.stopLoading()
                view.removeJavascriptInterface(BRIDGE_NAME)
                view.destroy()
            }
        },
    )
}

/** 承载 dsh 页面的 WebView：只做宿主侧配置，不拦截任何手势。 */
private class HostWebView(context: Context) : WebView(context)

/** 页面调用宿主能力的桥对象名。 */
private const val BRIDGE_NAME = "__harnel"

/**
 * 页面与宿主之间的桥：只把 dsh 自己的主题变量读出来交给宿主，不给页面加任何能力。
 * 只有本地 dsh 页面可以调用，外部授权页一律忽略。
 *
 * 类必须是 public（Kotlin 的 internal 编译后即 public）：WebView 靠反射调用桥方法，
 * 包级私有的类会导致调用直接失败。
 */
internal class PageBridge(
    private val context: Context,
    private val isLocalPage: () -> Boolean,
    private val onChrome: (Int, Boolean, Int, Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    /**
     * 页面把当前主题色（读取 dsh 的 CSS 变量后解析出来的颜色）交给宿主：
     * 顶部与底部分别对应状态栏、导航栏，mode 为 light/dark，决定系统栏图标的明暗。
     */
    @JavascriptInterface
    fun chrome(statusHex: String?, statusMode: String?, navHex: String?, navMode: String?) {
        if (!isLocalPage()) return
        val status = parseColor(statusHex) ?: return
        val nav = parseColor(navHex) ?: status
        main.post {
            onChrome(status, statusMode != "dark", nav, navMode != "dark")
        }
    }

    /**
     * 对话里的本地文件链接：页面把容器绝对路径交给宿主，宿主复制到缓存后用系统应用打开。
     * 复制是必须的——容器里的文件挂在 App 私有目录下，外部应用拿不到读权限。
     */
    @JavascriptInterface
    fun openFile(path: String?) {
        if (!isLocalPage()) return
        val target = path?.trim().orEmpty()
        if (!target.startsWith("/") || target.contains("..")) return
        Thread({
            val source = resolveContainerFile(target)
            val copied = source?.let { copyToOpenCache(it) }
            if (copied == null) {
                toast("打不开这个文件：${target.substringAfterLast('/')}")
                return@Thread
            }
            main.post { launchViewer(copied) }
        }, "harnel-open").apply { isDaemon = true }.start()
    }

    /**
     * 容器路径 → 安卓侧真实文件。
     * 容器的 /root 是共享目录的 bind 挂载，宿主要从共享目录读；
     * /root/.dsh 等内部配置和其余路径就在 rootfs 镜像里。
     */
    private fun resolveContainerFile(path: String): File? {
        val shared = RuntimePaths.sharedDir
        val rootfs = RuntimePaths.rootfs
        val candidates = when {
            path.startsWith("/root/") -> {
                val rel = path.removePrefix("/root/")
                if (rel == ".dsh" || rel.startsWith(".dsh/")) {
                    listOf(File(rootfs, path.removePrefix("/")))
                } else {
                    listOf(File(shared, rel), File(rootfs, path.removePrefix("/")))
                }
            }
            else -> listOf(File(rootfs, path.removePrefix("/")))
        }
        return candidates.firstOrNull { it.isFile }
    }

    /** 复制到 cache/open，文件名保留（系统应用靠后缀识别类型）。 */
    private fun copyToOpenCache(source: File): File? = runCatching {
        val dir = File(context.cacheDir, "open").apply { mkdirs() }
        val name = source.name.substringAfterLast('/').ifBlank { "file" }
        val dest = File(dir, name)
        // 同名文件被改写但长度恰好不变时也要重新复制，靠修改时间兜底
        if (dest.exists() && (dest.length() != source.length() || dest.lastModified() < source.lastModified())) {
            dest.delete()
        }
        // 缓存目录只增不减：顺手清掉超过一天的旧文件，避免长期占用空间
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { old ->
            if (old.isFile && old != dest && now - old.lastModified() > 24 * 60 * 60 * 1000L) {
                old.delete()
            }
        }
        if (!dest.exists()) {
            source.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
        }
        dest
    }.getOrNull()

    private fun launchViewer(file: File) {
        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
        val intent = runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }.getOrNull() ?: return
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        if (!opened) toast("没有可以打开 ${file.name} 的应用")
    }

    private fun toast(text: String) {
        main.post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }

    private fun parseColor(hex: String?): Int? = runCatching {
        android.graphics.Color.parseColor(hex ?: return null)
    }.getOrNull()
}

/** WebView 不可用或版本过低时的提示页：服务本身已经在跑，只是界面渲染不出来。 */
@Composable
private fun WebViewProblem(
    title: String,
    message: String,
    onOpenSettings: () -> Unit,
    onRecheck: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HermesColors.Background)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = AppTier.name,
            style = chromeStyle(18.sp),
            color = HermesColors.TextPrimary,
        )
        Spacer(Modifier.height(16.dp))
        HermesCard(modifier = Modifier.fillMaxWidth()) {
            CardTitle(title)
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = HermesColors.TextSecondary,
            )
        }
        Spacer(Modifier.height(20.dp))
        HermesPrimaryButton(
            text = "打开系统设置",
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        HermesOutlineButton(
            text = "重新检测",
            onClick = onRecheck,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 是否是 Harnel 自己的 dsh 本地页面（精确匹配协议与主机，避免前缀伪造）。 */
private fun isLocalDshUrl(url: String): Boolean {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    return uri.scheme == "http" && uri.host == "127.0.0.1"
}

/** WebView 自身使用的内部地址，不交给外部应用。 */
private fun isInternalWebUrl(url: String): Boolean =
    url.startsWith("about:") || url.startsWith("data:") ||
        url.startsWith("javascript:") || url.startsWith("blob:")

/** 用系统浏览器/外部应用打开链接。 */
private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (runCatching { context.startActivity(intent) }.isFailure) {
        Toast.makeText(context, "没有可以打开这个链接的应用", Toast.LENGTH_SHORT).show()
    }
}

/**
 * 对话里的本地文件链接（`[名字](/绝对路径)`）不让网页打开右侧预览，
 * 而是把路径交给宿主：宿主用手机上的应用打开，图片仍然走官方的大图预览。
 * 只认官方渲染出来的文件行：button.fileLink + title 是绝对路径。
 */
private const val MEDIA_LINK_JS = """
(function () {
  if (window.__harnelMediaLinks) return 'true';
  window.__harnelMediaLinks = true;
  document.addEventListener('click', function (event) {
    var node = event.target;
    while (node && node !== document.body) {
      if (node.tagName === 'BUTTON') {
        var cls = (node.className || '').toString();
        var title = (node.getAttribute('title') || '').trim();
        var bridge = window.__harnel;
        if (cls.indexOf('fileLink') >= 0 && title.charAt(0) === '/' && bridge &&
            typeof bridge.openFile === 'function') {
          event.preventDefault();
          event.stopPropagation();
          bridge.openFile(title);
        }
        return;
      }
      node = node.parentElement;
    }
  }, true);
  return 'true';
})()
"""

/**
 * 聊天里的本地图片默认折叠成一行，点一下在消息里展开，点「收起」再折回去。
 * 只给官方渲染出来的图片按钮加一个属性，具体样式由注入的 <style> 决定，
 * 不往页面里插节点，也不改 dsh 自己的任何界面元素。
 */
private const val FOLD_IMAGES_JS = """
(function () {
  var STYLE_ID = 'harnel-fold-style';

  if (!document.getElementById(STYLE_ID)) {
    var style = document.createElement('style');
    style.id = STYLE_ID;
    style.textContent =
      // 折叠态：一枚小胶囊，不占整行
      'button[data-harnel-fold="1"]{display:inline-flex!important;align-items:center;' +
      'width:auto!important;max-width:100%;box-sizing:border-box;margin:2px 0;' +
      'padding:3px 10px;border:1px solid rgba(128,128,128,.3);border-radius:999px;' +
      'font-size:12px;line-height:1.5;text-align:left;opacity:.75;' +
      'color:var(--dsw-alias-text-secondary,inherit);}' +
      'button[data-harnel-fold="1"]>img{display:none;}' +
      'button[data-harnel-fold="1"]::before{content:attr(data-harnel-label);}' +
      // 展开态：只占一块缩略图大小，点图片仍然能看原图
      'button[data-harnel-fold="2"]{display:inline-block!important;max-width:100%!important;}' +
      'button[data-harnel-fold="2"]>img{display:block!important;width:auto!important;' +
      'height:auto!important;max-width:100%!important;max-height:150px!important;' +
      'aspect-ratio:auto!important;object-fit:contain!important;border-radius:8px!important;}' +
      'button[data-harnel-fold="2"]::after{content:attr(data-harnel-collapse);' +
      'display:block;width:100%;padding:3px 0;font-size:11px;text-align:center;opacity:.55;' +
      'color:var(--dsw-alias-text-secondary,inherit);}';
    document.head.appendChild(style);
  }

  /** 跟随 dsh 界面语言：优先读界面语言设置，其次 html lang，最后系统语言。 */
  function isZh() {
    try {
      for (var i = 0; i < localStorage.length; i++) {
        var key = localStorage.key(i) || '';
        if (!/locale|lang/i.test(key)) continue;
        var value = (localStorage.getItem(key) || '').toLowerCase();
        if (value.indexOf('zh') >= 0) return true;
        if (value.indexOf('en') >= 0) return false;
      }
    } catch (e) {}
    var lang = (document.documentElement.lang || '').toLowerCase();
    if (lang) return lang.indexOf('zh') === 0;
    return (navigator.language || '').toLowerCase().indexOf('zh') === 0;
  }

  function isLocalImage(img) {
    return (img.getAttribute('src') || '').indexOf('/api/file?') >= 0;
  }

  function scan() {
    var zh = isZh();
    var collapse = zh ? '收起图片' : 'Collapse image';
    var imgs = document.querySelectorAll('button > img');
    for (var i = 0; i < imgs.length; i++) {
      var img = imgs[i];
      if (!isLocalImage(img)) continue;
      var btn = img.parentElement;
      if (!btn || btn.closest('[role="dialog"]')) continue;
      if (!btn.getAttribute('data-harnel-fold')) btn.setAttribute('data-harnel-fold', '1');
      var alt = (img.getAttribute('alt') || '').trim();
      if (alt.length > 16) alt = alt.slice(0, 16) + '…';
      btn.setAttribute('data-harnel-label', zh
        ? (alt ? '图片 · ' + alt + ' · 点击展开' : '图片 · 点击展开')
        : (alt ? 'Image · ' + alt + ' · tap to expand' : 'Image · tap to expand'));
      btn.setAttribute('data-harnel-collapse', collapse);
    }
  }

  if (!window.__harnelFold) {
    window.__harnelFold = true;
    document.addEventListener('click', function (event) {
      var node = event.target;
      var btn = node && node.closest ? node.closest('button[data-harnel-fold]') : null;
      if (!btn) return;
      var state = btn.getAttribute('data-harnel-fold');
      if (state === '1') {
        // 折叠状态：这一下只用来展开，不触发官方大图
        event.preventDefault();
        event.stopPropagation();
        btn.setAttribute('data-harnel-fold', '2');
        return;
      }
      // 展开状态：只有点图片下方的「收起」条才折叠，点图片本身照旧看大图
      var img = btn.querySelector('img');
      var rect = img ? img.getBoundingClientRect() : null;
      if (rect && event.clientY > rect.bottom) {
        event.preventDefault();
        event.stopPropagation();
        btn.setAttribute('data-harnel-fold', '1');
      }
    }, true);

    var pending = 0;
    new MutationObserver(function () {
      if (pending) return;
      pending = setTimeout(function () { pending = 0; scan(); }, 150);
    }).observe(document.body, { childList: true, subtree: true });
    // 界面语言切换不刷新页面，靠轮询把文字跟上
    setInterval(scan, 2000);
  }

  scan();
  return 'true';
})()
"""

/** 页面是否已经渲染出内容：旧内核解析失败时 document 里永远是空的。 */
private const val RENDERED_JS = """(function () {
  var body = document.body;
  if (!body) return false;
  if (body.innerText && body.innerText.trim().length > 0) return true;
  var root = document.getElementById('root');
  return !!(root && root.children.length > 0);
})()
"""


/**
 * 读 dsh 自己的主题变量，把页面底色同步给系统状态栏与导航栏。
 *
 * 全程只读：既不插入元素也不改样式，dsh 前端保持官方原样。变量定义在 body 上，
 * 直接取值解析；取不到才退到 body/documentElement 的背景色。
 */
private const val CHROME_SYNC_JS = """
(function () {
  if (window.__harnelChrome) return 'true';
  window.__harnelChrome = true;
  var last = '';

  var CANDIDATES = [
    '--dsw-alias-bg-base',
    '--dsw-alias-bg-l1',
    '--dsw-alias-bg-layer-1',
    '--dsw-alias-bg-layer-2',
    '--dsw-alias-bg-elevated'
  ];

  function parse(value) {
    if (!value) return null;
    var text = String(value).trim();
    var r, g, b, a = 1;
    var m = text.match(/rgba?\(([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:[,\s/]+([\d.]+))?\)/);
    if (m) {
      r = +m[1]; g = +m[2]; b = +m[3];
      if (m[4] !== undefined) a = parseFloat(m[4]);
    } else {
      var hex = text.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
      if (!hex) return null;
      var h = hex[1];
      if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
      r = parseInt(h.slice(0, 2), 16);
      g = parseInt(h.slice(2, 4), 16);
      b = parseInt(h.slice(4, 6), 16);
    }
    if (a < 0.05) return null;
    r = Math.round(r); g = Math.round(g); b = Math.round(b);
    var lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
    var out = '#' + [r, g, b].map(function (v) {
      return ('0' + v.toString(16)).slice(-2);
    }).join('');
    return out + '|' + (lum < 0.5 ? 'dark' : 'light');
  }

  function fromVar(name) {
    try {
      var body = document.body;
      if (!body) return null;
      return parse(getComputedStyle(body).getPropertyValue(name));
    } catch (e) {
      return null;
    }
  }

  function fromElement(el) {
    try {
      return el ? parse(getComputedStyle(el).backgroundColor) : null;
    } catch (e) {
      return null;
    }
  }

  function resolve() {
    for (var i = 0; i < CANDIDATES.length; i++) {
      var value = fromVar(CANDIDATES[i]);
      if (value) return value;
    }
    return fromElement(document.body) || fromElement(document.documentElement) || '#ffffff|light';
  }

  function sync() {
    try {
      if (!window.__harnel || !document.body) return;
      var value = resolve();
      if (value === last) return;
      last = value;
      var parts = value.split('|');
      window.__harnel.chrome(parts[0], parts[1], parts[0], parts[1]);
    } catch (e) {}
  }

  sync();
  // 用大一点的间隔兜底：主题切换、路由切换都能在一次轮询内跟上
  setInterval(sync, 800);
  try {
    var pending = false;
    new MutationObserver(function () {
      if (pending) return;
      pending = true;
      setTimeout(function () { pending = false; sync(); }, 200);
    }).observe(document.documentElement, { attributes: true, childList: true, subtree: true });
  } catch (e) {}
  return 'true';
})()
"""


/**
 * 返回键交给页面自己处理：依次尝试关闭浮层、收起侧栏、让出输入焦点。
 * 返回 "true" 表示页面消费了这次返回，宿主不再退出。
 */
private const val BACK_JS = """
(function () {
  function visible(e) {
    var r = e.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }
  function label(e) {
    return ((e.getAttribute('aria-label') || '') + ' ' + (e.getAttribute('title') || '') + ' ' +
      (e.innerText || '')).trim().toLowerCase();
  }
  var buttons = document.querySelectorAll('button');
  var close = null;
  var collapse = null;
  for (var i = 0; i < buttons.length; i++) {
    var b = buttons[i];
    if (!visible(b)) continue;
    var text = label(b);
    if (!close && (text === 'close' || text.indexOf('close ') === 0 ||
        /close/i.test((b.className || '').toString()))) {
      close = b;
    }
    if (!collapse && text.indexOf('collapse sidebar') >= 0) collapse = b;
  }
  if (close) { close.click(); return 'true'; }
  if (collapse) { collapse.click(); return 'true'; }
  var active = document.activeElement;
  if (active && (active.tagName === 'INPUT' || active.tagName === 'TEXTAREA')) {
    active.blur();
    return 'true';
  }
  return 'false';
})()
"""
