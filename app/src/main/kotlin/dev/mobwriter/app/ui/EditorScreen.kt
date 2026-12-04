package dev.mobwriter.app.ui

import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TooltipBox
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import dev.mobwriter.app.core.model.PostListing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Superscript
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.SiteEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    blog: BlogService,
    suggestedTags: List<String>,
    suggestedCategories: List<String>,
    onBack: () -> Unit,
    onPickImage: () -> Unit,
    onPublished: () -> Unit = {},
    onPrivateCopy: ((String, String) -> Unit)? = null,
) {
    val articleStep = LocalAppearance.current.article
    val body = articleBodyStyle(articleStep, LocalAppearance.current.articleFont).copy(color = Ink)
    val titleStyle = articleTitleStyle(articleStep, LocalAppearance.current.articleFont).copy(color = Ink)
    var metaOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    // 阅读键切回去时回到进阅读前的写法
    var lastWriting by remember { mutableStateOf(WriteMode.Wysiwyg) }
    if (viewModel.mode != WriteMode.Reading) lastWriting = viewModel.mode
    var visitUrl by remember { mutableStateOf<String?>(null) }
    var linkOpen by remember { mutableStateOf(false) }
    var tableOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val images = remember(context, blog, viewModel, viewModel.sha) { EditorImageCache(context.cacheDir, blog) }
    LaunchedEffect(images) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { images.close() }
        }
    }
    var linkLabel by remember { mutableStateOf("") }
    var linkUrl by remember { mutableStateOf("https://") }
    val focusRequesters = remember { mutableMapOf<Long, FocusRequester>() }
    val formulas = rememberFormulaBoard()
    val mermaid = rememberMermaidRenderer()
    var openedImage by remember { mutableStateOf<EditorImageSelection?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    var pickingSchedule by remember { mutableStateOf(false) }
    val leaveScope = rememberCoroutineScope()
    fun leave() {
        if (viewModel.hasChanges()) confirmLeave = true else onBack()
    }
    BackHandler {
        if (confirmLeave) confirmLeave = false else leave()
    }
    LaunchedEffect(viewModel.focusToken) {
        val id = viewModel.activeId ?: return@LaunchedEffect
        kotlinx.coroutines.delay(40)
        runCatching { focusRequesters[id]?.requestFocus() }
    }
    Box(Modifier.fillMaxSize()) {
    if (viewModel.loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { InfiniteProgressIndicator(color = Cinnabar) }
        return
    }
    viewModel.error?.let { message ->
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIconButton("返回", onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                }
                Text(message, style = MiuixTheme.textStyles.title4, modifier = Modifier.weight(1f))
            }
        }
        return
    }
    val listState = rememberLazyListState()
    val barOutline = rememberBarOutline(listState)
    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
        topBar = {
            val showTitle by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
            SmallTopAppBar(
                    title = if (showTitle || viewModel.mode == WriteMode.Reading) viewModel.title.ifBlank { "无题" } else "",
                    navigationIcon = {
                        ProvideBarOutline(barOutline) {
                            AppIconButton("返回", onClick = { leave() }) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = { ProvideBarOutline(barOutline) { Row {
                        val reading = viewModel.mode == WriteMode.Reading
                        AppIconButton(
                            if (reading) "继续写" else "阅读",
                            onClick = { viewModel.switchMode(if (reading) lastWriting else WriteMode.Reading) },
                        ) {
                            Icon(if (reading) Icons.Outlined.Edit else Icons.Outlined.MenuBook, contentDescription = if (reading) "继续写" else "阅读")
                        }
                        AppIconMenu(
                            expanded = moreOpen,
                            onExpandedChange = { moreOpen = it },
                            label = "更多",
                            icon = { Icon(Icons.Outlined.MoreVert, contentDescription = "更多") },
                        ) {
                            AppDropdownSubMenu(title = "写法", summary = modeLabel(viewModel.mode)) {
                                WriteMode.entries.forEach { mode ->
                                    AppDropdownOption(modeLabel(mode), selected = viewModel.mode == mode) {
                                        moreOpen = false
                                        viewModel.switchMode(mode)
                                    }
                                }
                            }
                            AppDropdownMenuItem(
                                text = { Text("文章信息") },
                                leadingIcon = { Icon(Icons.Outlined.LocalOffer, contentDescription = null, tint = Muted) },
                                onClick = { moreOpen = false; metaOpen = true },
                            )
                            AppDropdownMenuItem(
                                text = { Text(if (viewModel.isPrivateManuscript && !viewModel.savesAsDraft) "保存" else "存草稿") },
                                leadingIcon = { Icon(Icons.Outlined.Save, contentDescription = null, tint = Muted) },
                                onClick = { moreOpen = false; viewModel.saveDraftCopy() },
                            )
                            if (viewModel.blogWritesMarkdown) {
                                AppDropdownMenuItem(
                                    text = { Text(if (viewModel.scheduledPost) "改期" else "定时发布") },
                                    onClick = { moreOpen = false; pickingSchedule = true },
                                )
                                if (PublishSchedule.isFuture(viewModel.date)) {
                                    AppDropdownMenuItem(
                                        text = { Text("立即发布") },
                                        onClick = { moreOpen = false; viewModel.openPublishNow() },
                                    )
                                }
                                if (viewModel.scheduledPost) {
                                    AppDropdownMenuItem(
                                        text = { Text("取消排期") },
                                        onClick = { moreOpen = false; viewModel.openCancelSchedule() },
                                    )
                                }
                            }
                            if (viewModel.engine == SiteEngine.Astro && viewModel.blogWritesMarkdown) {
                                AppDropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("保存为 MDX")
                                            Text("新建默认仍是 .md", color = Muted, style = MiuixTheme.textStyles.footnote1)
                                        }
                                    },
                                    onClick = { moreOpen = false; viewModel.publish(asDraft = false, asMdx = true) },
                                )
                            }
                            if (!viewModel.isPrivateManuscript) {
                                onPrivateCopy?.let { save ->
                                    AppDropdownMenuItem(
                                        text = { Text("另存为文稿") },
                                        onClick = {
                                            moreOpen = false
                                            save(viewModel.title, viewModel.manuscriptMarkdown())
                                        },
                                    )
                                }
                            }
                            if (viewModel.fromLocal && viewModel.path != null) {
                                AppDropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("改回线上版本")
                                            Text("丢掉手机上未发布的修改", color = Muted, style = MiuixTheme.textStyles.footnote1)
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Outlined.Restore, contentDescription = null, tint = Muted) },
                                    onClick = { moreOpen = false; confirmRestore = true },
                                )
                            }
                        }
                        if (viewModel.isPrivateManuscript && !viewModel.canPublishBlog) {
                            val saveLabel = if (viewModel.savesAsDraft) "保存草稿" else "保存"
                            AppIconButton(saveLabel, onClick = { viewModel.saveAndSyncPrivate() }, tint = Cinnabar) {
                                Icon(Icons.Outlined.Save, contentDescription = saveLabel)
                            }
                        } else {
                            AppIconButton("发布", onClick = { viewModel.publish(asDraft = false) }, tint = Cinnabar) {
                                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "发布")
                            }
                        }
                    } } },
                )
        },
        bottomBar = {
            if (viewModel.mode != WriteMode.Reading) {
                FormatBar(
                    modifier = Modifier,
                    inlineEnabled = viewModel.canFormatInline(),
                    onBold = { viewModel.toggle("**") },
                    onItalic = { viewModel.toggle("*") },
                    onStrike = { viewModel.toggle("~~") },
                    onCode = { viewModel.toggle("`") },
                    onLink = { linkOpen = true },
                    onInlineMath = { viewModel.toggle("$") },
                    onHeading = viewModel::applyHeading,
                    onQuote = { viewModel.convert("q") },
                    onList = { viewModel.convert("ul") },
                    onOrdered = { viewModel.convert("ol") },
                    onCodeBlock = { viewModel.insertCode() },
                    onMathBlock = { viewModel.insertMath() },
                    onRule = { viewModel.insertRule() },
                    onTable = { tableOpen = true },
                    onImage = onPickImage,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
        ) {
            if (viewModel.mode != WriteMode.Reading) {
                item {
                    BasicTextField(
                        value = viewModel.title,
                        onValueChange = { viewModel.title = it; viewModel.scheduleTitleSave() },
                        textStyle = titleStyle,
                        cursorBrush = SolidColor(Cinnabar),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            if (viewModel.title.isEmpty()) Text("标题", style = titleStyle, color = Muted)
                            inner()
                        },
                    )
                }
                item {
                    MetaSummary(viewModel) { metaOpen = true }
                }
            }
            item { Spacer(Modifier.height(28.dp)) }
            when (viewModel.mode) {
                WriteMode.Source -> item { SourceEditor(viewModel, body) }
                WriteMode.Reading -> {
                    item {
                        SelectionContainer {
                            Text(viewModel.title.ifBlank { "无题" }, style = titleStyle)
                        }
                    }
                    items(viewModel.blocks, key = { "read-${it.id}" }) { item ->
                        ReadOnlyBlock(
                            item.block, body, formulas, mermaid, images, viewModel.path,
                            onLink = { visitUrl = it },
                            onOpenImage = { openedImage = it },
                        )
                        Spacer(Modifier.height(20.dp))
                    }
                }
                else -> items(viewModel.blocks, key = { it.id }) { item ->
                    val requester = remember(item.id) { focusRequesters.getOrPut(item.id) { FocusRequester() } }
                    val dim = viewModel.mode == WriteMode.Typewriter &&
                        viewModel.activeId != null &&
                        viewModel.activeId != item.id
                    val dimAlpha by animateFloatAsState(
                        targetValue = if (dim) 0.62f else 1f,
                        animationSpec = tween(durationMillis = 320),
                        label = "typewriter",
                    )
                    Box(Modifier.graphicsLayer { alpha = dimAlpha }.padding(bottom = 20.dp)) {
                        BlockCard(
                            item = item,
                            viewModel = viewModel,
                            images = images,
                            body = body,
                            requester = requester,
                            showChrome = viewModel.mode == WriteMode.Typewriter && viewModel.activeId == item.id,
                                onLink = { visitUrl = it },
                                onOpenImage = { openedImage = it },
                                formulas = formulas,
                                mermaid = mermaid,
                        )
                    }
                }
            }
        }
    }
    MetaSheet(
        show = metaOpen,
        viewModel = viewModel,
        suggestedTags = suggestedTags,
        suggestedCategories = suggestedCategories,
        onDismiss = { metaOpen = false },
    )
    if (confirmRestore) {
        InkSheet(
            onDismiss = { confirmRestore = false },
            title = "改回线上版本？",
            primary = "改回",
            onPrimary = {
                confirmRestore = false
                viewModel.reloadRemote()
            },
        ) { Text("手机上还没发布的修改会被丢掉，换成仓库里现在的版本。") }
    }
    if (tableOpen) {
        TableInsertSheet(
            onDismiss = { tableOpen = false },
            onInsert = { rows, columns ->
                viewModel.insertTable(rows, columns)
                tableOpen = false
            },
        )
    }
    if (linkOpen) {
        InkSheet(
            onDismiss = { linkOpen = false },
            title = "插入链接",
            primary = "插入",
            onPrimary = {
                viewModel.insertLink(linkLabel, linkUrl)
                linkOpen = false
            },
        ) {
            InkField(linkLabel, { linkLabel = it }, "显示的文字")
            InkField(linkUrl, { linkUrl = it }, "地址", modifier = Modifier.padding(top = 8.dp))
        }
    }
    if (confirmLeave) {
        InkSheet(
            onDismiss = { confirmLeave = false },
            title = "保存更改？",
            primary = "保存",
            onPrimary = {
                confirmLeave = false
                leaveScope.launch {
                    viewModel.saveNow()
                    onBack()
                }
            },
            secondary = "不保存",
            onSecondary = {
                confirmLeave = false
                leaveScope.launch {
                    viewModel.discardSession()
                    onBack()
                }
            },
        ) { Text("返回前要不要留下这些修改？") }
    }
    if (pickingSchedule) {
        val fields = PublishSchedule.fieldsOf(viewModel.date) ?: PublishSchedule.suggestedFields()
        SchedulePickSheet(
            title = if (viewModel.scheduledPost) "改期" else "定时发布",
            initialDate = fields.first,
            initialTime = fields.second,
            onDismiss = { pickingSchedule = false },
            onNext = { day, clock ->
                pickingSchedule = false
                viewModel.prepareSchedule(day, clock)
            },
        )
    }
    when (val gate = viewModel.scheduleGate) {
        null -> Unit
        is ScheduleGate.Confirm -> InkSheet(
            onDismiss = { viewModel.scheduleGate = null },
            title = if (gate.reschedule) "确认改期？" else "确认定时发布？",
            primary = "确认排期",
            onPrimary = { viewModel.confirmSchedule() },
        ) { Text(gate.body) }
        ScheduleGate.PublishNow -> InkSheet(
            onDismiss = { viewModel.scheduleGate = null },
            title = "立即发布？",
            primary = "确认立即发布",
            onPrimary = { viewModel.confirmPublishNow() },
        ) { Text(PublishSchedule.publishNowConfirmation()) }
        ScheduleGate.Cancel -> InkSheet(
            onDismiss = { viewModel.scheduleGate = null },
            title = "取消排期？",
            primary = "移回草稿",
            onPrimary = { viewModel.confirmCancelSchedule() },
        ) { Text(PublishSchedule.cancelConfirmation()) }
    }
    if (visitUrl != null) {
        InkSheet(
            onDismiss = { visitUrl = null },
            title = "要打开这个链接吗？",
            primary = "访问",
            onPrimary = {
                val url = visitUrl
                visitUrl = null
                if (!url.isNullOrBlank()) context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            },
        ) { Text(visitUrl.orEmpty()) }
    }
    viewModel.notice?.let { notice ->
        InkSheet(
            onDismiss = { viewModel.notice = null },
            title = notice.title,
            primary = "好",
            onPrimary = {
                viewModel.notice = null
                if (notice.finished) {
                    onPublished()
                    onBack()
                }
            },
            dismiss = null,
        ) { Text(notice.body) }
    }
    if (viewModel.busy != null) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                InfiniteProgressIndicator(color = Color.White)
                Text(viewModel.busy.orEmpty(), color = Color.White, modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
    openedImage?.let { image ->
        EditorImageViewer(image, images, onDismiss = { openedImage = null })
    }
    }
}

/** 标题下的一行：日期和这篇的归类摘要。点一下打开文章信息。 */
@Composable
private fun MetaSummary(viewModel: EditorViewModel, onOpen: () -> Unit) {
    val date = when {
        viewModel.date.isBlank() -> "发布时写入现在的时间"
        PublishSchedule.isFuture(viewModel.date) -> "已排期 · ${PublishSchedule.display(viewModel.date)}"
        else -> viewModel.date.takeIf { it.isNotBlank() }?.let { PostListing.dateLabel(it, -1) } ?: "发布时写入现在的时间"
    }
    val parts = buildList {
        addAll(viewModel.authors)
        addAll(viewModel.categories)
        addAll(viewModel.tags.map { "#$it" })
        viewModel.series.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date, color = Muted, style = MiuixTheme.textStyles.footnote1)
                if (viewModel.fromLocal && viewModel.path != null) {
                    Text("  ·  有未发布的修改", color = Cinnabar, style = MiuixTheme.textStyles.footnote1)
                }
            }
            if (parts.isNotEmpty()) {
                Text(
                    parts.joinToString("  ·  "),
                    color = Muted,
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** 文章信息：作者、分类、标签、专栏和其他 Front-matter，全收在一张底部弹窗里。 */
@Composable
private fun MetaSheet(
    show: Boolean,
    viewModel: EditorViewModel,
    suggestedTags: List<String>,
    suggestedCategories: List<String>,
    onDismiss: () -> Unit,
) {
    val astro = viewModel.engine == SiteEngine.Astro
    InkBottomSheet(show = show, title = "文章信息", onDismiss = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            InkField(
                viewModel.date,
                viewModel::onDateChange,
                "日期",
                supporting = "留空则立即发布时写入现在的北京时间。定时发布请用菜单里的「定时发布」。",
            )
            PublishSchedule.parse(viewModel.date)?.let { parsed ->
                Text(PublishSchedule.display(parsed), color = Muted, style = MiuixTheme.textStyles.footnote1)
            }
            MetaChips(
                title = "作者",
                chosen = viewModel.authors,
                suggestions = emptyList(),
                placeholder = "添加作者",
                onAdd = viewModel::addAuthor,
                onRemove = viewModel::removeAuthor,
            )
            MetaChips(
                title = "分类",
                chosen = viewModel.categories,
                suggestions = suggestedCategories.filter { it !in viewModel.categories }.take(12),
                placeholder = "新分类",
                onAdd = viewModel::addCategory,
                onRemove = viewModel::removeCategory,
            )
            MetaChips(
                title = "标签",
                chosen = viewModel.tags,
                suggestions = suggestedTags.filter { it !in viewModel.tags }.take(16),
                placeholder = "新标签",
                onAdd = viewModel::addTag,
                onRemove = viewModel::removeTag,
            )
            InkField(
                viewModel.series,
                { viewModel.series = it },
                if (astro) "专栏，可不填" else "系列，可不填",
                supporting = if (astro) "名字要已经写在专栏名单里" else "",
            )
            if (astro) {
                InkField(
                    viewModel.seriesIndexText,
                    { viewModel.seriesIndexText = it },
                    "专栏序号，可不填",
                    supporting = "留空则发布时接在同专栏最后",
                )
            }
            if (viewModel.path == null) {
                InkField(
                    viewModel.slug,
                    { viewModel.slug = it },
                    "文件名，可不填",
                    supporting = "用来做链接。不填就按标题生成",
                )
            }
            InkField(
                viewModel.extrasText,
                { viewModel.extrasText = it },
                "其他字段",
                supporting = if (astro) "如 toc: true、description: 导语" else "主题或插件字段，原样写进 Front-matter",
                singleLine = false,
            )
            Column {
                if (astro) {
                    SwitchPreference(title = "置顶", checked = viewModel.pinned, onCheckedChange = { viewModel.pinned = it })
                } else {
                    SwitchPreference(title = "置顶", checked = viewModel.top, onCheckedChange = { viewModel.top = it })
                    SwitchPreference(title = "音乐播放器", checked = viewModel.aplayer, onCheckedChange = { viewModel.aplayer = it })
                }
            }
            val identity = when {
                astro -> "uuid  " + viewModel.uuid.ifBlank { "发布时生成" }
                !viewModel.abbrlink.isNullOrBlank() -> "固定链接  ${viewModel.abbrlink}"
                else -> ""
            }
            if (identity.isNotEmpty()) {
                Text(
                    identity,
                    color = Muted,
                    style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 一类可增删的词：已选的是主色胶囊，点一下去掉；建议的是淡色胶囊，点一下加上。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetaChips(
    title: String,
    chosen: List<String>,
    suggestions: List<String>,
    placeholder: String,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MiuixTheme.textStyles.headline2, color = Ink)
        if (chosen.isNotEmpty() || suggestions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                chosen.forEach { word -> MetaChip(word, chosen = true) { onRemove(word) } }
                suggestions.forEach { word -> MetaChip(word, chosen = false) { onAdd(word) } }
            }
        }
        InkField(
            draft,
            { draft = it },
            placeholder,
            trailing = {
                AppIconButton("添加$title", onClick = { onAdd(draft); draft = "" }, enabled = draft.isNotBlank()) {
                    Icon(Icons.Outlined.Add, contentDescription = "添加$title")
                }
            },
        )
    }
}

@Composable
private fun MetaChip(word: String, chosen: Boolean, onClick: () -> Unit) {
    val ink = if (chosen) Cinnabar else Muted
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (chosen) MiuixTheme.colorScheme.tertiaryContainer else MiuixTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(word, color = ink, style = MiuixTheme.textStyles.footnote1)
            Icon(
                if (chosen) Icons.Outlined.Close else Icons.Outlined.Add,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.padding(start = 4.dp).size(14.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BlockCard(
    item: EditorBlock,
    viewModel: EditorViewModel,
    images: EditorImageCache,
    body: TextStyle,
    requester: FocusRequester,
    showChrome: Boolean,
    onLink: (String) -> Unit,
    onOpenImage: (EditorImageSelection) -> Unit,
    formulas: FormulaBoard,
    mermaid: MermaidRenderer,
) {
    val bring = remember { BringIntoViewRequester() }
    val focused = viewModel.activeId == item.id
    LaunchedEffect(focused, viewModel.mode) {
        if (focused && viewModel.mode == WriteMode.Typewriter) bring.bringIntoView()
    }
    Column(Modifier.bringIntoViewRequester(bring)) {
        if (showChrome) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(blockLabel(item.block), color = Muted, fontSize = uiSp(12f), modifier = Modifier.weight(1f))
            var menu by remember { mutableStateOf(false) }
            fun close(action: () -> Unit) {
                menu = false
                action()
            }
            AppIconMenu(
                expanded = menu,
                onExpandedChange = { menu = it },
                label = "更多",
                icon = { Icon(Icons.Outlined.MoreVert, contentDescription = "更多", tint = Muted) },
            ) {
                AppDropdownMenuItem(
                    text = { Text("上移一段") },
                    leadingIcon = { Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = null, tint = Muted) },
                    onClick = { close { viewModel.move(item.id, false) } },
                )
                AppDropdownMenuItem(
                    text = { Text("下移一段") },
                    leadingIcon = { Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = Muted) },
                    onClick = { close { viewModel.move(item.id, true) } },
                )
                AppDropdownSubMenu(title = "转换为", summary = blockLabel(item.block)) {
                    AppDropdownOption("正文", selected = item.block is Block.Paragraph) {
                        close { viewModel.activeId = item.id; viewModel.convert("p") }
                    }
                    AppDropdownOption("标题", selected = item.block is Block.Heading) {
                        close { viewModel.activeId = item.id; viewModel.convert("h") }
                    }
                    AppDropdownOption("公式", selected = item.block is Block.Math) {
                        close { viewModel.activeId = item.id; viewModel.convert("math") }
                    }
                }
                AppDropdownMenuItem(
                    text = { Text("删除", color = Cinnabar) },
                    onClick = { close { viewModel.delete(item.id) } },
                )
            }
        }
        }
        when (val block = item.block) {
            is Block.Paragraph -> RichOrEdit(block.text, item.id, 0, viewModel, body, requester, Modifier.fillMaxWidth(), onLink, formulas)
            is Block.Heading -> RichOrEdit(
                block.text,
                item.id,
                0,
                viewModel,
                body.copy(fontSize = headingSize(block.level), fontWeight = FontWeight.Normal),
                requester,
                Modifier.fillMaxWidth(),
                onLink,
                formulas,
            )
            is Block.Quote -> QuoteFrame {
                block.alert?.let { alert -> Text(alertLabel(alert), color = Cinnabar, fontSize = articleSp(12f)) }
                RichOrEdit(block.text, item.id, 0, viewModel, body, requester, Modifier.fillMaxWidth(), onLink, formulas)
            }
            is Block.Math -> if (focused) {
                FormulaBox(block.latex, requester) { viewModel.onPlain(item.id, it) }
            } else {
                FormulaImage(
                    block.latex,
                    display = true,
                    board = formulas,
                    style = body,
                    modifier = Modifier.fillMaxWidth().tapToEdit { viewModel.beginEditing(item.id, 0) },
                )
            }
            is Block.BulletList -> ListBlock(item.id, block.items, ordered = false, viewModel, body, requester)
            is Block.OrderedList -> ListBlock(item.id, block.items, ordered = true, viewModel, body, requester)
            is Block.Code -> if (block.isMermaid()) {
                EditableMermaid(block.code, mermaid, requester, { viewModel.beginEditing(item.id, 0) }) {
                    viewModel.onPlain(item.id, it)
                }
            } else {
                PlainBox(
                    label = "代码" + if (block.language.isBlank()) "" else " · ${block.language}",
                    value = block.code,
                    placeholder = "只写代码本身",
                    monospace = true,
                    ground = if (LocalDarkMode.current) Color(0xFF2A241C) else Color(0xFFF3EDE3),
                    requester = requester,
                    onValue = { viewModel.onPlain(item.id, it) },
                )
            }
            is Block.Image -> EditorImageFigure(
                block, viewModel.path, images, body, onOpenImage,
                onCaptionChange = { viewModel.updateImageAlt(item.id, it) },
            )
            is Block.Table -> MarkdownTable(
                table = block,
                style = body,
                editing = true,
                onAddRow = { viewModel.addTableRow(item.id) },
                onRemoveRow = { viewModel.removeTableRow(item.id, it) },
                onMoveRow = { from, to -> viewModel.moveTableRow(item.id, from, to) },
                onAddColumn = { viewModel.addTableColumn(item.id) },
                onRemoveColumn = { viewModel.removeTableColumn(item.id, it) },
                onMoveColumn = { from, to -> viewModel.moveTableColumn(item.id, from, to) },
                onAlign = { viewModel.cycleTableAlign(item.id, it) },
                onToggleHeader = { viewModel.toggleTableHeader(item.id) },
                onEditCell = { row, column -> viewModel.editTableCell(item.id, row, column) },
                onCellValue = { row, column, value -> viewModel.onTableCell(item.id, row, column, value) },
                active = viewModel.activeId == item.id,
                revision = viewModel.revision,
                selectionStart = viewModel.selectionStart,
                selectionEnd = viewModel.selectionEnd,
                formulas = formulas,
                onLink = onLink,
            )
            is Block.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(MiuixTheme.colorScheme.dividerLine))
            is Block.Raw -> PlainBox(
                label = "原样保留",
                value = block.text,
                placeholder = "",
                monospace = true,
                ground = MiuixTheme.colorScheme.secondaryContainer,
                requester = requester,
                onValue = { viewModel.onPlain(item.id, it) },
            )
        }
    }
}

@Composable
private fun MarkupBlock(
    id: Long,
    item: Int,
    text: String,
    viewModel: EditorViewModel,
    style: TextStyle,
    requester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    MarkupField(
        text = text,
        selectionStart = viewModel.selectionStart,
        selectionEnd = viewModel.selectionEnd,
        revision = viewModel.revision,
        active = viewModel.activeId == id && viewModel.activeItem == item,
        onValue = { viewModel.onMarkup(id, item, it) },
        textStyle = style,
        modifier = modifier
            .focusRequester(requester)
            .onFocusChanged {
                if (it.isFocused) viewModel.focus(id, item, viewModel.selectionStart, viewModel.selectionEnd)
            },
    )
}

@Composable
private fun ListBlock(
    id: Long,
    items: List<String>,
    ordered: Boolean,
    viewModel: EditorViewModel,
    style: TextStyle,
    requester: FocusRequester,
) {
    val rows = items.ifEmpty { listOf("") }
    Column {
        rows.forEachIndexed { index, item ->
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    if (ordered) "${index + 1}." else "•",
                    style = style,
                    color = Cinnabar,
                    modifier = Modifier.padding(top = 2.dp, end = 8.dp),
                )
                MarkupBlock(
                    id,
                    index,
                    item,
                    viewModel,
                    style,
                    if (index == 0) requester else remember { FocusRequester() },
                    Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun FormulaBox(latex: String, requester: FocusRequester, onValue: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(latex)) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(FormulaGround, RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text("公式", color = Moss, fontSize = uiSp(13f))
        BasicTextField(
            value = field,
            onValueChange = {
                field = it
                onValue(it.text)
            },
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = articleSp(16f), lineHeight = articleSp(24f), color = Ink),
            cursorBrush = SolidColor(Moss),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(top = 8.dp)
                .focusRequester(requester),
            decorationBox = { inner ->
                if (field.text.isEmpty()) {
                    Text("在这里写 LaTeX，例如 \\alpha_t + \\beta", color = Muted, fontFamily = FontFamily.Monospace)
                }
                inner()
            },
        )
    }
}

@Composable
private fun PlainBox(
    label: String,
    value: String,
    placeholder: String,
    monospace: Boolean,
    ground: Color,
    requester: FocusRequester,
    onValue: (String) -> Unit,
    onFocus: (Boolean) -> Unit = {},
) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    Column(Modifier.fillMaxWidth().background(ground, RoundedCornerShape(16.dp)).padding(14.dp)) {
        Text(label, color = Muted, fontSize = uiSp(13f))
        BasicTextField(
            value = field,
            onValueChange = { field = it; onValue(it.text) },
            textStyle = TextStyle(
                fontFamily = if (monospace) FontFamily.Monospace else LocalAppearance.current.articleFont.family,
                fontSize = articleSp(15f),
                lineHeight = articleSp(22f),
                color = Ink,
            ),
            cursorBrush = SolidColor(Cinnabar),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(top = 8.dp)
                .focusRequester(requester).onFocusChanged { onFocus(it.isFocused) },
            decorationBox = { inner ->
                if (field.text.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = Muted)
                inner()
            },
        )
    }
}

@Composable
private fun EditableMermaid(
    code: String,
    renderer: MermaidRenderer,
    requester: FocusRequester,
    onStartEditing: () -> Unit,
    onValue: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        var receivedFocus by remember { mutableStateOf(false) }
        PlainBox(
            label = "Mermaid 代码",
            value = code,
            placeholder = "flowchart TD",
            monospace = true,
            ground = MiuixTheme.colorScheme.secondaryContainer,
            requester = requester,
            onValue = onValue,
            onFocus = { focused ->
                if (focused) receivedFocus = true
                else if (receivedFocus) editing = false
            },
        )
    } else {
        MermaidPreview(code, renderer, onEdit = {
            editing = true
            onStartEditing()
        })
    }
}

private fun Block.Code.isMermaid() = language.equals("mermaid", ignoreCase = true)

@Composable
private fun FormatBar(
    modifier: Modifier,
    inlineEnabled: Boolean,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onStrike: () -> Unit,
    onCode: () -> Unit,
    onLink: () -> Unit,
    onInlineMath: () -> Unit,
    onHeading: (Int) -> Unit,
    onQuote: () -> Unit,
    onList: () -> Unit,
    onOrdered: () -> Unit,
    onCodeBlock: () -> Unit,
    onMathBlock: () -> Unit,
    onRule: () -> Unit,
    onTable: () -> Unit,
    onImage: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Paper)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolIcon("粗体", inlineEnabled, onBold) { Icon(Icons.Outlined.FormatBold, null) }
        ToolIcon("斜体", inlineEnabled, onItalic) { Icon(Icons.Outlined.FormatItalic, null) }
        ToolIcon("删除线", inlineEnabled, onStrike) { Icon(Icons.Outlined.FormatStrikethrough, null) }
        ToolIcon("行内代码", inlineEnabled, onCode) { Icon(Icons.Outlined.Code, null) }
        ToolIcon("链接", inlineEnabled, onLink) { Icon(Icons.Outlined.Link, null) }
        ToolIcon("行内公式", inlineEnabled, onInlineMath) { Icon(Icons.Outlined.Superscript, null) }
        (1..6).forEach { level ->
            ToolIcon("${level}级标题", true, { onHeading(level) }) { HeadingMark(level) }
        }
        ToolIcon("引用", true, onQuote) { Icon(Icons.Outlined.FormatQuote, null) }
        ToolIcon("无序列表", true, onList) { Icon(Icons.Outlined.FormatListBulleted, null) }
        ToolIcon("有序列表", true, onOrdered) { Icon(Icons.Outlined.FormatListNumbered, null) }
        ToolIcon("代码块", true, onCodeBlock) { Icon(Icons.Outlined.Code, null) }
        ToolIcon("公式块", true, onMathBlock) { Icon(Icons.Outlined.Functions, null) }
        ToolIcon("分割线", true, onRule) { Icon(Icons.Outlined.HorizontalRule, null) }
        ToolIcon("表格", true, onTable) { Icon(Icons.Outlined.TableChart, null) }
        ToolIcon("图片", true, onImage) { Icon(Icons.Outlined.Image, null) }
    }
}

@Composable
private fun ToolIcon(label: String, enabled: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    AppIconButton(label = label, onClick = onClick, enabled = enabled, icon = icon)
}

@Composable
internal fun QuoteFrame(content: @Composable () -> Unit) {
    val accent = Cinnabar
    // 行内公式是 SubcomposeLayout，Row 的 IntrinsicSize 会向它要固有高度并直接崩溃。
    // 色条改在内容背后绘制，高度跟正文走，不再做固有测量。
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .drawBehind {
                drawRect(color = accent, size = Size(3.dp.toPx(), size.height))
            }
            .padding(start = 17.dp),
    ) { content() }
}

@Composable
private fun RichOrEdit(
    text: String,
    id: Long,
    item: Int,
    viewModel: EditorViewModel,
    style: TextStyle,
    requester: FocusRequester,
    modifier: Modifier,
    onLink: (String) -> Unit,
    formulas: FormulaBoard,
) {
    val focused = viewModel.activeId == id
    if (!focused && text.contains('$')) {
        InlineRich(text, style, formulas, onLink, modifier.tapToEdit { viewModel.beginEditing(id, item) })
    } else {
        MarkupBlock(id, item, text, viewModel, style, requester, modifier)
    }
}

@Composable
private fun ReadOnlyBlock(
    block: Block,
    style: TextStyle,
    formulas: FormulaBoard,
    mermaid: MermaidRenderer,
    images: EditorImageCache,
    postPath: String?,
    onLink: (String) -> Unit,
    onOpenImage: (EditorImageSelection) -> Unit,
) {
    when (block) {
        is Block.Paragraph -> InlineRich(block.text, style, formulas, onLink, Modifier.fillMaxWidth())
        is Block.Heading -> InlineRich(
            block.text,
            style.copy(fontSize = headingSize(block.level), fontWeight = FontWeight.Normal),
            formulas,
            onLink,
            Modifier.fillMaxWidth(),
        )
        is Block.Quote -> QuoteFrame {
            block.alert?.let { Text(alertLabel(it), color = Cinnabar, fontSize = articleSp(12f)) }
            InlineRich(block.text, style, formulas, onLink, Modifier.fillMaxWidth())
        }
        is Block.BulletList -> Column {
            block.items.forEach { InlineRich("•  $it", style, formulas, onLink, Modifier.fillMaxWidth()) }
        }
        is Block.OrderedList -> Column {
            block.items.forEachIndexed { index, item ->
                InlineRich("${index + 1}.  $item", style, formulas, onLink, Modifier.fillMaxWidth())
            }
        }
        is Block.Code -> if (block.isMermaid()) {
            MermaidPreview(block.code, mermaid)
        } else {
            Text(block.code, style = style.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp)).padding(12.dp))
        }
        is Block.Math -> FormulaImage(block.latex, display = true, board = formulas, style = style, modifier = Modifier.fillMaxWidth())
        is Block.Image -> EditorImageFigure(block, postPath, images, style, onOpenImage)
        is Block.Table -> MarkdownTable(
            table = block,
            style = style,
            editing = false,
            formulas = formulas,
            onLink = onLink,
        )
        is Block.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(MiuixTheme.colorScheme.dividerLine))
        is Block.Raw -> Text(block.text, style = style.copy(fontFamily = FontFamily.Monospace))
    }
}

@Composable
private fun HeadingMark(level: Int) {
    Text("H$level", fontFamily = LocalAppearance.current.articleFont.family, fontWeight = FontWeight.Normal, fontSize = uiSp(13f), color = Ink)
}

private fun modeLabel(mode: WriteMode): String = when (mode) {
    WriteMode.Wysiwyg -> "所见即所得"
    WriteMode.Source -> "源代码"
    WriteMode.Reading -> "阅读"
    WriteMode.Typewriter -> "打字机"
}

@Composable
private fun SourceEditor(viewModel: EditorViewModel, body: TextStyle) {
    val accent = Cinnabar
    val secondary = Moss
    val quiet = Muted
    val ground = FormulaGround
    var field by remember { mutableStateOf(TextFieldValue(viewModel.sourceText)) }
    LaunchedEffect(viewModel.sourceRevision) {
        val start = viewModel.sourceSelectionStart.coerceIn(0, viewModel.sourceText.length)
        val end = viewModel.sourceSelectionEnd.coerceIn(start, viewModel.sourceText.length)
        field = TextFieldValue(viewModel.sourceText, androidx.compose.ui.text.TextRange(start, end))
    }
    BasicTextField(
        value = field,
        onValueChange = {
            field = it
            viewModel.onSource(it)
        },
        textStyle = body.copy(fontSize = articleSp(16f), lineHeight = articleSp(26f)),
        cursorBrush = SolidColor(Cinnabar),
        visualTransformation = remember(accent, secondary) {
            SourceMarkupTransformation(quiet, MarkdownVisualTransformation(accent, secondary, quiet, ground))
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
    )
}

private fun EditorViewModel.beginEditing(id: Long, item: Int) {
    focus(id, item, 0, 0)
    focusToken++
}

private fun blockLabel(block: Block): String = when (block) {
    is Block.Paragraph -> "正文"
    is Block.Heading -> when (block.level) {
        1 -> "一级标题"
        2 -> "二级标题"
        3 -> "三级标题"
        4 -> "四级标题"
        5 -> "五级标题"
        else -> "六级标题"
    }
    is Block.Quote -> "引用"
    is Block.BulletList -> "列表"
    is Block.OrderedList -> "编号"
    is Block.Code -> "代码"
    is Block.Math -> "公式"
    is Block.Image -> "图片"
    is Block.Table -> "表格"
    is Block.Rule -> "分割线"
    is Block.Raw -> "原样"
}

@Composable
private fun headingSize(level: Int): TextUnit = articleHeadingSize(level, LocalAppearance.current.article)

@Composable
private fun articleSp(base: Float): TextUnit = (base * LocalAppearance.current.article.scale).sp

@Composable
private fun uiSp(base: Float): TextUnit = (base * LocalAppearance.current.ui.scale).sp

private fun alertLabel(alert: String): String = when (alert) {
    "NOTE" -> "注意"
    "TIP" -> "提示"
    "IMPORTANT" -> "重要"
    "WARNING" -> "警告"
    "CAUTION" -> "小心"
    else -> alert
}
