package dev.mobwriter.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.mobwriter.app.R
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.OkHttpTransport
import dev.mobwriter.app.core.model.AccountSession
import dev.mobwriter.app.core.model.Appearance
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageCompressTier
import dev.mobwriter.app.core.model.ImageHostSettings
import dev.mobwriter.app.core.model.ImageMode
import dev.mobwriter.app.core.model.ImageStore
import dev.mobwriter.app.core.model.PostGrouping
import dev.mobwriter.app.core.model.PostListing
import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.core.model.SiteDefaults
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.core.model.connectionLabel
import dev.mobwriter.app.core.model.searchText
import dev.mobwriter.app.core.sync.Manuscript
import dev.mobwriter.app.data.PrivateLibrary
import dev.mobwriter.app.data.PrivateSyncWorker
import dev.mobwriter.app.data.CloudAccount
import dev.mobwriter.app.data.AccountStore
import dev.mobwriter.app.data.AppearanceStore
import dev.mobwriter.app.data.AvatarCache
import dev.mobwriter.app.data.DraftStore
import dev.mobwriter.app.data.ImageIntake
import dev.mobwriter.app.data.detail
import dev.mobwriter.app.data.label
import dev.mobwriter.app.data.StoredDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import com.kyant.backdrop.backdrops.layerBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.time.LocalDate
import java.util.UUID

private sealed interface Scene {
    data class Tabs(val tab: MainTab) : Scene
    data class Page(val overlay: Overlay) : Scene
}

private sealed interface Overlay {
    /** 账户信息表单。creating = 添加新账号。 */
    data class Settings(val creating: Boolean, val preset: BlogSettings? = null) : Overlay
    data object Library : Overlay
    data class Manuscript(val id: String) : Overlay
    data object Hosting : Overlay
    data object GitHubRepos : Overlay
    data class WebImport(val initialUrl: String = "") : Overlay
    data object Appearance : Overlay
    data object SwitchAccount : Overlay
    data object Profile : Overlay
    data class Edit(val remotePath: String?, val draftKey: String) : Overlay
    data object Search : Overlay
}

internal data class AccountChoice(
    val id: String,
    val label: String,
    val detail: String,
    val current: Boolean,
)

@Composable
fun MobWriterApp() {
    val context = LocalContext.current
    val appearanceStore = remember { AppearanceStore(context) }
    var appearance by remember { mutableStateOf(appearanceStore.load()) }
    MobWriterTheme(appearance) {
        var showSplash by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(1100)
            showSplash = false
        }
        UpdateHost {
            Box(Modifier.fillMaxSize().background(Paper)) {
                AppearanceBackground(appearance.background)
                AccountGate { cloud, signOut -> AppContent(
                    cloud = cloud, onLogout = signOut,
                    appearance = appearance,
                    onAppearance = { next ->
                        appearanceStore.save(next)
                        appearance = next
                    },
                ) }
                androidx.compose.animation.AnimatedVisibility(
                    visible = showSplash,
                    exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(420)),
                ) {
                    SplashCover()
                }
            }
        }
    }
}

@Composable
internal fun MobWriterBrand(
    logoSize: Dp = 120.dp,
    modifier: Modifier = Modifier,
) {
    val logo = painterResource(R.drawable.mobwriter_logo)
    val dark = LocalDarkMode.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = logo,
            contentDescription = null,
            modifier = Modifier.size(logoSize).then(
                if (dark) Modifier.drawBehind {
                    val radius = 1.25.dp.toPx()
                    val diagonal = radius * 0.7071f
                    val tint = ColorFilter.tint(Color.White)
                    for ((x, y) in listOf(
                        -radius to 0f, radius to 0f, 0f to -radius, 0f to radius,
                        -diagonal to -diagonal, diagonal to -diagonal, -diagonal to diagonal, diagonal to diagonal,
                    )) {
                        translate(x, y) { with(logo) { draw(size, colorFilter = tint) } }
                    }
                } else Modifier,
            ),
        )
        Text("墨哺", style = MiuixTheme.textStyles.title2, color = Ink)
        Text("MobWriter", color = Muted, style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun SplashCover() {
    Box(
        Modifier.fillMaxSize().background(Paper),
        contentAlignment = Alignment.Center,
    ) {
        MobWriterBrand()
    }
}

@Composable
private fun AppContent(
    cloud: CloudAccount,
    onLogout: () -> Unit,
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
) {
    val context = LocalContext.current
    val opened = remember(cloud.scope) { runCatching { AccountStore(context, cloud.scope) } }
    val store = opened.getOrNull()
    if (store == null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                opened.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "无法打开加密的账号存储，请重试。",
                color = Cinnabar,
                style = MiuixTheme.textStyles.body1,
            )
        }
        return
    }
    var session by remember(cloud.scope) { mutableStateOf(store.load()) }
    var currentCloud by remember { mutableStateOf(cloud) }
    LaunchedEffect(cloud) { currentCloud = cloud }
    val legacyStore = remember { runCatching { AccountStore(context) }.getOrNull() }
    val migration = remember { context.getSharedPreferences("private-account-migration", android.content.Context.MODE_PRIVATE) }
    var legacyAvailable by remember {
        mutableStateOf(!migration.contains("owner") && legacyStore?.load()?.accounts?.isNotEmpty() == true)
    }
    val settings = session.active?.settings ?: BlogSettings()
    val accountId = session.active?.id.orEmpty()
    var tab by remember { mutableStateOf(MainTab.Home) }
    val overlay = remember {
        mutableStateListOf<Overlay>()
    }
    val drafts = remember(accountId) { DraftStore(context, accountId) }
    val privateLibrary = remember { PrivateLibrary.open(context) }
    val privateGen by privateLibrary.changes.collectAsState()
    val cloudDrafts = remember(privateGen, cloud.scope) { privateLibrary.list(cloud.scope) }
    val avatarCache = remember { AvatarCache(context) }
    fun persist(next: AccountSession) {
        store.save(next)
        session = next
    }
    val blog = remember(settings, cloud.scope) {
        val refresh: (() -> String?)? = if (settings.authProvider == "github") {
            {
                runCatching {
                    val fresh = cloud.api().githubToken().accessToken
                    if (fresh.isNotBlank() && fresh != settings.token) {
                        val currentSession = store.load()
                        val updated = currentSession.replaceActive(settings.copy(token = fresh), accountId)
                        store.save(updated)
                    }
                    fresh
                }.getOrNull()
            }
        } else {
            null
        }
        BlogService(GitHubClient(OkHttpTransport(), settings.token, refresh), settings)
    }
    var author by remember { mutableStateOf("") }
    var avatar by remember { mutableStateOf<ImageBitmap?>(null) }
    var avatarLoading by remember { mutableStateOf(false) }
    LaunchedEffect(accountId, settings.owner, settings.repo, settings.branch, settings.token) {
        val currentAccount = accountId
        author = ""
        val cached = currentAccount.takeIf { it.isNotBlank() }?.let { avatarCache.read(it) }
        avatar = cached?.let { decodeAvatar(it) }
        if (settings.token.isBlank() || settings.owner.isBlank() || settings.repo.isBlank()) {
            avatarLoading = false
            return@LaunchedEffect
        }
        avatarLoading = avatar == null
        val profile = try {
            withContext(Dispatchers.IO) { blog.loadProfile() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (!isActive) return@LaunchedEffect
        if (profile == null) {
            avatarLoading = false
            return@LaunchedEffect
        }
        author = profile.author
        val fresh = profile.avatar?.let { bytes -> decodeAvatar(bytes)?.let { bytes to it } }
        when {
            fresh != null -> {
                avatarCache.write(currentAccount, fresh.first)
                avatar = fresh.second
            }
            profile.avatarMissing -> {
                avatarCache.delete(currentAccount)
                avatar = null
            }
        }
        avatarLoading = false
    }
    // 文章列表挂在整个应用上：换页回来不重新拉
    val catalogScope = androidx.compose.runtime.rememberCoroutineScope()
    LifecycleResumeEffect(cloud.scope) {
        catalogScope.launch {
            runCatching { privateLibrary.sync(cloud) }
        }
        onPauseOrDispose {}
    }
    val catalog = remember(blog, drafts) { PostCatalog(blog, drafts, catalogScope) }
    val knownTags = remember(catalog.posts) { catalog.posts.flatMap { it.tags }.distinct() }
    val knownCategories = remember(catalog.posts) { catalog.posts.flatMap { it.categories }.distinct() }
    var filter by remember(accountId) { mutableStateOf(PostFilter()) }
    fun pop() {
        if (overlay.isNotEmpty()) overlay.removeAt(overlay.lastIndex)
    }
    BackHandler(enabled = overlay.isNotEmpty(), onBack = ::pop)
    // 底栏只画一份，浮在页面外面；页面只给它让出位置，换页时它不跟着动
    val bottomBar: @Composable () -> Unit = { DockSpace() }
    val dockBackdrop = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    val scene = overlay.lastOrNull()?.let { Scene.Page(it) } ?: Scene.Tabs(tab)
    Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().layerBackdrop(dockBackdrop)) {
    AnimatedContent(
        targetState = scene,
        transitionSpec = {
            val from = initialState
            val to = targetState
            val forward = when {
                from is Scene.Tabs && to is Scene.Page -> true
                from is Scene.Page && to is Scene.Tabs -> false
                from is Scene.Tabs && to is Scene.Tabs -> to.tab.ordinal >= from.tab.ordinal
                else -> true
            }
            val fade = tween<Float>(220)
            val enter = fadeIn(fade) + slideInHorizontally { full -> if (forward) full / 5 else -full / 5 }
            val exit = fadeOut(fade) + slideOutHorizontally { full -> if (forward) -full / 8 else full / 5 }
            enter togetherWith exit
        },
        label = "page",
    ) { current ->
    when (val screen = (current as? Scene.Page)?.overlay) {
        null -> when ((current as Scene.Tabs).tab) {
            MainTab.Home -> key(accountId) {
                PostListScreen(
                    catalog = catalog,
                    blog = blog,
                    filter = filter,
                    onFilter = { filter = it },
                    onGrouping = { onAppearance(appearance.copy(grouping = it)) },
                    onSearch = { overlay.add(Overlay.Search) },
                    onOpen = { path -> overlay.add(Overlay.Edit(path, DraftStore.keyForRemote(path))) },
                    onNew = {
                        if (catalog.connected) {
                            overlay.add(Overlay.Edit(null, DraftStore.newKey()))
                        } else {
                            val id = UUID.randomUUID().toString()
                            privateLibrary.save(cloud.scope, Manuscript(id, 0, "draft", "", ""), 0)
                            PrivateSyncWorker.schedule(context)
                            overlay.add(Overlay.Manuscript(id))
                        }
                    },
                    onOpenDraft = { draft ->
                        overlay.add(Overlay.Edit(draft.document.path, draft.key.ifBlank { DraftStore.newKey() }))
                    },
                    cloudDrafts = cloudDrafts,
                    onOpenCloudDraft = { id -> overlay.add(Overlay.Manuscript(id)) },
                    onImportWeb = { overlay.add(Overlay.WebImport()) },
                    grouping = appearance.grouping,
                    bottomBar = bottomBar,
                )
            }
            MainTab.Me -> MeScreen(
                onOpenAccount = {
                    if (overlay.none { it is Overlay.Settings }) overlay.add(Overlay.Settings(creating = false))
                },
                onOpenProfile = { overlay.add(Overlay.Profile) },
                onOpenAppearance = {
                    if (overlay.none { it is Overlay.Appearance }) overlay.add(Overlay.Appearance)
                },
                appearance = appearance,
                onAppearance = onAppearance,
                author = currentCloud.session.nickname.ifBlank { currentCloud.session.username },
                onLibrary = { overlay.add(Overlay.Library) },
                onImportWeb = { overlay.add(Overlay.WebImport()) },
                onHosting = { overlay.add(Overlay.Hosting) },
                onImportLegacy = if (!legacyAvailable) null else ({
                    val legacy = legacyStore!!.load()
                    val merged = session.copy(accounts = (session.accounts + legacy.accounts).distinctBy { it.id },
                        activeId = session.activeId ?: legacy.activeId)
                    persist(merged)
                    DraftStore.migrateLooseDrafts(context, legacy.active?.id)
                    migration.edit().putString("owner", cloud.scope).commit()
                    legacyAvailable = false
                }),
                onCloudSignOut = {
                    catalogScope.launch {
                        withContext(Dispatchers.IO) { runCatching { cloud.api().logout() } }
                        onLogout()
                    }
                },
                accountLabel = session.active?.settings?.connectionLabel() ?: "MobWriter 账号",
                avatar = avatar,
                cloudAvatar = decodeAvatarDataUri(currentCloud.session.avatar),
                avatarLoading = avatarLoading,
                onSwitchAccount = {
                    if (overlay.none { it is Overlay.SwitchAccount }) overlay.add(Overlay.SwitchAccount)
                },
                bottomBar = bottomBar,
            )
        }
        Overlay.Library -> DraftLibraryScreen(
            account = cloud,
            open = { overlay.add(Overlay.Manuscript(it)) },
            back = ::pop,
            onImportWeb = { overlay.add(Overlay.WebImport()) },
        )
        is Overlay.Manuscript -> {
            val binding = remember(cloud.scope, screen.id) {
                var generation = 0L
                val labelAsDraft = privateLibrary.get(cloud.scope, screen.id)?.doc?.kind != "manuscript"
                PrivateManuscriptBinding(
                    load = {
                        val entry = privateLibrary.get(cloud.scope, screen.id) ?: return@PrivateManuscriptBinding null
                        generation = entry.generation
                        entry.doc.title to entry.doc.markdown
                    },
                    save = { title, markdown ->
                        val current = privateLibrary.get(cloud.scope, screen.id)
                        val gen = current?.generation ?: generation
                        val kind = current?.doc?.kind ?: "manuscript"
                        val saved = privateLibrary.save(
                            cloud.scope,
                            Manuscript(screen.id, current?.doc?.revision ?: 0, kind, title, markdown),
                            gen,
                        )
                        generation = saved.generation
                        PrivateSyncWorker.schedule(context)
                    },
                    sync = {
                        runCatching {
                            privateLibrary.sync(cloud)
                            true
                        }.getOrDefault(false)
                    },
                    removeAfterPublish = {
                        privateLibrary.removeLocal(cloud.scope, screen.id)
                    },
                    labelAsDraft = labelAsDraft,
                )
            }
            val editor = viewModel<EditorViewModel>(
                key = "${cloud.scope}/manuscript/${screen.id}",
                factory = EditorViewModelFactory(blog, drafts, "m-${screen.id}", null, binding),
            )
            val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
                if (uri != null) {
                    insertCompressedImage(context, editor, uri, settings.imageCompress)
                }
            }
            EditorScreen(
                viewModel = editor,
                blog = blog,
                suggestedTags = knownTags,
                suggestedCategories = knownCategories,
                onBack = ::pop,
                onPickImage = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                onPublished = { catalog.refresh(byUser = false) },
            )
        }
        Overlay.Hosting -> HostingAccounts(
            account = cloud,
            back = ::pop,
            onPickGitHubRepo = { overlay.add(Overlay.GitHubRepos) },
        )
        Overlay.GitHubRepos -> GitHubRepoPicker(
            account = cloud,
            onBack = ::pop,
            onConnected = { updated ->
                val existing = session.accounts.firstOrNull {
                    it.settings.owner.equals(updated.owner, ignoreCase = true) &&
                        it.settings.repo.equals(updated.repo, ignoreCase = true)
                }
                val next = if (existing != null) {
                    session.switchTo(existing.id).replaceActive(updated, existing.id)
                } else {
                    session.add(updated, UUID.randomUUID().toString())
                }
                persist(next)
                overlay.clear()
                tab = MainTab.Home
            },
            onImportPages = { siteUrl -> overlay.add(Overlay.WebImport(siteUrl)) },
            onManual = { preset -> overlay.add(Overlay.Settings(creating = true, preset = preset)) },
        )
        is Overlay.WebImport -> WebImportScreen(
            account = cloud,
            initialUrl = screen.initialUrl,
            back = ::pop,
            onOpenManuscript = { id ->
                pop()
                overlay.add(Overlay.Manuscript(id))
            },
            onDoneBatch = {
                overlay.clear()
                tab = MainTab.Home
            },
        )
        Overlay.Search -> SearchPage(
            catalog = catalog,
            onOpen = { path -> overlay.add(Overlay.Edit(path, DraftStore.keyForRemote(path))) },
            onOpenDraft = { draft ->
                overlay.add(Overlay.Edit(draft.document.path, draft.key.ifBlank { DraftStore.newKey() }))
            },
            cloudDrafts = cloudDrafts,
            onOpenCloudDraft = { id -> overlay.add(Overlay.Manuscript(id)) },
            onClose = ::pop,
        )
        Overlay.Appearance -> AppearanceScreen(
            appearance = appearance,
            onChange = onAppearance,
            onClose = ::pop,
        )
        Overlay.Profile -> ProfileScreen(
            cloud = currentCloud,
            onSaved = { next -> currentCloud = next },
            onClose = ::pop,
        )
        is Overlay.Settings -> SetupScreen(
            initial = screen.preset ?: if (screen.creating) BlogSettings() else settings,
            title = if (screen.creating) "添加账号" else "账户信息",
            onSave = { updated ->
                val wasSignedOut = session.active == null
                val next = if (screen.creating) {
                    session.add(updated, UUID.randomUUID().toString())
                } else {
                    session.replaceActive(updated, UUID.randomUUID().toString())
                }
                persist(next)
                overlay.clear()
                if (wasSignedOut || screen.creating) tab = MainTab.Home
            },
            // 还没有任何账号时这是第一页，没有可以返回的地方
            onClose = ::pop,
            onImportWeb = { url -> overlay.add(Overlay.WebImport(url)) },
            onGitHubRepos = { overlay.add(Overlay.GitHubRepos) },
        )
        Overlay.SwitchAccount -> SwitchAccountScreen(
            accounts = session.accounts.map { account ->
                AccountChoice(
                    id = account.id,
                    label = account.settings.connectionLabel(),
                    detail = account.settings.branch.trim(),
                    current = account.id == session.activeId,
                )
            },
            signedIn = session.active != null,
            onSwitch = { id ->
                persist(session.switchTo(id))
                overlay.clear()
            },
            onAdd = { overlay.add(Overlay.Settings(creating = true)) },
            onSignOut = {
                persist(session.signOut())
                overlay.clear()
                tab = MainTab.Me
            },
            onDelete = { id ->
                DraftStore.deleteAccountFiles(context, id)
                avatarCache.delete(id)
                val next = session.remove(id)
                persist(next)
                if (next.active == null) tab = MainTab.Me
            },
            onClose = ::pop,
        )
        is Overlay.Edit -> {
            val editor = viewModel<EditorViewModel>(
                key = "$accountId/${screen.draftKey}",
                factory = EditorViewModelFactory(blog, drafts, screen.draftKey, screen.remotePath),
            )
            val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
                if (uri != null) {
                    insertCompressedImage(context, editor, uri, settings.imageCompress)
                }
            }
            EditorScreen(
                viewModel = editor,
                blog = blog,
                suggestedTags = knownTags,
                suggestedCategories = knownCategories,
                onBack = ::pop,
                onPickImage = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                onPublished = { catalog.refresh(byUser = false) },
                onPrivateCopy = { title, markdown ->
                    val id = UUID.randomUUID().toString()
                    PrivateLibrary.open(context).save(cloud.scope, Manuscript(id, 0, "manuscript", title, markdown), 0)
                    PrivateSyncWorker.schedule(context)
                    overlay.add(Overlay.Manuscript(id))
                },
            )
        }
    }
    }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = scene is Scene.Tabs,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = fadeIn(tween(220)) + androidx.compose.animation.slideInVertically(tween(280)) { it / 2 },
        exit = fadeOut(tween(160)) + androidx.compose.animation.slideOutVertically(tween(220)) { it / 2 },
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalPageBackdrop provides dockBackdrop) {
            MainNavigationBar(tab = tab, onSelect = { tab = it })
        }
    }
    }
}

internal data class PostFilter(val category: String? = null, val tags: Set<String> = emptySet()) {
    val active: Boolean get() = category != null || tags.isNotEmpty()

    fun matches(post: PostSummary): Boolean =
        (category == null || category in post.categories) && tags.all { it in post.tags }

    fun toggleTag(tag: String): PostFilter = copy(tags = if (tag in tags) tags - tag else tags + tag)
}

private fun cloudEntryTitle(entry: dev.mobwriter.app.data.PrivateSummary): String =
    entry.title.ifBlank { if (entry.kind == "manuscript") "未命名文章" else "未命名草稿" }

/** 搜索页：顶上是 Miuix 原装搜索栏，命中的草稿和文章列在下面。 */
@Composable
private fun SearchPage(
    catalog: PostCatalog,
    onOpen: (String) -> Unit,
    onOpenDraft: (StoredDraft) -> Unit,
    cloudDrafts: List<dev.mobwriter.app.data.PrivateSummary> = emptyList(),
    onOpenCloudDraft: (String) -> Unit = {},
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    // 和主页同一份列表，不再自己拉一遍
    LaunchedEffect(Unit) { catalog.open() }
    val posts = catalog.posts
    val local = catalog.local
    val needle = query.trim()
    val hits = remember(needle, posts, local, cloudDrafts) {
        if (needle.isEmpty()) return@remember emptyList()
        buildList {
            local.forEach { draft ->
                val plain = draft.document.blocks.joinToString("\n") { it.searchText() }
                val title = draft.document.title.ifBlank { "未命名" }
                if (title.contains(needle, true) || plain.contains(needle, true)) {
                    add(Triple(title, bodyHit(plain, needle), { onOpenDraft(draft) }))
                }
            }
            cloudDrafts.forEach { entry ->
                val title = cloudEntryTitle(entry)
                if (title.contains(needle, true)) {
                    add(Triple(title, null, { onOpenCloudDraft(entry.id) }))
                }
            }
            posts.forEach { post ->
                val title = if (post.broken) "${post.title.ifBlank { "无法读取的文章" }}（无法解析）" else post.title
                val matches = title.contains(needle, true) || (!post.broken && post.plain.contains(needle, true))
                if (matches) {
                    add(Triple(title, if (post.broken) null else bodyHit(post.plain, needle), { onOpen(post.path) }))
                }
            }
        }
    }
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            SearchBar(
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = {},
                        expanded = true,
                        onExpandedChange = { if (!it) onClose() },
                        label = "搜索标题和正文",
                        leadingIcon = {
                            Icon(Icons.Outlined.Search, contentDescription = null, tint = Muted, modifier = Modifier.padding(start = 12.dp, end = 4.dp))
                        },
                    )
                },
                onExpandedChange = { if (!it) onClose() },
                modifier = Modifier.background(Paper).padding(top = 8.dp).statusBarsPadding(),
                expanded = true,
                outsideEndAction = {
                    Text(
                        "取消",
                        color = Cinnabar,
                        modifier = Modifier
                            .padding(end = 16.dp)
                            .clickable(interactionSource = null, indication = null, onClick = onClose),
                    )
                },
            ) {}
        },
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxHeight().overScrollVertical(),
            contentPadding = PaddingValues(top = inner.calculateTopPadding() + 8.dp, bottom = inner.calculateBottomPadding() + 24.dp),
        ) {
            when {
                needle.isEmpty() -> inkNote("在手机上的草稿、已导入的文章和仓库里的文章中查找。")
                hits.isEmpty() -> inkNote("没有找到「$needle」。")
                else -> inkSection(title = "${hits.size} 篇") {
                    hits.forEach { (title, hit, open) ->
                        BasicComponent(onClick = open) {
                            Text(title, style = ArticleListTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (hit != null) BodyPreview(hit)
                        }
                    }
                }
            }
        }
    }
}

/** 「我的」：头像和账户在上，原来的设置项平铺在下面，不再另开一页。 */
@Composable
internal fun MeScreen(
    onOpenAccount: () -> Unit,
    onOpenProfile: () -> Unit = {},
    onOpenAppearance: () -> Unit = {},
    appearance: Appearance = Appearance(),
    onAppearance: (Appearance) -> Unit = {},
    author: String = "",
    accountLabel: String = "未登录",
    avatar: ImageBitmap? = null,
    avatarLoading: Boolean = false,
    cloudAvatar: ImageBitmap? = null,
    onSwitchAccount: () -> Unit = {},
    onLibrary: (() -> Unit)? = null,
    onImportWeb: (() -> Unit)? = null,
    onImportLegacy: (() -> Unit)? = null,
    onHosting: (() -> Unit)? = null,
    onCloudSignOut: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit,
) {
    InkPage(title = "我的", bottomBar = bottomBar) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AvatarBadge(avatar ?: cloudAvatar, avatarLoading && avatar == null)
                Spacer(Modifier.height(12.dp))
                Text(
                    author.ifBlank { accountLabel },
                    style = MiuixTheme.textStyles.title3,
                    color = Ink,
                )
                if (author.isNotBlank()) {
                    Text(accountLabel, color = Muted, style = MiuixTheme.textStyles.body2, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        inkSection(title = "博客与发布") {
            onHosting?.let { ArrowPreference(title="连接 GitHub / 托管平台", summary="授权 GitHub 后可直接选博客仓库编辑与发布", onClick=it) }
            ArrowPreference(
                title = "账户信息",
                summary = if (accountLabel == "MobWriter 账号" || accountLabel == "未登录") "配置博客仓库、令牌与发布方式" else "当前博客：$accountLabel",
                onClick = onOpenAccount,
            )
            ArrowPreference(title = "昵称与头像", summary = "编辑昵称、账号名并更换头像", onClick = onOpenProfile)
            ArrowPreference(title = "切换账号", summary = "管理或切换多个已连接的博客", onClick = onSwitchAccount)
        }
        if (onLibrary != null || onImportWeb != null || onImportLegacy != null || onCloudSignOut != null) {
            inkSection(title = "文稿与账号") {
                onImportWeb?.let { ArrowPreference(title="从博客网址导入文章", summary="支持 github.io、Vercel 与个人博客，免插件导入为当前文章", onClick=it) }
                onLibrary?.let { ArrowPreference(title="文稿与草稿", summary="新建的云端草稿，以及已导入的文稿", onClick=it) }
                onImportLegacy?.let { ArrowPreference(title="导入本机旧版博客账号和草稿", onClick=it) }
                onCloudSignOut?.let { ArrowPreference(title="退出 MobWriter 账号", summary="仅退出当前账号，云端草稿和已导入的文章仍会保留", onClick=it) }
            }
        }
        inkSection(title = "显示") {
            ArrowPreference(title = "外观", summary = appearance.summary(), onClick = onOpenAppearance)
        }
        inkSection(title = "关于") {
            UpdateSettingRow()
        }
    }
}

@Composable
internal fun AvatarBadge(avatar: ImageBitmap?, loading: Boolean) {
    when {
        avatar != null -> Image(
            bitmap = avatar,
            contentDescription = "头像",
            modifier = Modifier.size(72.dp).clip(CircleShape),
            contentScale = ContentScale.Crop,
        )
        loading -> Box(
            Modifier.size(72.dp).semantics { contentDescription = "头像加载中" },
            contentAlignment = Alignment.Center,
        ) {
            InfiniteProgressIndicator(color = Cinnabar)
        }
        else -> Box(
            Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MiuixTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Person, contentDescription = "默认头像", tint = Muted, modifier = Modifier.size(36.dp))
        }
    }
}

@Composable
internal fun SwitchAccountScreen(
    accounts: List<AccountChoice>,
    signedIn: Boolean,
    onSwitch: (String) -> Unit,
    onAdd: () -> Unit,
    onSignOut: () -> Unit,
    onDelete: (String) -> Unit = {},
    onClose: () -> Unit,
) {
    var pendingId by remember { mutableStateOf<String?>(null) }
    val pending = accounts.firstOrNull { it.id == pendingId }
    InkPage(title = "切换账号", onBack = onClose) {
        if (accounts.isEmpty()) {
            inkNote("还没有已保存的账号")
        } else {
            inkSection(title = "已保存的账号") {
                accounts.forEach { account ->
                    BasicComponent(
                        title = account.label,
                        summary = account.detail.ifBlank { null },
                        onClick = { onSwitch(account.id) },
                        endActions = {
                            if (account.current) {
                                Icon(Icons.Outlined.Check, contentDescription = "当前账号", tint = Cinnabar)
                            }
                            AppIconButton("删除${account.label}", onClick = { pendingId = account.id }, tint = Muted) {
                                Icon(Icons.Outlined.Delete, contentDescription = "删除${account.label}")
                            }
                        },
                    )
                }
            }
        }
        inkSection(title = null) {
            ArrowPreference(title = "添加账号", onClick = onAdd)
        }
        if (signedIn) {
            inkNote("退出当前账号后，这个账号的令牌和草稿仍留在手机上，可以再切换回来。其他账号也不会被清除。")
            inkSection(title = null) {
                BasicComponent(
                    title = "退出登录",
                    onClick = onSignOut,
                    startAction = {
                        Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, tint = Cinnabar, modifier = Modifier.padding(end = 12.dp))
                    },
                )
            }
        }
    }
    if (pending != null) {
        InkSheet(
            onDismiss = { pendingId = null },
            title = "删除账号",
            primary = "删除",
            onPrimary = {
                val id = pending.id
                pendingId = null
                onDelete(id)
            },
        ) { Text("「${pending.label}」的令牌和草稿会从这台手机上移除。其他账号不受影响。") }
    }
}

/** 测试和单独预览用：自己建一份列表缓存。 */
@Composable
internal fun PostListScreen(
    blog: BlogService,
    drafts: DraftStore,
    onOpen: (String) -> Unit,
    onSearch: () -> Unit,
    onNew: () -> Unit,
    onOpenDraft: (StoredDraft) -> Unit,
    onCatalog: (List<String>, List<String>) -> Unit = { _, _ -> },
    grouping: PostGrouping = PostGrouping.Month,
    bottomBar: @Composable () -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val catalog = remember(blog, drafts) { PostCatalog(blog, drafts, scope) }
    var filter by remember { mutableStateOf(PostFilter()) }
    var shownGrouping by remember(grouping) { mutableStateOf(grouping) }
    LaunchedEffect(catalog.posts) {
        onCatalog(catalog.posts.flatMap { it.tags }.distinct(), catalog.posts.flatMap { it.categories }.distinct())
    }
    PostListScreen(
        catalog = catalog,
        blog = blog,
        filter = filter,
        onFilter = { filter = it },
        grouping = shownGrouping,
        onGrouping = { shownGrouping = it },
        onOpen = onOpen,
        onSearch = onSearch,
        onNew = onNew,
        onOpenDraft = onOpenDraft,
        bottomBar = bottomBar,
    )
}

/** 主页：草稿和文章。右上角菜单选排列方式，二级菜单按分类、标签筛选。 */
@Composable
internal fun PostListScreen(
    catalog: PostCatalog,
    blog: BlogService,
    filter: PostFilter,
    onFilter: (PostFilter) -> Unit,
    grouping: PostGrouping,
    onGrouping: (PostGrouping) -> Unit,
    onOpen: (String) -> Unit,
    onSearch: () -> Unit,
    onNew: () -> Unit,
    onOpenDraft: (StoredDraft) -> Unit,
    cloudDrafts: List<dev.mobwriter.app.data.PrivateSummary> = emptyList(),
    onOpenCloudDraft: (String) -> Unit = {},
    onImportWeb: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit,
) {
    LaunchedEffect(catalog) { catalog.open() }
    val scope = rememberCoroutineScope()
    val year = remember { LocalDate.now().year }
    val split = remember(catalog.posts) { PublishSchedule.split(catalog.posts) }
    val scheduled = remember(split, filter) { split.scheduled.filter(filter::matches) }
    val shown = remember(split, filter) { split.published.filter(filter::matches) }
    val groups = remember(shown, grouping) { PostListing.group(shown, grouping) }
    val categories = remember(catalog.posts) { catalog.posts.flatMap { it.categories }.filter(String::isNotBlank).distinct().sorted() }
    val tags = remember(catalog.posts) { catalog.posts.flatMap { it.tags }.filter(String::isNotBlank).distinct().sorted() }
    val currentFilter by rememberUpdatedState(filter)
    var menu by remember { mutableStateOf(false) }
    var scheduleTarget by remember { mutableStateOf<HomeSchedule?>(null) }
    var scheduleError by remember { mutableStateOf<String?>(null) }
    var scheduleWorking by remember { mutableStateOf(false) }
    fun commitSchedule(block: suspend () -> Unit) {
        if (scheduleWorking) return
        scope.launch {
            scheduleWorking = true
            try {
                block()
                catalog.refresh(byUser = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                scheduleError = failure.message ?: "没有完成"
            } finally {
                scheduleWorking = false
            }
        }
    }
    InkPage(
        title = "墨哺",
        bottomBar = bottomBar,
        refreshing = catalog.pulling,
        onRefresh = { catalog.refresh() },
        actions = {
            AppIconButton("搜索", onClick = onSearch) {
                Icon(Icons.Outlined.Search, contentDescription = "搜索")
            }
            AppIconMenu(
                expanded = menu,
                onExpandedChange = { menu = it },
                label = "排列与筛选",
                icon = {
                    Icon(
                        Icons.AutoMirrored.Outlined.Sort,
                        contentDescription = "排列与筛选",
                        tint = if (filter.active) Cinnabar else Ink,
                    )
                },
            ) {
                PostGrouping.entries.forEach { option ->
                    AppDropdownOption(option.label, selected = grouping == option) {
                        menu = false
                        onGrouping(option)
                    }
                }
                if (categories.isNotEmpty()) {
                    AppDropdownSubMenu(title = "分类", summary = filter.category ?: "全部") {
                        AppDropdownOption("全部", selected = filter.category == null) {
                            menu = false
                            onFilter(filter.copy(category = null))
                        }
                        categories.forEach { name ->
                            AppDropdownOption(name, selected = filter.category == name) {
                                menu = false
                                onFilter(filter.copy(category = name))
                            }
                        }
                    }
                }
                if (tags.isNotEmpty()) {
                    AppDropdownSubMenu(title = "标签") {
                        AppDropdownOption("全部", selected = currentFilter.tags.isEmpty()) {
                            onFilter(currentFilter.copy(tags = emptySet()))
                        }
                        tags.forEach { name ->
                            AppDropdownOption(name, selected = name in currentFilter.tags) {
                                onFilter(currentFilter.toggleTag(name))
                            }
                        }
                    }
                }
                onImportWeb?.let { importWeb ->
                    AppDropdownMenuItem(
                        text = { Text("从博客网址导入") },
                        onClick = {
                            menu = false
                            importWeb()
                        },
                    )
                }
            }
            AppIconButton("写文章", onClick = onNew) {
                Icon(Icons.Outlined.Edit, contentDescription = "写文章")
            }
        },
    ) {
        catalog.error?.let { inkNote(it) }
        if (filter.active) {
            item(key = "active-filters") { ActivePostFilters(filter, onFilter) }
        }
        val cloudOnlyDrafts = cloudDrafts.filter { it.kind != "manuscript" }
        val importedArticles = cloudDrafts.filter { it.kind == "manuscript" }
        if ((catalog.local.isNotEmpty() || cloudOnlyDrafts.isNotEmpty()) && !filter.active) {
            inkSection(title = "草稿", key = "drafts") {
                catalog.local.forEach { draft ->
                    val status = when {
                        draft.document.path?.let { HexoPaths.isDraftPath(it, blog.settings.postsPath) } == true -> "草稿 · 未发布"
                        draft.document.path != null -> "已发布文章的修改 · 未发布"
                        else -> "新建草稿 · 未发布"
                    }
                    PostItem(
                        title = draft.document.title.ifBlank { "未命名" },
                        meta = listOf(status),
                        tags = draft.document.tags,
                        draft = true,
                    ) { onOpenDraft(draft) }
                }
                cloudOnlyDrafts.forEach { draft ->
                    PostItem(
                        title = cloudEntryTitle(draft),
                        meta = listOf(if (draft.dirty) "云端草稿 · 等待同步" else "云端草稿"),
                        tags = emptyList(),
                        draft = true,
                    ) { onOpenCloudDraft(draft.id) }
                }
            }
        }
        if (scheduled.isNotEmpty()) {
            inkSection(title = "已排期", key = "scheduled") {
                scheduled.forEach { post ->
                    PostItem(
                        title = post.title,
                        meta = listOf("将于 ${PublishSchedule.display(post.date)} 上线"),
                        tags = post.tags,
                        draft = true,
                        onTag = { onFilter(filter.toggleTag(it)) },
                    ) { onOpen(post.path) }
                    if (blog.settings.outputDirectory == null) {
                        ScheduleActions(
                            title = post.title,
                            onReschedule = { scheduleTarget = HomeSchedule.Pick(post) },
                            onCancel = { scheduleTarget = HomeSchedule.Cancel(post) },
                            onPublishNow = { scheduleTarget = HomeSchedule.PublishNow(post) },
                        )
                    }
                }
            }
        }
        if (importedArticles.isNotEmpty() && !filter.active) {
            inkSection(title = "已导入", key = "imported") {
                importedArticles.forEach { entry ->
                    PostItem(
                        title = cloudEntryTitle(entry),
                        meta = listOf(if (entry.dirty) "当前内容 · 等待同步" else "当前内容"),
                        tags = emptyList(),
                    ) { onOpenCloudDraft(entry.id) }
                }
            }
        }
        groups.forEach { group ->
            inkSection(title = group.title.ifBlank { "文章" }, key = "g:" + group.title) {
                group.posts.forEach { post ->
                    if (post.broken) {
                        PostItem(
                            title = post.title.ifBlank { "无法读取的文章" },
                            meta = listOf("无法解析"),
                            excerpt = "这篇文章读不出来，日期和摘要可能是空的。",
                            warning = true,
                        ) { onOpen(post.path) }
                    } else {
                        val series = post.series?.takeIf { it.isNotBlank() && grouping != PostGrouping.Series }
                        val index = post.seriesIndex?.let { "第 $it 篇" }
                        PostItem(
                            title = post.title,
                            meta = listOfNotNull(
                                PostListing.dateLabel(post.date, year).ifBlank { null },
                                series,
                                index.takeIf { grouping == PostGrouping.Series },
                            ),
                            tags = post.tags,
                            excerpt = post.plain,
                            onTag = { onFilter(filter.toggleTag(it)) },
                        ) { onOpen(post.path) }
                    }
                }
            }
        }
        when {
            catalog.ready && !catalog.connected -> inkNote("还没有连接博客。到「我的」连接 GitHub 博客，或从右上角菜单导入博客网址。")
            catalog.ready && filter.active && shown.isEmpty() && scheduled.isEmpty() -> inkNote("没有符合筛选的文章。")
            catalog.ready && catalog.posts.isEmpty() && catalog.local.isEmpty() && cloudDrafts.isEmpty() && catalog.error == null -> inkNote("还没有文章")
            !catalog.ready -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    InfiniteProgressIndicator(color = Cinnabar)
                }
            }
        }
    }
    HomeScheduleSheets(
        target = scheduleTarget,
        onDismiss = { scheduleTarget = null },
        onPick = { post, day, clock ->
            val parsed = PublishSchedule.fromFields(day, clock) ?: run {
                scheduleError = "要选一个将来的北京时间。"
                return@HomeScheduleSheets
            }
            val formatted = PublishSchedule.format(parsed, blog.settings.engine)
            if (!PublishSchedule.isFuture(formatted)) {
                scheduleError = "要选一个将来的北京时间。"
                return@HomeScheduleSheets
            }
            scheduleTarget = null
            scope.launch {
                scheduleWorking = true
                try {
                    val body = withContext(Dispatchers.IO) { blog.scheduleConfirmation(PublishSchedule.display(parsed)) }
                    scheduleTarget = HomeSchedule.Confirm(post, formatted, body)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    scheduleError = failure.message ?: "没有排上"
                } finally {
                    scheduleWorking = false
                }
            }
        },
        onConfirm = { pending ->
            scheduleTarget = null
            commitSchedule {
                val original = withContext(Dispatchers.IO) { blog.load(pending.post.path) }
                withContext(Dispatchers.IO) { blog.reschedule(original, pending.frontMatterDate) }
            }
        },
        onPublishNow = { post ->
            scheduleTarget = null
            commitSchedule {
                val original = withContext(Dispatchers.IO) { blog.load(post.path) }
                withContext(Dispatchers.IO) { blog.publishNow(original) }
            }
        },
        onCancel = { post ->
            scheduleTarget = null
            commitSchedule {
                val original = withContext(Dispatchers.IO) { blog.load(post.path) }
                val report = withContext(Dispatchers.IO) { blog.cancelSchedule(original) }
                catalog.keepDraft(original.copy(path = report.path, sha = report.sha))
            }
        },
    )
    scheduleError?.let { message ->
        InkSheet(
            onDismiss = { scheduleError = null },
            title = "没有完成",
            primary = "好",
            onPrimary = { scheduleError = null },
        ) { Text(message) }
    }
}

private sealed interface HomeSchedule {
    data class Pick(val post: PostSummary) : HomeSchedule
    data class Confirm(val post: PostSummary, val frontMatterDate: String, val body: String) : HomeSchedule
    data class PublishNow(val post: PostSummary) : HomeSchedule
    data class Cancel(val post: PostSummary) : HomeSchedule
}

@Composable
private fun HomeScheduleSheets(
    target: HomeSchedule?,
    onDismiss: () -> Unit,
    onPick: (PostSummary, String, String) -> Unit,
    onConfirm: (HomeSchedule.Confirm) -> Unit,
    onPublishNow: (PostSummary) -> Unit,
    onCancel: (PostSummary) -> Unit,
) {
    when (target) {
        null -> Unit
        is HomeSchedule.Pick -> {
            val fields = PublishSchedule.fieldsOf(target.post.date) ?: PublishSchedule.suggestedFields()
            SchedulePickSheet(
                title = "改期",
                initialDate = fields.first,
                initialTime = fields.second,
                onDismiss = onDismiss,
                onNext = { day, clock -> onPick(target.post, day, clock) },
            )
        }
        is HomeSchedule.Confirm -> InkSheet(
            onDismiss = onDismiss,
            title = "确认改期？",
            primary = "确认排期",
            onPrimary = { onConfirm(target) },
        ) { Text(target.body) }
        is HomeSchedule.PublishNow -> InkSheet(
            onDismiss = onDismiss,
            title = "立即发布？",
            primary = "确认立即发布",
            onPrimary = { onPublishNow(target.post) },
        ) { Text(PublishSchedule.publishNowConfirmation()) }
        is HomeSchedule.Cancel -> InkSheet(
            onDismiss = onDismiss,
            title = "取消排期？",
            primary = "移回草稿",
            onPrimary = { onCancel(target.post) },
        ) { Text(PublishSchedule.cancelConfirmation()) }
    }
}

@Composable
private fun ScheduleActions(
    title: String,
    onReschedule: () -> Unit,
    onCancel: () -> Unit,
    onPublishNow: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScheduleAction("改期", "改期 $title", onReschedule)
        ScheduleAction("取消排期", "取消排期 $title", onCancel)
        ScheduleAction("立即发布", "立即发布 $title", onPublishNow)
    }
}

@Composable
private fun ScheduleAction(label: String, description: String, onClick: () -> Unit) {
    Text(
        label,
        color = Cinnabar,
        style = MiuixTheme.textStyles.footnote1,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClickLabel = description, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ActivePostFilters(filter: PostFilter, onFilter: (PostFilter) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        filter.category?.let { category ->
            SelectedFilterChip(category, "移除分类 $category") { onFilter(filter.copy(category = null)) }
        }
        filter.tags.forEach { tag ->
            SelectedFilterChip("#$tag", "移除标签 $tag") { onFilter(filter.toggleTag(tag)) }
        }
        if (filter.tags.isNotEmpty()) {
            Text(
                "清空标签",
                style = MiuixTheme.textStyles.footnote1,
                color = Cinnabar,
                modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onFilter(filter.copy(tags = emptySet())) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun SelectedFilterChip(text: String, removeLabel: String, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.clip(CircleShape).background(MiuixTheme.colorScheme.secondaryContainer)
            .clickable(onClickLabel = removeLabel, role = Role.Button, onClick = onRemove)
            .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Ink, style = MiuixTheme.textStyles.footnote1, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        Icon(Icons.Outlined.Close, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
    }
}

/** 去掉摘要里的 Markdown 记号：链接只留文字，反引号、强调、标题井号去掉。 */
private fun excerptOf(plain: String): String = plain
    .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "")
    .replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1")
    .replace(Regex("""[`*_~#>]+"""), "")
    .replace(Regex("""\s+"""), " ")
    .trim()
    .take(140)

/** 列表里的一篇：衬线标题，两行摘要，一行淡墨的日期，下面一排标签胶囊。草稿用主色标出。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PostItem(
    title: String,
    meta: List<String>,
    tags: List<String> = emptyList(),
    excerpt: String = "",
    draft: Boolean = false,
    warning: Boolean = false,
    onTag: ((String) -> Unit)? = null,
    onClick: () -> Unit,
) {
    BasicComponent(onClick = onClick) {
        Text(title, style = ArticleListTitle, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val summary = remember(excerpt) { excerptOf(excerpt) }
        if (summary.isNotEmpty()) {
            Text(
                summary,
                style = MiuixTheme.textStyles.body2,
                color = Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        val line = meta.filter { it.isNotBlank() }.joinToString("  ·  ")
        val shownTags = tags.filter { it.isNotBlank() }
        if (line.isNotEmpty() || shownTags.isNotEmpty()) {
            androidx.compose.foundation.layout.FlowRow(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (line.isNotEmpty()) {
                    Text(
                        line,
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (draft || warning) Cinnabar else MiuixTheme.colorScheme.onSurfaceVariantActions,
                        maxLines = 1,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                shownTags.take(4).forEach { tag -> TagChip(tag, onTag) }
                if (shownTags.size > 4) TagChip("+${shownTags.size - 4}", null)
            }
        }
    }
}

/** 文章上的标签可加入或移出当前筛选。 */
@Composable
private fun TagChip(text: String, onClick: ((String) -> Unit)?) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.secondaryContainer)
            .then(if (onClick != null) Modifier.clickable { onClick(text) } else Modifier)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text("#$text", style = MiuixTheme.textStyles.footnote2, color = Muted, maxLines = 1)
    }
}

@Composable
internal fun SetupScreen(
    initial: BlogSettings,
    onSave: (BlogSettings) -> Unit,
    onClose: (() -> Unit)?,
    title: String = "账户信息",
    onImportWeb: ((String) -> Unit)? = null,
    onGitHubRepos: (() -> Unit)? = null,
) {
    AccountSettingsForm(
        initial = initial,
        onSave = onSave,
        onClose = onClose,
        title = title,
        onImportWeb = onImportWeb,
        onGitHubRepos = onGitHubRepos,
    )
}

@Composable
private fun AccountSettingsForm(
    initial: BlogSettings,
    onSave: (BlogSettings) -> Unit,
    onClose: (() -> Unit)?,
    title: String,
    onImportWeb: ((String) -> Unit)? = null,
    onGitHubRepos: (() -> Unit)? = null,
) {
    var bindSite by remember { mutableStateOf(initial.siteUrl.isNotBlank() || initial.owner.isBlank()) }
    if (bindSite) {
        SiteBindingForm(initial, title, onClose, onSave, onManual = { bindSite = false }, onImportWeb = onImportWeb, onGitHubRepos = onGitHubRepos)
        return
    }
    val context = LocalContext.current
    var owner by remember { mutableStateOf(initial.owner) }
    var repo by remember { mutableStateOf(initial.repo) }
    var branch by remember { mutableStateOf(initial.branch) }
    var posts by remember { mutableStateOf(initial.postsPath) }
    var token by remember { mutableStateOf("") }
    var workflow by remember { mutableStateOf(initial.workflow) }
    var autoBuild by remember { mutableStateOf(initial.autoBuild) }
    var engine by remember { mutableStateOf(initial.engine) }
    var imageMode by remember { mutableStateOf(initial.imageMode) }
    var imageDirectory by remember { mutableStateOf(initial.imageDirectory) }
    var assetsDirectory by remember { mutableStateOf(initial.assetsDirectory) }
    var imageCompress by remember { mutableStateOf(initial.imageCompress) }
    var imageStore by remember { mutableStateOf(initial.imageHost.store) }
    var endpoint by remember { mutableStateOf(initial.imageHost.endpoint) }
    var region by remember { mutableStateOf(initial.imageHost.region) }
    var bucket by remember { mutableStateOf(initial.imageHost.bucket) }
    var objectPrefix by remember { mutableStateOf(initial.imageHost.objectPrefix) }
    var accessKey by remember { mutableStateOf("") }
    var secretKey by remember { mutableStateOf("") }
    var publicPrefix by remember { mutableStateOf(initial.imageHost.publicPrefix) }
    var imageOwner by remember { mutableStateOf(initial.imageHost.githubOwner) }
    var imageRepo by remember { mutableStateOf(initial.imageHost.githubRepo) }
    var imageBranch by remember { mutableStateOf(initial.imageHost.githubBranch) }
    var imageToken by remember { mutableStateOf("") }
    var publicTemplate by remember { mutableStateOf(initial.imageHost.publicTemplate) }
    var seriesIndexKey by remember { mutableStateOf(initial.seriesIndexKey) }
    var seriesFile by remember { mutableStateOf(initial.seriesFile) }
    val savedToken = initial.token
    val tokenToStore = token.trim().ifBlank { savedToken }
    val accessToStore = accessKey.trim().ifBlank { initial.imageHost.accessKey }
    val secretToStore = secretKey.trim().ifBlank { initial.imageHost.secretKey }
    val imageTokenToStore = imageToken.trim().ifBlank { initial.imageHost.githubToken }
    val canSave = tokenToStore.isNotBlank() && owner.isNotBlank() && repo.isNotBlank()
    InkPage(
        title = title,
        onBack = onClose,
        actions = {
            AppIconButton(
                label = "保存",
                enabled = canSave,
                tint = Cinnabar,
                onClick = {
                    onSave(
                        BlogSettings(
                            owner = owner,
                            repo = repo,
                            branch = branch,
                            postsPath = posts,
                            engine = engine,
                            imageMode = imageMode,
                            imageDirectory = imageDirectory,
                            assetsDirectory = assetsDirectory,
                            imageCompress = imageCompress,
                            imageHost = ImageHostSettings(
                                store = imageStore,
                                endpoint = endpoint.trim(),
                                region = region.trim(),
                                bucket = bucket.trim(),
                                objectPrefix = objectPrefix.trim(),
                                accessKey = if (imageStore == ImageStore.S3) accessToStore else "",
                                secretKey = if (imageStore == ImageStore.S3) secretToStore else "",
                                publicPrefix = publicPrefix.trim(),
                                githubOwner = imageOwner.trim(),
                                githubRepo = imageRepo.trim(),
                                githubBranch = imageBranch.trim().ifBlank { "main" },
                                githubToken = if (imageStore == ImageStore.GitHub) imageTokenToStore else "",
                                publicTemplate = publicTemplate.trim(),
                            ),
                            seriesIndexKey = seriesIndexKey,
                            seriesFile = seriesFile,
                            autoBuild = autoBuild,
                            workflow = workflow,
                            token = tokenToStore,
                            authProvider = if (token.isBlank() && initial.authProvider == "github") "github" else "",
                        ),
                    )
                },
            ) {
                Icon(Icons.Outlined.Check, contentDescription = "保存")
            }
        },
    ) {
        item { Column {
        ArrowPreference(title = "用博客网址绑定", onClick = { bindSite = true })
        Text(
            "令牌只保存在这台手机上。",
            color = Muted,
            style = MiuixTheme.textStyles.footnote1,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
        )
        InkGroup("仓库") {
            run {
                InkField(
                    value = token,
                    onValueChange = { token = it },
                    label = "GitHub 令牌",
                    supporting = when {
                        initial.authProvider == "github" -> "已通过 GitHub 账号授权，留空即可"
                        savedToken.isNotBlank() -> "已保存，留空则保持不变"
                        else -> ""
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    trailing = {
                        AppIconButton("在 GitHub 创建令牌", onClick = {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/tokens/new")))
                        }) {
                            Icon(painterResource(R.drawable.ic_github), contentDescription = "在 GitHub 创建令牌")
                        }
                    },
                )
                InkField(owner, { owner = it }, "仓库所有者")
                InkField(repo, { repo = it }, "仓库名")
                InkField(branch, { branch = it }, "分支")
                InkField(posts, { posts = it }, "文章目录")
            }
        }
        InkGroup("站点") {
            run {
                InkSegment(
                    options = listOf("Hexo", "Astro"),
                    selected = if (engine == SiteEngine.Astro) 1 else 0,
                    onSelect = { index ->
                        if (index == 0) {
                            engine = SiteEngine.Hexo
                            if (imageMode == ImageMode.Assets) imageMode = ImageMode.PostFolder
                        } else {
                            engine = SiteEngine.Astro
                            imageMode = ImageMode.Assets
                        }
                    },
                )
                if (engine == SiteEngine.Hexo) {
                    Text("图片放在哪", color = Muted, style = MiuixTheme.textStyles.footnote1)
                    InkSegment(
                        options = listOf("跟文章放在一起", "站点图片目录"),
                        selected = if (imageMode == ImageMode.SourceImages) 1 else 0,
                        onSelect = { imageMode = if (it == 1) ImageMode.SourceImages else ImageMode.PostFolder },
                    )
                    if (imageMode == ImageMode.SourceImages) {
                        InkField(
                            imageDirectory,
                            { imageDirectory = it },
                            "图片目录",
                            supporting = "须在 source/ 下，正文写成 /" + HexoPaths.normalizeImageDirectory(imageDirectory).removePrefix("source/") + "/文件名",
                        )
                    }
                    InkField(
                        seriesIndexKey,
                        { seriesIndexKey = it },
                        "系列序号字段，可不填",
                        supporting = "主题用来排序的字段，如 series_index。留空则不自动编号",
                    )
                } else {
                    InkField(
                        assetsDirectory,
                        { assetsDirectory = it },
                        "图片目录",
                        supporting = "正文写成从文章到 " + HexoPaths.normalizeAssetsDirectory(assetsDirectory) + " 的相对路径",
                    )
                    InkField(
                        seriesFile,
                        { seriesFile = it },
                        "专栏名单",
                        supporting = "默认 " + SiteDefaults.SERIES_FILE + "。文章里的专栏名必须是其中的顶层键，序号留空则自动接在最后",
                    )
                }
                Text("插图压缩", color = Muted, style = MiuixTheme.textStyles.footnote1)
                InkSegment(
                    options = ImageCompressTier.entries.map { it.label() },
                    selected = imageCompress.ordinal,
                    onSelect = { imageCompress = ImageCompressTier.entries[it] },
                )
                Text(
                    "${imageCompress.detail()}。定位和设备信息会去掉，旋转会保留。",
                    color = Muted,
                    style = MiuixTheme.textStyles.footnote1,
                )
                Text("图片存放", color = Muted, style = MiuixTheme.textStyles.footnote1)
                InkSegment(
                    options = listOf("博客仓库", "S3 兼容", "图片仓库"),
                    selected = when (imageStore) {
                        ImageStore.S3 -> 1
                        ImageStore.GitHub -> 2
                        ImageStore.Repository -> 0
                    },
                    onSelect = { index ->
                        imageStore = when (index) {
                            1 -> ImageStore.S3
                            2 -> ImageStore.GitHub
                            else -> ImageStore.Repository
                        }
                    },
                )
                Text(
                    when (imageStore) {
                        ImageStore.Repository -> "新图片仍按上面的位置放进文章仓库。已经发布的相对路径保持原样。"
                        ImageStore.S3 -> "发布时先上传到你填写的存储，正文只写公开 HTTPS 地址，图片不再提交进博客仓库。密钥只留在这台手机上。"
                        ImageStore.GitHub -> "发布时把图片写到另一个仓库。图片仓库令牌留空则用当前登录的 GitHub 令牌。正文只写你填写的公开地址，图片不再提交进博客仓库。"
                    },
                    color = Muted,
                    style = MiuixTheme.textStyles.footnote1,
                )
                if (imageStore == ImageStore.S3) {
                    InkField(
                        endpoint,
                        { endpoint = it },
                        "接口地址",
                        supporting = "HTTPS 根地址，不要包含存储桶，也不要带查询参数。上传路径是根地址/存储桶/对象键。",
                    )
                    InkField(region, { region = it }, "区域", supporting = "签名用的区域名，按存储服务的要求原样填写。")
                    InkField(bucket, { bucket = it }, "存储桶")
                    InkField(objectPrefix, { objectPrefix = it }, "对象前缀", supporting = "可留空。对象键是「前缀/文件名」。")
                    InkField(
                        accessKey,
                        { accessKey = it },
                        "Access Key",
                        supporting = if (initial.imageHost.accessKey.isBlank()) "" else "已保存，留空则保持不变",
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    InkField(
                        secretKey,
                        { secretKey = it },
                        "Secret",
                        supporting = if (initial.imageHost.secretKey.isBlank()) "" else "已保存，留空则保持不变",
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    InkField(
                        publicPrefix,
                        { publicPrefix = it },
                        "公开访问前缀",
                        supporting = "HTTPS。对象键会接在这个前缀后面。",
                    )
                }
                if (imageStore == ImageStore.GitHub) {
                    InkField(imageOwner, { imageOwner = it }, "图片仓库所有者")
                    InkField(imageRepo, { imageRepo = it }, "图片仓库名")
                    InkField(imageBranch, { imageBranch = it }, "图片仓库分支")
                    InkField(objectPrefix, { objectPrefix = it }, "图片仓库目录", supporting = "可留空。对应公开地址模板里的 {path}。")
                    InkField(
                        imageToken,
                        { imageToken = it },
                        "图片仓库令牌",
                        supporting = if (initial.imageHost.githubToken.isBlank()) {
                            "留空则用当前登录的 GitHub 令牌"
                        } else {
                            "已保存，留空则保持不变"
                        },
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    InkField(
                        publicTemplate,
                        { publicTemplate = it },
                        "公开地址模板",
                        supporting = "须是 HTTPS。可用 {path}、{file}、{owner}、{repo}、{branch}。没有这些占位符时，对象键会接在末尾。公开镜像可能有延迟。",
                    )
                }
            }
        }
        InkGroup("发布", padded = false) {
            SwitchPreference(
                title = "发布后触发自动构建",
                checked = autoBuild,
                onCheckedChange = { autoBuild = it },
            )
            FormColumn {
                InkField(workflow, { workflow = it }, "工作流文件名")
            }
        }
        } }
    }
}

private fun insertCompressedImage(
    context: Context,
    editor: EditorViewModel,
    uri: Uri,
    tier: ImageCompressTier,
) {
    when (val result = ImageIntake.read(context, uri)) {
        is ImageIntake.ReadResult.Ready -> when (val saved = ImageIntake.save(context, result.bytes, tier)) {
            is ImageIntake.SaveResult.Saved -> {
                editor.insertImage(saved.image.path)
                Toast.makeText(context, saved.image.summary(), Toast.LENGTH_LONG).show()
            }
            is ImageIntake.SaveResult.Rejected -> editor.notice = Notice("图片无法插入", saved.message)
        }
        is ImageIntake.ReadResult.Rejected -> editor.notice = Notice("图片无法插入", result.message)
    }
}

/** 卡片里的一叠输入框。 */
@Composable
private fun FormColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}
