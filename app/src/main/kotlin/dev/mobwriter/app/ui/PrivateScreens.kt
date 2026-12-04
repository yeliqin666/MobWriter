package dev.mobwriter.app.ui

import dev.mobwriter.app.BuildConfig
import android.content.ActivityNotFoundException
import androidx.browser.customtabs.CustomTabsIntent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.mobwriter.app.core.blog.*
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.OkHttpTransport
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.sync.*
import dev.mobwriter.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val AccountNamePattern = Regex("^[A-Za-z0-9_]{3,64}$")
private const val AccountNameRule = "账号名需以字母、数字或下划线组成，共 3 至 64 位。"

@Composable
internal fun AccountGate(content: @Composable (CloudAccount, () -> Unit) -> Unit) {
    val context = LocalContext.current
    val opened = remember { runCatching { PrivateAccountStore(context) } }
    val store = opened.getOrNull()
    if (store == null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                opened.exceptionOrNull()?.message ?: "无法打开加密的账号存储，请重试。",
                color = Cinnabar,
                style = MiuixTheme.textStyles.body1,
            )
        }
        return
    }
    var account by remember { mutableStateOf(store.load()) }
    val current = account
    if (current != null) {
        key(current.scope) { content(current) { store.forget(); account = null } }
        return
    }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var register by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    fun passwordStrength(text: String): Int {
        if (text.length < 8) return 0
        var score = 0
        if (text.any { it.isDigit() }) score++
        if (text.any { it.isUpperCase() || it.isLowerCase() }) score++
        if (text.any { !it.isLetterOrDigit() }) score++
        return when {
            score >= 3 -> 3
            score == 2 -> 2
            else -> 1
        }
    }

    fun submit() {
        if (busy || username.isBlank() || password.isEmpty()) return
        if (register && !AccountNamePattern.matches(username.trim())) {
            error = AccountNameRule
            return
        }
        if (register && password != confirmPassword) {
            error = "两次输入的密码不一致。"
            return
        }
        focusManager.clearFocus()
        busy = true
        error = ""
        notice = ""
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    val base = store.officialAddress(BuildConfig.UPDATE_OWNER, BuildConfig.UPDATE_REPO)
                    val api = SyncClient(base)
                    if (register) {
                        api.register(username, password)
                        null
                    } else {
                        CloudAccount(base, api.login(username, password)).also(store::save)
                    }
                }
                password = ""
                showPassword = false
                if (next == null) {
                    username = username.trim()
                    register = false
                    notice = "注册成功，请输入密码登录。"
                } else {
                    account = next
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncError) {
                error = e.message ?: "账号请求失败，请重试。"
            } catch (e: Exception) {
                error = "暂时无法连接 MobWriter，请稍后重试。"
            } finally {
                busy = false
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        val minContentHeight = (maxHeight - 48.dp).coerceAtLeast(0.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .heightIn(min = minContentHeight),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MobWriterBrand(logoSize = 80.dp)
                Spacer(Modifier.height(28.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        InkSegment(listOf("登录", "注册"), if (register) 1 else 0, onSelect = {
                            if (!busy) {
                                register = it == 1
                                showPassword = false
                                confirmPassword = ""
                                notice = ""
                                error = ""
                            }
                        })
                        InkField(
                            value = username,
                            onValueChange = { if (!busy) username = it },
                            label = "账号名",
                            supporting = if (register) "以字母、数字或下划线开头，仅含这三类字符，3 至 64 位，且不能重复。" else "",
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        )
                        InkField(
                            value = password,
                            onValueChange = { if (!busy) password = it },
                            label = "密码",
                            supporting = if (register) {
                                val strength = passwordStrength(password)
                                val label = listOf("至少 8 个字符", "弱", "中", "强")[strength]
                                if (strength == 0) label else "至少 8 个字符 · $label"
                            } else "",
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            trailing = {
                                AppIconButton(
                                    label = if (showPassword) "隐藏密码" else "显示密码",
                                    onClick = { showPassword = !showPassword },
                                    tint = Muted,
                                ) {
                                    Icon(
                                        if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                    )
                                }
                            },
                        )
                        if (register) {
                            InkField(
                                value = confirmPassword,
                                onValueChange = { if (!busy) confirmPassword = it },
                                label = "确认密码",
                                supporting = if (confirmPassword.isNotEmpty() && confirmPassword != password) "两次密码不一致" else "",
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { submit() }),
                            )
                        }
                        if (notice.isNotEmpty()) {
                            Text(
                                notice,
                                color = Moss,
                                style = MiuixTheme.textStyles.footnote1,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        if (error.isNotEmpty()) {
                            Text(
                                error,
                                color = Cinnabar,
                                style = MiuixTheme.textStyles.footnote1,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        TextButton(
                            text = if (busy) "请稍候…" else if (register) "创建账号" else "登录",
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            enabled = !busy && username.isNotBlank() && password.isNotEmpty(),
                            onClick = ::submit,
                        )
                    }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
internal fun DraftLibraryScreen(
    account: CloudAccount,
    open: (String) -> Unit,
    back: (() -> Unit)? = null,
    onImportWeb: (() -> Unit)? = null,
    onConnectGitHub: (() -> Unit)? = null,
    onManualSetup: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
) {
    val ctx = LocalContext.current
    val library = remember { PrivateLibrary.open(ctx) }
    val generation by library.changes.collectAsState()
    val entries = remember(generation, account.scope) { library.list(account.scope) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun sync() {
        if (busy) return
        scope.launch {
            busy = true
            try { library.sync(account); status = "已同步" }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.localizedMessage ?: "已存到手机，等待同步" }
            finally { busy = false }
        }
    }
    LifecycleResumeEffect(account.scope) { sync(); onPauseOrDispose {} }
    fun create(kind: String, title: String = "", text: String = "") {
        val item = library.save(account.scope, Manuscript(UUID.randomUUID().toString(), 0, kind, title, text), 0)
        PrivateSyncWorker.schedule(ctx)
        open(item.doc.id)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                when (val loaded = withContext(Dispatchers.IO) { readImportedMarkdown(ctx, uri) }) {
                    is ImportedFile.Ready -> create("manuscript", loaded.title, loaded.markdown)
                    is ImportedFile.Failed -> status = loaded.message
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.localizedMessage ?: "读不到文件" }
        }
    }
    val pageTitle = if (onConnectGitHub != null) "墨哺" else "文稿与草稿"
    InkPage(pageTitle, onBack = back, bottomBar = bottomBar, refreshing = busy, onRefresh = ::sync) {
        if (onConnectGitHub != null || onImportWeb != null || onManualSetup != null) {
            item {
                InkGroup("连接博客（支持 Hexo / Astro）") {
                    onConnectGitHub?.let {
                        ArrowPreference(
                            title = "连接 GitHub 博客仓库",
                            summary = "授权 GitHub 后直接选仓库，自动识别文章目录并可发布",
                            onClick = it,
                        )
                    }
                    onImportWeb?.let {
                        ArrowPreference(
                            title = "从博客网址导入文章",
                            summary = "填 github.io、Vercel 或个人博客网址，免插件转成 Markdown",
                            onClick = it,
                        )
                    }
                    onManualSetup?.let {
                        ArrowPreference(
                            title = "手动填写仓库与令牌",
                            summary = "已有 GitHub 访问令牌时使用",
                            onClick = it,
                        )
                    }
                }
            }
        }
        item {
            InkGroup("文稿与草稿") {
                ArrowPreference(title = "新建草稿", onClick = { create("draft") })
                ArrowPreference(title = "从手机导入 Markdown 文件", onClick = { picker.launch(arrayOf("text/*", "application/octet-stream", "application/markdown")) })
                if (onConnectGitHub == null && onImportWeb != null) {
                    ArrowPreference(
                        title = "从博客网址导入文章",
                        summary = "填 github.io、Vercel 或个人博客网址，免插件转成 Markdown",
                        onClick = onImportWeb,
                    )
                }
                ArrowPreference(title = if (busy) "正在同步…" else "立即同步", summary = status.ifBlank { null }, onClick = ::sync)
            }
        }
        items(entries, key = { it.id }) { entry ->
            val state = if (entry.dirty) "等待同步" else "已同步"
            val kindLabel = if (entry.kind == "manuscript") "文稿" else "草稿"
            ArrowPreference(
                title = entry.title.ifBlank { if (entry.kind == "manuscript") "未命名文章" else "未命名草稿" },
                summary = "$kindLabel · $state",
                onClick = { open(entry.id) },
            )
        }
    }
}

@Composable
internal fun HostingAccounts(
    account: CloudAccount,
    back: () -> Unit,
    onPickGitHubRepo: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var providers by remember { mutableStateOf(emptyList<ProviderStatus>()) }
    var error by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }
    var awaitingGitHubAuth by remember { mutableStateOf(false) }
    fun refresh() { scope.launch {
        try {
            val loaded = withContext(Dispatchers.IO) { account.api().providers() }
            providers = loaded
            if (awaitingGitHubAuth && loaded.any { it.provider == "github" && it.linked }) {
                awaitingGitHubAuth = false
                onPickGitHubRepo?.invoke()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = "无法读取绑定状态，请重试。" }
    } }
    fun openExternal(url: String, failureMessage: String) {
        try {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(ctx, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            error = "手机上没有可打开授权页的浏览器。"
        } catch (_: Exception) {
            error = failureMessage
        }
    }
    val changes by HostingChanges.collectAsState()
    LifecycleResumeEffect(account.scope, changes) { refresh(); onPauseOrDispose {} }
    val github = providers.firstOrNull { it.provider == "github" }
    val others = providers.filter { it.provider != "github" }
    InkPage("连接托管平台", onBack = back) {
        if (github != null) {
            item {
                InkGroup(if (github.linked) "GitHub（已授权）" else "GitHub（推荐）") {
                    if (github.linked) {
                        onPickGitHubRepo?.let { pick ->
                            ArrowPreference(
                                title = "选择要编辑的博客仓库",
                                summary = "自动识别 Hexo / Astro 源码或 GitHub Pages",
                                onClick = pick,
                            )
                        }
                        if (github.installUrl.isNotBlank()) {
                            ArrowPreference(
                                title = "调整 GitHub 仓库授权范围",
                                summary = "在 GitHub 勾选或新增可访问的仓库",
                                onClick = { openExternal(github.installUrl, "无法打开 GitHub 仓库授权页。") },
                            )
                        }
                        ArrowPreference(
                            title = "解除 GitHub 绑定",
                            summary = if (pending == "github") "正在处理…" else "移除当前授权",
                            onClick = {
                                if (pending != null) return@ArrowPreference
                                pending = "github"
                                error = ""
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { account.api().disconnect("github") }
                                        refresh()
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: SyncError) { error = e.message ?: "解除绑定失败，请重试。" }
                                    catch (e: Exception) { error = "无法解除 GitHub 绑定，请重试。" }
                                    finally { pending = null }
                                }
                            },
                        )
                    } else {
                        Text(
                            "授权 GitHub 后可直接从仓库列表选择你的 Hexo / Astro 博客进行编辑和发布，无需手动创建令牌。",
                            color = Muted,
                            style = MiuixTheme.textStyles.footnote1,
                        )
                        ArrowPreference(
                            title = if (pending == "github") "正在打开授权页…" else if (github.available) "前往 GitHub 授权" else "GitHub（暂未开放）",
                            summary = if (github.available) "授权返回后将自动打开仓库选择列表" else "当前服务端尚未配置 GitHub 应用",
                            onClick = {
                                if (pending != null) return@ArrowPreference
                                pending = "github"
                                error = ""
                                scope.launch {
                                    try {
                                        val url = withContext(Dispatchers.IO) { account.api().authorize("github") }
                                        awaitingGitHubAuth = true
                                        openExternal(url, "无法打开 GitHub 授权，请重试。")
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: SyncError) {
                                        error = if (e.status == 503) "MobWriter 尚未开放 GitHub 绑定。" else e.message ?: "授权失败，请重试。"
                                    }
                                    catch (e: Exception) { error = "无法打开 GitHub 授权，请重试。" }
                                    finally { pending = null }
                                }
                            },
                        )
                    }
                    if (error.isNotEmpty()) Text(error, color = Cinnabar)
                }
            }
        }
        if (others.isNotEmpty()) {
            item {
                InkGroup("其他平台授权") {
                    others.forEach { provider ->
                        val name = when (provider.provider) {
                            "cloudflare" -> "Cloudflare Pages"
                            "vercel" -> "Vercel"
                            else -> provider.provider
                        }
                        val summary = when {
                            pending == provider.provider -> "正在处理…"
                            provider.linked -> "已绑定 · 点击解除"
                            provider.available -> "前往授权"
                            else -> "暂未开放"
                        }
                        ArrowPreference(title = name, summary = summary, onClick = {
                            if (pending != null) return@ArrowPreference
                            pending = provider.provider
                            error = ""
                            scope.launch {
                                try {
                                    if (provider.linked) {
                                        withContext(Dispatchers.IO) { account.api().disconnect(provider.provider) }
                                        refresh()
                                    } else {
                                        val url = withContext(Dispatchers.IO) { account.api().authorize(provider.provider) }
                                        openExternal(url, "无法打开 $name 授权，请重试。")
                                    }
                                } catch (e: CancellationException) { throw e }
                                catch (e: SyncError) {
                                    error = if (e.status == 503) "MobWriter 尚未开放 $name 绑定。" else e.message ?: "授权失败，请重试。"
                                }
                                catch (e: Exception) { error = "无法打开 $name 授权，请重试。" }
                                finally { pending = null }
                            }
                        })
                    }
                }
            }
        }
        if (providers.isEmpty()) {
            item {
                InkGroup("平台授权") {
                    if (error.isNotEmpty()) {
                        Text(error, color = Cinnabar)
                        ArrowPreference(title = "重试", onClick = { error = ""; refresh() })
                    } else {
                        Text("正在读取绑定状态…", color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun GitHubRepoPicker(
    account: CloudAccount,
    onBack: () -> Unit,
    onConnected: (BlogSettings) -> Unit,
    onImportPages: (String) -> Unit,
    onManual: (BlogSettings) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var detecting by remember { mutableStateOf<String?>(null) }
    var installUrl by remember { mutableStateOf("") }
    var repos by remember { mutableStateOf(emptyList<GitHubRepository>()) }
    var error by remember { mutableStateOf("") }
    var unsupportedServer by remember { mutableStateOf(false) }
    var pagesCandidate by remember { mutableStateOf<DetectedBlog.PublishedPages?>(null) }
    var manualCandidate by remember { mutableStateOf<DetectedBlog.ManualRequired?>(null) }
    var cachedToken by remember { mutableStateOf("") }

    fun loadRepos() {
        scope.launch {
            loading = true
            error = ""
            unsupportedServer = false
            try {
                val list = withContext(Dispatchers.IO) { account.api().githubRepositories() }
                installUrl = list.installUrl
                repos = list.repositories
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncError) {
                if (e.status == 404) {
                    unsupportedServer = true
                    error = "当前服务端尚未开启仓库列表接口，可先使用网页导入或手动填写仓库。"
                } else {
                    error = e.message ?: "读取 GitHub 仓库失败，请重试。"
                }
            } catch (_: Exception) {
                error = "无法连接 MobWriter 获取仓库列表，请重试。"
            } finally {
                loading = false
            }
        }
    }

    LifecycleResumeEffect(account.scope) {
        loadRepos()
        onPauseOrDispose {}
    }

    InkPage("选择 GitHub 仓库", onBack = onBack, refreshing = loading, onRefresh = ::loadRepos) {
        pagesCandidate?.let { pages ->
            item {
                InkGroup("已发现静态博客页面") {
                    Text(
                        "${pages.owner}/${pages.repo} 仓库里未找到 Hexo / Astro Markdown 源码，但检测到公开站点：",
                        color = Muted,
                        style = MiuixTheme.textStyles.footnote1,
                    )
                    Text(pages.siteUrl, color = Ink)
                    ArrowPreference(
                        title = "从该站点导入文章为 Markdown",
                        summary = "免插件抓取网页正文并保存为文稿",
                        onClick = { onImportPages(pages.siteUrl) },
                    )
                    ArrowPreference(
                        title = "手动填写分支与目录",
                        onClick = {
                            onManual(
                                BlogSettings(
                                    owner = pages.owner,
                                    repo = pages.repo,
                                    branch = pages.defaultBranch,
                                    token = cachedToken,
                                    authProvider = "github",
                                ),
                            )
                        },
                    )
                }
            }
        }
        manualCandidate?.let { manual ->
            item {
                InkGroup("未自动识别到博客目录") {
                    Text(
                        "在 ${manual.owner}/${manual.repo} 中未检测到标准的 Hexo（source/_posts）或 Astro（src/content）目录。",
                        color = Muted,
                        style = MiuixTheme.textStyles.footnote1,
                    )
                    ArrowPreference(
                        title = "手动填写分支与目录",
                        onClick = {
                            onManual(
                                BlogSettings(
                                    owner = manual.owner,
                                    repo = manual.repo,
                                    branch = manual.defaultBranch,
                                    token = cachedToken,
                                    authProvider = "github",
                                ),
                            )
                        },
                    )
                }
            }
        }
        item {
            InkGroup("已授权的仓库") {
                if (loading && repos.isEmpty()) {
                    Text("正在读取仓库列表…", color = Muted)
                }
                if (error.isNotEmpty()) {
                    Text(error, color = Cinnabar)
                    if (unsupportedServer) {
                        ArrowPreference(title = "从博客网址导入文章", onClick = { onImportPages("") })
                        ArrowPreference(title = "手动填写仓库", onClick = { onManual(BlogSettings()) })
                    } else {
                        ArrowPreference(title = "重试", onClick = ::loadRepos)
                    }
                }
                if (!loading && error.isEmpty() && repos.isEmpty()) {
                    Text("还没有可读写的 GitHub 仓库。", color = Muted)
                    if (installUrl.isNotBlank()) {
                        ArrowPreference(
                            title = "在 GitHub 选择仓库",
                            summary = "为 MobWriter 勾选要编辑的博客仓库",
                            onClick = {
                                runCatching {
                                    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(ctx, Uri.parse(installUrl))
                                }
                            },
                        )
                    }
                    ArrowPreference(title = "从博客网址导入文章", onClick = { onImportPages("") })
                }
                repos.forEach { repo ->
                    val fullName = "${repo.owner}/${repo.name}"
                    val busyThis = detecting == fullName
                    val tags = buildList {
                        add(repo.defaultBranch)
                        if (repo.name.endsWith(".github.io", ignoreCase = true) || repo.hasPages) add("GitHub Pages")
                        add(if (repo.private) "私有" else "公开")
                    }.joinToString(" · ")
                    ArrowPreference(
                        title = fullName,
                        summary = if (busyThis) "正在识别 Hexo / Astro 目录…" else tags,
                        onClick = {
                            if (detecting != null) return@ArrowPreference
                            detecting = fullName
                            error = ""
                            pagesCandidate = null
                            manualCandidate = null
                            scope.launch {
                                try {
                                    val detected = withContext(Dispatchers.IO) {
                                        val tokenInfo = account.api().githubToken()
                                        cachedToken = tokenInfo.accessToken
                                        val client = GitHubClient(OkHttpTransport(), tokenInfo.accessToken)
                                        RepoBlogDetector.detect(client, repo, tokenInfo.accessToken)
                                    }
                                    when (detected) {
                                        is DetectedBlog.Source -> onConnected(detected.settings)
                                        is DetectedBlog.PublishedPages -> pagesCandidate = detected
                                        is DetectedBlog.ManualRequired -> manualCandidate = detected
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: SyncError) {
                                    error = e.message ?: "获取 GitHub 授权失败，请重试。"
                                } catch (_: Exception) {
                                    error = "探测仓库结构失败，请重试。"
                                } finally {
                                    detecting = null
                                }
                            }
                        },
                    )
                }
                if (repos.isNotEmpty() && installUrl.isNotBlank()) {
                    ArrowPreference(
                        title = "添加或调整仓库权限",
                        onClick = {
                            runCatching {
                                CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(ctx, Uri.parse(installUrl))
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun WebImportScreen(
    account: CloudAccount,
    initialUrl: String = "",
    back: () -> Unit,
    onOpenManuscript: (String) -> Unit,
    onDoneBatch: () -> Unit,
) {
    val ctx = LocalContext.current
    val library = remember { PrivateLibrary.open(ctx) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var urlInput by remember { mutableStateOf(initialUrl) }
    var discovering by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var discovery by remember { mutableStateOf<WebDiscovery?>(null) }
    val selectedUrls = remember { mutableStateListOf<String>() }
    var error by remember { mutableStateOf("") }
    var progressText by remember { mutableStateOf("") }

    fun scan() {
        if (discovering || importing || urlInput.isBlank()) return
        focusManager.clearFocus()
        discovering = true
        error = ""
        progressText = ""
        discovery = null
        selectedUrls.clear()
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val client = GitHubClient(OkHttpTransport(), "")
                    WebBlogImporter.discover(urlInput, client::readPublicText)
                }
                discovery = result
                val initialSelection = if (result.singleArticle || result.articles.size <= 10) {
                    result.articles.map { it.url }
                } else {
                    emptyList()
                }
                selectedUrls.addAll(initialSelection)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.localizedMessage ?: "无法读取该网页，请检查网址是否可公开访问。"
            } finally {
                discovering = false
            }
        }
    }

    LaunchedEffect(initialUrl) {
        if (initialUrl.isNotBlank() && discovery == null && !discovering) {
            scan()
        }
    }

    InkPage("从博客网址导入", onBack = back) {
        item {
            InkGroup("公开博客网址") {
                InkField(
                    value = urlInput,
                    onValueChange = { if (!discovering && !importing) urlInput = it },
                    label = "博客首页或单篇文章网址",
                    supporting = "支持 github.io、Vercel、Cloudflare Pages 及个人博客，无需安装插件。",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { scan() }),
                )
                TextButton(
                    text = if (discovering) "正在读取文章列表…" else "读取文章",
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    enabled = !discovering && !importing && urlInput.isNotBlank(),
                    onClick = ::scan,
                )
                if (error.isNotEmpty()) Text(error, color = Cinnabar)
            }
        }
        discovery?.let { found ->
            fun startImport() {
                if (importing) return
                val targets = found.articles.filter { it.url in selectedUrls }
                if (targets.isEmpty()) return
                importing = true
                error = ""
                scope.launch {
                    try {
                        val importedIds = mutableListOf<String>()
                        var skipped = 0
                        val client = GitHubClient(OkHttpTransport(), "")
                        for ((index, target) in targets.withIndex()) {
                            progressText = "正在导入 ${index + 1} / ${targets.size}：${target.title}"
                            val md = withContext(Dispatchers.IO) {
                                runCatching { WebBlogImporter.importArticle(target, client::readPublicText) }.getOrNull()
                            }
                            if (md == null) {
                                skipped++
                                continue
                            }
                            val id = UUID.randomUUID().toString()
                            library.save(
                                account.scope,
                                Manuscript(id, 0, "manuscript", md.title, md.markdown),
                                0,
                            )
                            importedIds += id
                        }
                        if (importedIds.isEmpty()) {
                            error = "所选文章均未能成功解析正文，请检查网址后重试。"
                            progressText = ""
                            return@launch
                        }
                        PrivateSyncWorker.schedule(ctx)
                        if (importedIds.size == 1 && skipped == 0) {
                            onOpenManuscript(importedIds.first())
                        } else {
                            onDoneBatch()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.localizedMessage ?: "导入文章失败，请重试。"
                        progressText = ""
                    } finally {
                        importing = false
                    }
                }
            }
            item {
                InkGroup("${found.sourceLabel} · 共 ${found.articles.size} 篇") {
                    if (!found.singleArticle && found.articles.size > 1) {
                        val allSelected = selectedUrls.size == found.articles.size
                        ArrowPreference(
                            title = if (allSelected) "取消全选" else "全选全部 ${found.articles.size} 篇文章",
                            summary = "已选 ${selectedUrls.size} / ${found.articles.size} 篇",
                            onClick = {
                                if (importing) return@ArrowPreference
                                selectedUrls.clear()
                                if (!allSelected) selectedUrls.addAll(found.articles.map { it.url })
                            },
                        )
                    }
                    if (progressText.isNotEmpty()) {
                        Text(progressText, color = Moss, style = MiuixTheme.textStyles.footnote1)
                    }
                    TextButton(
                        text = if (importing) "正在导入…" else "导入所选（${selectedUrls.size} 篇）转为 Markdown",
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = !discovering && !importing && selectedUrls.isNotEmpty(),
                        onClick = ::startImport,
                    )
                    found.articles.forEach { item ->
                        val checked = item.url in selectedUrls
                        SwitchPreference(
                            title = item.title.ifBlank { "未命名文章" },
                            summary = item.date.ifBlank { item.url.removePrefix(found.siteUrl) },
                            checked = checked,
                            onCheckedChange = { on ->
                                if (importing) return@SwitchPreference
                                if (on && item.url !in selectedUrls) selectedUrls.add(item.url)
                                else if (!on) selectedUrls.remove(item.url)
                            },
                        )
                    }
                }
            }
        }
    }
}

private sealed interface ImportedFile {
    data class Ready(val title: String, val markdown: String) : ImportedFile
    data class Failed(val message: String) : ImportedFile
}

private fun readImportedMarkdown(context: android.content.Context, uri: android.net.Uri): ImportedFile {
    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "未命名文章"
    val max = 2 * 1024 * 1024
    val stream = try {
        context.contentResolver.openInputStream(uri)
    } catch (_: Exception) {
        null
    } ?: return ImportedFile.Failed("文件无法读取，请重新选择")
    val bytes = try {
        stream.use { input ->
            val buffer = ByteArray(max + 1)
            var read = 0
            while (read < buffer.size) {
                val chunk = input.read(buffer, read, buffer.size - read)
                if (chunk < 0) break
                read += chunk
            }
            if (read > max) return ImportedFile.Failed("文件超过 2 MiB，请换一个较小的文件。")
            buffer.copyOf(read)
        }
    } catch (_: Exception) {
        return ImportedFile.Failed("文件无法读取，请重新选择")
    }
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: Exception) {
        return ImportedFile.Failed("文件不是有效的 UTF-8 文本，请重新选择。")
    }
    return ImportedFile.Ready(name.removeSuffix(".md"), text)
}

private sealed interface AvatarSource {
    data class Ready(val dataUri: String) : AvatarSource
    data class Rejected(val message: String) : AvatarSource
}

/** 先按文章插图的 12 MiB 上限读原图，再压成服务端接受的头像 data URI。 */
private fun readAvatarSource(context: android.content.Context, uri: android.net.Uri): AvatarSource {
    val max = ImageIntake.MAX_IMAGE_BYTES
    val stream = try {
        context.contentResolver.openInputStream(uri)
    } catch (_: Exception) {
        null
    } ?: return AvatarSource.Rejected("头像图片无法读取，请重新选择。")
    val bytes = try {
        stream.use { input ->
            val buffer = ByteArray(max + 1)
            var read = 0
            while (read < buffer.size) {
                val chunk = input.read(buffer, read, buffer.size - read)
                if (chunk < 0) break
                read += chunk
            }
            if (read > max) return AvatarSource.Rejected("头像原图超过 12 MiB，请换一张较小的图片。")
            buffer.copyOf(read)
        }
    } catch (_: Exception) {
        return AvatarSource.Rejected("头像图片无法读取，请重新选择。")
    }
    val encoded = encodeAvatarDataUri(bytes) ?: return AvatarSource.Rejected("这张图片无法解码，请换一张试试。")
    if (encoded.toByteArray(Charsets.UTF_8).size > 256 * 1024) {
        return AvatarSource.Rejected("压缩后的头像仍然超过限制，请换一张较小的图片。")
    }
    return AvatarSource.Ready(encoded)
}

/**
 * 账号资料编辑：昵称、账号名（一年限改一次，服务端把关）、头像。
 * 保存成功后把最新会话写回加密偏好，并回调刷新「我的」页。
 */
@Composable
internal fun ProfileScreen(
    cloud: CloudAccount,
    onSaved: (CloudAccount) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val opened = remember { runCatching { PrivateAccountStore(context) } }
    val store = opened.getOrNull()
    var nickname by remember { mutableStateOf(cloud.session.nickname) }
    var username by remember { mutableStateOf(cloud.session.username) }
    var avatarPreview by remember { mutableStateOf<ImageBitmap?>(decodeAvatarDataUri(cloud.session.avatar)) }
    var avatarDataUri by remember { mutableStateOf(cloud.session.avatar) }
    // 只提交本次确实改动过的字段，避免旧设备把未改的昵称/头像覆盖到服务端较新的数据。
    var nicknameDirty by remember { mutableStateOf(false) }
    var avatarDirty by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var avatarReading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var error by remember {
        mutableStateOf(if (store == null) opened.exceptionOrNull()?.message ?: "无法打开加密的账号存储，请重试。" else "")
    }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        avatarReading = true
        scope.launch {
            val picked = withContext(Dispatchers.IO) { readAvatarSource(context, uri) }
            when (picked) {
                is AvatarSource.Ready -> {
                    avatarDataUri = picked.dataUri
                    avatarDirty = true
                    avatarPreview = decodeAvatarDataUri(picked.dataUri)
                    error = ""
                }
                is AvatarSource.Rejected -> error = picked.message
            }
            avatarReading = false
        }
    }

    fun save() {
        val accountStore = store
        if (accountStore == null) {
            error = opened.exceptionOrNull()?.message ?: "无法打开加密的账号存储，请重试。"
            return
        }
        if (busy || avatarReading) return
        val trimmedNickname = nickname.trim()
        val trimmedUsername = username.trim()
        if (trimmedNickname.length > 40) {
            error = "昵称需为 40 个字符以内。"
            return
        }
        val usernameChanged = trimmedUsername.isNotEmpty() &&
            !trimmedUsername.equals(cloud.session.username, ignoreCase = true)
        if (usernameChanged && !AccountNamePattern.matches(trimmedUsername)) {
            error = AccountNameRule
            return
        }
        focusManager.clearFocus()
        busy = true
        error = ""
        notice = ""
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    cloud.api().updateProfile(
                        nickname = trimmedNickname.takeIf { nicknameDirty },
                        avatar = avatarDataUri.takeIf { avatarDirty }?.ifBlank { null },
                        username = trimmedUsername.takeIf { usernameChanged },
                    )
                }
                val newSession = cloud.session.copy(
                    userId = updated.userId,
                    username = updated.username,
                    nickname = updated.nickname,
                    avatar = updated.avatar,
                )
                val next = CloudAccount(cloud.address, newSession)
                accountStore.save(next)
                onSaved(next)
                // 保存成功后复位脏标记，基线已是服务端返回值；失败时保留标记以便重试。
                nicknameDirty = false
                avatarDirty = false
                nickname = updated.nickname
                avatarDataUri = updated.avatar
                notice = "资料已保存。"
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncError) {
                error = e.message ?: "资料保存失败，请重试。"
            } catch (_: Exception) {
                error = "暂时无法连接 MobWriter，请稍后重试。"
            } finally {
                busy = false
            }
        }
    }

    InkPage(title = "账号资料", onBack = onClose) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AvatarBadge(avatarPreview, false)
                Spacer(Modifier.height(12.dp))
                TextButton(
                    text = "更换头像",
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    enabled = !busy && !avatarReading,
                    onClick = { picker.launch("image/*") },
                )
            }
        }
        inkSection(title = "资料") {
            InkField(
                value = nickname,
                onValueChange = { if (!busy) { nickname = it; nicknameDirty = true } },
                label = "昵称",
                supporting = "40 个字符以内，可留空",
            )
            InkField(
                value = username,
                onValueChange = { if (!busy) username = it },
                label = "账号名",
                supporting = "一年只能修改一次。以字母、数字或下划线开头，仅含这三类字符。",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (!busy && !avatarReading) save() }),
            )
        }
        item {
            if (notice.isNotEmpty()) {
                Text(
                    notice,
                    color = Moss,
                    style = MiuixTheme.textStyles.footnote1,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            if (error.isNotEmpty()) {
                Text(
                    error,
                    color = Cinnabar,
                    style = MiuixTheme.textStyles.footnote1,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            TextButton(
                text = if (busy) "请稍候…" else "保存资料",
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
                enabled = !busy && !avatarReading,
                onClick = ::save,
            )
        }
    }
}
