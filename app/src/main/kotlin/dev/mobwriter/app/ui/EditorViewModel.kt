package dev.mobwriter.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.blog.ImageHosts
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.markdown.FrontMatterCodec
import dev.mobwriter.app.core.markdown.InlineEdit
import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.markdown.TableEdit
import dev.mobwriter.app.core.markdown.parseBlocks
import dev.mobwriter.app.core.markdown.serializeBlocks
import dev.mobwriter.app.core.markdown.unwrapLatex
import dev.mobwriter.app.data.DraftStore
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.SiteEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime

data class EditorBlock(val id: Long, val block: Block)

data class Notice(val title: String, val body: String, val finished: Boolean = false)

/** 定时发布、立即发布、取消排期在提交前都要先经过这里。 */
sealed interface ScheduleGate {
    data class Confirm(val frontMatterDate: String, val body: String, val reschedule: Boolean) : ScheduleGate
    data object PublishNow : ScheduleGate
    data object Cancel : ScheduleGate
}

enum class WriteMode { Wysiwyg, Source, Reading, Typewriter }

class PrivateManuscriptBinding(
    val load: () -> Pair<String, String>?,
    val save: (title: String, markdown: String) -> Unit,
    val sync: suspend () -> Boolean,
    val removeAfterPublish: () -> Unit = {},
    /** 新建草稿仍称草稿；导入的文稿（kind=manuscript）按当前内容保存。 */
    val labelAsDraft: Boolean = true,
)

class EditorViewModel(
    private val blog: BlogService,
    private val drafts: DraftStore,
    val draftKey: String,
    private val remotePath: String?,
    private val privateDraft: PrivateManuscriptBinding? = null,
) : ViewModel() {
    var title by mutableStateOf("")
    var date by mutableStateOf("")
    var series by mutableStateOf("")
    var seriesIndexText by mutableStateOf("")
    var pinned by mutableStateOf(false)
    var extrasText by mutableStateOf("")
    var slug by mutableStateOf("")
    var aplayer by mutableStateOf(false)
    var top by mutableStateOf(false)
    val engine: SiteEngine get() = blog.settings.engine
    var stickyText by mutableStateOf("")
    var abbrlink by mutableStateOf<String?>(null)
    var categoryKey by mutableStateOf<String?>(null)
    var hadTags by mutableStateOf(false)
    var hadCategories by mutableStateOf(false)
    var extras by mutableStateOf(listOf<String>())
    val tags = mutableStateListOf<String>()
    val categories = mutableStateListOf<String>()
    /** 作者。一个人存成一行，多个人存成列表，写回时由编码器决定。 */
    val authors = mutableStateListOf<String>()
    /** 文章稳定标识。已有的原样保留，Astro 新建文章发布时补上。 */
    var uuid by mutableStateOf("")
    val blocks = mutableStateListOf<EditorBlock>()
    var path by mutableStateOf<String?>(remotePath)
    var sha by mutableStateOf<String?>(null)
    var loading by mutableStateOf(true)
    var fromLocal by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)
    var notice by mutableStateOf<Notice?>(null)
    var scheduleGate by mutableStateOf<ScheduleGate?>(null)
    var activeId by mutableStateOf<Long?>(null)
    var activeItem by mutableIntStateOf(0)
    var selectionStart by mutableIntStateOf(0)
    var selectionEnd by mutableIntStateOf(0)
    var revision by mutableIntStateOf(0)
    var focusToken by mutableIntStateOf(0)
    var mode by mutableStateOf(WriteMode.Wysiwyg)
    var sourceText by mutableStateOf("")
    var sourceSelectionStart by mutableIntStateOf(0)
    var sourceSelectionEnd by mutableIntStateOf(0)
    var sourceRevision by mutableIntStateOf(0)
    var switching by mutableStateOf(false)
    val isPrivateManuscript: Boolean get() = privateDraft != null
    val savesAsDraft: Boolean get() = privateDraft?.labelAsDraft != false
    val canPublishBlog: Boolean
        get() = blog.settings.token.isNotBlank() &&
            ((blog.settings.owner.isNotBlank() && blog.settings.repo.isNotBlank()) || blog.settings.siteUrl.isNotBlank())

    /** 已经写在文章目录里、日期还没到的文章。草稿目录里的不算。 */
    val scheduledPost: Boolean
        get() = path?.let { !HexoPaths.isDraftPath(it, blog.settings.postsPath) } == true &&
            PublishSchedule.isFuture(date)

    /** 源码仓库才能写成 Markdown 文件。静态站点只发网页。 */
    val blogWritesMarkdown: Boolean
        get() = canPublishBlog && blog.settings.outputDirectory == null

    private var ids = 1L
    private var saveJob: Job? = null
    /** 点「不保存」后置位；之后新建的防抖保存任务直接放弃，避免删除草稿后又被标题输入重建。 */
    private var discarded = false
    private val persistLock = Mutex()
    private var baselineSnapshot = ""
    private var baselineDocument: PostDocument? = null
    private var openedFromLocal = false
    private val rememberedHeading = mutableMapOf<Long, Int>()

    init {
        viewModelScope.launch {
            if (privateDraft != null) {
                try {
                    val loaded = withContext(Dispatchers.IO) { privateDraft.load() }
                    if (loaded == null) {
                        error = "找不到这篇文稿"
                    } else {
                        val (entryTitle, markdown) = loaded
                        val parsed = PostCodec.parse(markdown)
                        val doc = if (parsed.title.isBlank() && entryTitle.isNotBlank()) {
                            parsed.copy(title = entryTitle)
                        } else {
                            parsed
                        }
                        openedFromLocal = true
                        bind(doc)
                    }
                } catch (exception: Exception) {
                    error = exception.message ?: "打不开这篇文稿"
                } finally {
                    loading = false
                }
                return@launch
            }
            val local = drafts.load(draftKey)?.document
            if (local != null) {
                openedFromLocal = true
                bind(local)
                fromLocal = remotePath != null || local.path == null
                loading = false
                return@launch
            }
            if (remotePath == null) {
                openedFromLocal = false
                bind(PostDocument(date = HexoPaths.timestamp(blog.settings.engine), blocks = listOf(Block.Paragraph(""))))
                loading = false
                return@launch
            }
            try {
                val document = withContext(Dispatchers.IO) { blog.load(remotePath) }
                bind(document)
            } catch (exception: Exception) {
                error = exception.message ?: "打不开这篇文章"
            } finally {
                loading = false
            }
        }
    }

    fun reloadRemote() {
        val target = path ?: remotePath ?: return
        viewModelScope.launch {
            loading = true
            try {
                val document = withContext(Dispatchers.IO) { blog.load(target) }
                openedFromLocal = false
                bind(document)
                fromLocal = false
                drafts.delete(draftKey)
            } catch (exception: Exception) {
                notice = Notice("没有读到线上版本", exception.message ?: "请稍后再试")
            } finally {
                loading = false
            }
        }
    }

    fun onMarkup(id: Long, item: Int, value: androidx.compose.ui.text.input.TextFieldValue) {
        activeId = id
        activeItem = item
        val index = indexOf(id)
        if (index < 0) return
        val current = blocks[index]
        val old = textOf(current.block, item) ?: return
        val proposed = InlineEdit.applyChange(old, value.text)
        val cursor = if (proposed == value.text) value.selection.end else proposed.length
        selectionStart = cursor
        selectionEnd = cursor
        val newline = insertedNewline(old, proposed)
        if (newline != null && (current.block is Block.Paragraph || current.block is Block.Heading)) {
            splitTextBlock(index, proposed, newline)
            return
        }
        if (newline != null && (current.block is Block.BulletList || current.block is Block.OrderedList)) {
            splitListItem(index, item, proposed, newline)
            return
        }
        if (proposed != value.text) revision++
        blocks[index] = current.copy(block = withText(current.block, item, proposed))
        scheduleSave()
    }

    fun onPlain(id: Long, value: String) {
        activeId = id
        val index = indexOf(id)
        if (index < 0) return
        blocks[index] = blocks[index].copy(block = replacePlain(blocks[index].block, value))
        scheduleSave()
    }

    fun focus(id: Long, item: Int, start: Int, end: Int) {
        activeId = id
        activeItem = item
        selectionStart = start
        selectionEnd = end
    }

    fun switchMode(next: WriteMode) {
        if (next == mode || switching) return
        val from = mode
        val blocksSnap = blocks.map { it.block }
        val sourceSnap = sourceText
        val pendingSnap = pendingImages()
        switching = true
        viewModelScope.launch {
            try {
                if (from == WriteMode.Source) {
                    // 和 syncSource 同一条规则：还没上传的本地图片按文件名接回去，不然切一次模式就传不上去了
                    val parsed = withContext(Dispatchers.Default) {
                        withPending(parseBlocks(sourceSnap, parsingMdx()).ifEmpty { listOf(Block.Paragraph("")) }, pendingSnap)
                    }
                    blocks.clear()
                    parsed.forEach { blocks += EditorBlock(nextId(), it) }
                }
                if (next == WriteMode.Source) {
                    sourceText = withContext(Dispatchers.Default) { serializeBlocks(blocksSnap).trimEnd() }
                    sourceSelectionStart = 0
                    sourceSelectionEnd = 0
                    sourceRevision++
                }
                mode = next
            } finally {
                switching = false
            }
        }
    }

    fun onSource(value: androidx.compose.ui.text.input.TextFieldValue) {
        sourceText = value.text
        sourceSelectionStart = value.selection.start
        sourceSelectionEnd = value.selection.end
        scheduleSave()
    }

    fun toggle(marker: String) {
        if (mode == WriteMode.Source) {
            val edited = InlineEdit.toggle(sourceText, sourceSelectionStart, sourceSelectionEnd, marker)
            sourceText = edited.text
            sourceSelectionStart = edited.selectionStart
            sourceSelectionEnd = edited.selectionEnd
            sourceRevision++
            scheduleSave()
            return
        }
        val index = indexOf(activeId ?: return)
        if (index < 0) return
        val text = textOf(blocks[index].block, activeItem) ?: return
        val edited = InlineEdit.toggle(text, selectionStart, selectionEnd, marker)
        blocks[index] = blocks[index].copy(block = withText(blocks[index].block, activeItem, edited.text))
        selectionStart = edited.selectionStart
        selectionEnd = edited.selectionEnd
        revision++
        scheduleSave()
    }

    fun insertLink(label: String, url: String) {
        if (url.isBlank()) return
        if (mode == WriteMode.Source) {
            val edited = InlineEdit.insertLink(sourceText, sourceSelectionStart, sourceSelectionEnd, label, url.trim())
            sourceText = edited.text
            sourceSelectionStart = edited.selectionStart
            sourceSelectionEnd = edited.selectionEnd
            sourceRevision++
            scheduleSave()
            return
        }
        val index = indexOf(activeId ?: return)
        if (index < 0) return
        val text = textOf(blocks[index].block, activeItem) ?: return
        val edited = InlineEdit.insertLink(text, selectionStart, selectionEnd, label, url.trim())
        blocks[index] = blocks[index].copy(block = withText(blocks[index].block, activeItem, edited.text))
        selectionStart = edited.selectionStart
        selectionEnd = edited.selectionEnd
        revision++
        scheduleSave()
    }

    fun insertMath() = if (mode == WriteMode.Source) insertSource("\n$$\n\n$$\n") else insertSpecial { Block.Math("") }

    fun insertCode() = if (mode == WriteMode.Source) insertSource("\n```\n\n```\n") else insertSpecial { Block.Code(code = "") }

    fun insertRule() {
        if (mode == WriteMode.Source) insertSource("\n---\n") else insertAfter(Block.Rule())
    }

    fun insertTable(rows: Int, columns: Int) {
        val table = TableEdit.create(rows, columns)
        if (mode == WriteMode.Source) {
            insertSource("\n${serializeBlocks(listOf(table)).trimEnd()}\n")
        } else {
            insertSpecial { table }
            activeItem = -1
        }
    }

    fun insertImage(absolutePath: String) {
        val name = absolutePath.substringAfterLast('/')
        if (mode == WriteMode.Source) {
            insertSource("\n![]($name)\n")
        }
        insertAfter(Block.Image(alt = "", src = name, pendingFile = absolutePath))
    }

    fun applyHeading(level: Int) {
        val safe = level.coerceIn(1, 6)
        if (mode == WriteMode.Source) {
            sourceText = headingOnLine(sourceText, sourceSelectionStart, safe)
            sourceRevision++
            scheduleSave()
            return
        }
        convert("h$safe")
    }

    fun updateImageAlt(id: Long, alt: String) {
        val index = indexOf(id)
        val image = blocks.getOrNull(index)?.block as? Block.Image ?: return
        blocks[index] = blocks[index].copy(block = image.copy(alt = alt))
        scheduleSave()
    }

    fun updateTableCell(id: Long, row: Int, column: Int, text: String) =
        editTable(id) { TableEdit.setCell(it, row, column, text) }

    fun editTableCell(id: Long, row: Int, column: Int) {
        val table = blocks.getOrNull(indexOf(id))?.block as? Block.Table ?: return
        val item = TableEdit.cellItem(row, column)
        val text = TableEdit.cellText(table, item) ?: return
        focus(id, item, text.length, text.length)
    }

    fun onTableCell(id: Long, row: Int, column: Int, value: androidx.compose.ui.text.input.TextFieldValue) {
        onMarkup(id, TableEdit.cellItem(row, column), value)
    }

    fun addTableRow(id: Long) = editTable(id) { TableEdit.addRow(it) }

    fun removeTableRow(id: Long, index: Int) = editTable(id) { TableEdit.removeRow(it, index) }

    fun moveTableRow(id: Long, from: Int, to: Int) = editTable(id) { TableEdit.moveRow(it, from, to) }

    fun addTableColumn(id: Long) = editTable(id) { TableEdit.addColumn(it) }

    fun removeTableColumn(id: Long, index: Int) = editTable(id) { TableEdit.removeColumn(it, index) }

    fun moveTableColumn(id: Long, from: Int, to: Int) = editTable(id) { TableEdit.moveColumn(it, from, to) }

    fun cycleTableAlign(id: Long, column: Int) = editTable(id) { TableEdit.cycleAlign(it, column) }

    fun toggleTableHeader(id: Long) = editTable(id) { TableEdit.toggleHeader(it) }

    private fun editTable(id: Long, transform: (Block.Table) -> Block.Table) {
        val index = indexOf(id)
        val table = blocks.getOrNull(index)?.block as? Block.Table ?: return
        val updated = transform(table)
        if (updated == table) return
        blocks[index] = blocks[index].copy(block = updated)
        scheduleSave()
    }

    fun convert(type: String) {
        val index = indexOf(activeId ?: blocks.lastOrNull()?.id ?: return)
        if (index < 0) return
        val id = blocks[index].id
        val current = blocks[index].block
        if (current is Block.Heading) rememberedHeading[id] = current.level
        val resolved = if (type == "h") "h${rememberedHeading[id] ?: 2}" else type
        val text = plain(current)
        val replacement = when (resolved) {
            "p" -> Block.Paragraph(text)
            "h1", "h2", "h3", "h4", "h5", "h6" -> Block.Heading(resolved.drop(1).toInt(), text)
            "q" -> Block.Quote(text)
            "ul" -> Block.BulletList(text.lines().ifEmpty { listOf("") })
            "ol" -> Block.OrderedList(text.lines().ifEmpty { listOf("") })
            "code" -> Block.Code(code = text)
            "math" -> Block.Math(unwrapLatex(text))
            else -> return
        }
        blocks[index] = blocks[index].copy(block = replacement)
        revision++
        scheduleSave()
    }

    fun move(id: Long, down: Boolean) {
        val index = indexOf(id)
        val target = index + if (down) 1 else -1
        if (index < 0 || target !in blocks.indices) return
        val item = blocks.removeAt(index)
        blocks.add(target, item)
        scheduleSave()
    }

    fun delete(id: Long) {
        val index = indexOf(id)
        if (index < 0) return
        blocks.removeAt(index)
        if (blocks.isEmpty()) blocks += EditorBlock(nextId(), Block.Paragraph(""))
        activeId = blocks[index.coerceAtMost(blocks.lastIndex)].id
        focusToken++
        scheduleSave()
    }

    fun addTag(value: String) {
        val tag = value.trim()
        if (tag.isNotEmpty() && tag !in tags) tags += tag
        hadTags = true
        scheduleSave()
    }

    fun removeTag(value: String) {
        tags.remove(value)
        scheduleSave()
    }

    fun addAuthor(value: String) {
        val author = value.trim()
        if (author.isNotEmpty() && author !in authors) authors += author
        scheduleSave()
    }

    fun removeAuthor(value: String) {
        authors.remove(value)
        scheduleSave()
    }

    fun addCategory(value: String) {
        val category = value.trim()
        if (category.isNotEmpty() && category !in categories) categories += category
        hadCategories = true
        if (categoryKey == null) categoryKey = "categories"
        scheduleSave()
    }

    fun removeCategory(value: String) {
        categories.remove(value)
        scheduleSave()
    }

    fun manuscriptMarkdown(): String {
        val document = toDocument()
        val body = if (mode == WriteMode.Source) sourceText else serializeBlocks(document.blocks)
        return FrontMatterCodec.render(document, body)
    }

    fun hasChanges(): Boolean = snapshot() != baselineSnapshot

    suspend fun saveNow() {
        cancelPendingPersist()
        syncSource()
        persistLock.withLock {
            currentCoroutineContext().ensureActive()
            persistCurrent()
        }
    }

    /** 标题输入走防抖 + IO 调度器，避免主线程同步写草稿文件。写入本身仍挂在可取消的 saveJob 上；保存前先同步源码，避免正文落旧快照。 */
    fun scheduleTitleSave() {
        launchPersist(syncBeforeWrite = true)
    }

    suspend fun discardSession() {
        cancelPendingPersist()
        val base = baselineDocument
        persistLock.withLock {
            withContext(Dispatchers.IO) {
                when {
                    privateDraft != null && base != null -> privateDraft.save(base.title, PostCodec.render(base))
                    privateDraft != null -> Unit
                    openedFromLocal && base != null -> drafts.save(draftKey, base)
                    else -> drafts.delete(draftKey)
                }
            }
            // 恢复或删除完成后再置终态，并且仍持有这把锁。已经通过锁外检查、正在等锁的保存
            // 会在写入前看见终态，不会把丢掉的修改写回去。
            // 临界区里被取消（例如旋转重建）则不置终态，下次仍能正常保存。
            currentCoroutineContext().ensureActive()
            discarded = true
        }
    }

    fun saveAndSyncPrivate() {
        val target = privateDraft ?: return
        viewModelScope.launch {
            cancelPendingPersist()
            syncSource()
            val finalTitle = title.trim()
            val markdown = manuscriptMarkdown()
            val saved = persistLock.withLock {
                if (discarded) {
                    false
                } else {
                    withContext(Dispatchers.IO) { target.save(finalTitle, markdown) }
                    true
                }
            }
            if (!saved) return@launch
            busy = "正在保存并同步"
            try {
                val synced = target.sync()
                captureBaseline()
                notice = if (synced) {
                    if (savesAsDraft) Notice("已保存草稿", "已同步到你的 MobWriter 云端草稿箱。")
                    else Notice("已保存", "已同步为当前内容。")
                } else if (savesAsDraft) {
                    Notice("草稿已存到手机", "当前暂未连上云端，已保存到手机，网络恢复后会自动同步。")
                } else {
                    Notice("已存到手机", "当前暂未连上云端，已保存到手机，网络恢复后会自动同步。")
                }
            } finally {
                busy = null
            }
        }
    }

    fun saveDraftCopy() {
        if (privateDraft != null && !canPublishBlog) {
            saveAndSyncPrivate()
            return
        }
        syncSource()
        if (title.isBlank()) {
            notice = Notice("还没有标题", "存成草稿也要有标题，它会写成文件名。")
            return
        }
        viewModelScope.launch {
            val localOnly = blog.settings.outputDirectory != null
            if (!localOnly) busy = "正在存草稿"
            try {
                saveNow()
                if (localOnly) {
                    notice = Notice("草稿已存到手机", "下次打开这篇文章可以继续写。")
                    return@launch
                }
                val report = withContext(Dispatchers.IO) {
                    blog.publish(toDocument(), asDraft = true, retainOriginal = true)
                }
                val draftsDir = HexoPaths.draftsDirectory(blog.settings.postsPath)
                if (path == null || path?.substringBeforeLast('/', "") == draftsDir) {
                    path = report.path
                    sha = report.sha
                }
                captureBaseline()
                notice = Notice("已存到草稿", "当前修改已复制到草稿。发布仍会单独写到文章里。")
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                drafts.save(draftKey, toDocument())
                notice = Notice("没有存成草稿", exception.message ?: "请检查网络和令牌")
            } finally {
                busy = null
            }
        }
    }

    fun onDateChange(value: String) {
        date = value
        scheduleSave()
    }

    /** 选好将来的北京时间后，先弹出确认，确认前不提交。 */
    fun prepareSchedule(dateField: String, timeField: String) {
        val parsed = PublishSchedule.fromFields(dateField, timeField)
        if (parsed == null || !parsed.isAfter(ZonedDateTime.now(PublishSchedule.zone))) {
            notice = Notice("要选将来的时间", "定时发布要晚于现在的北京时间。")
            return
        }
        stageSchedule(parsed, reschedule = scheduledPost)
    }

    fun openPublishNow() {
        if (title.isBlank()) {
            notice = Notice("还没有标题", "标题会写成文件名，也是文章题目。")
            return
        }
        scheduleGate = ScheduleGate.PublishNow
    }

    fun openCancelSchedule() {
        if (path.isNullOrBlank()) {
            notice = Notice("还没有提交", "这篇还在手机上，不用取消排期。")
            return
        }
        scheduleGate = ScheduleGate.Cancel
    }

    fun confirmSchedule() {
        val gate = scheduleGate as? ScheduleGate.Confirm ?: return
        scheduleGate = null
        date = gate.frontMatterDate
        publish(asDraft = false, scheduled = true)
    }

    fun confirmPublishNow() {
        if (scheduleGate != ScheduleGate.PublishNow) return
        scheduleGate = null
        date = PublishSchedule.immediateDate("", engine)
        publish(asDraft = false, scheduled = false)
    }

    fun confirmCancelSchedule() {
        if (scheduleGate != ScheduleGate.Cancel) return
        scheduleGate = null
        viewModelScope.launch {
            cancelPendingPersist()
            busy = "正在取消排期"
            try {
                syncSource()
                val current = toDocument()
                val report = withContext(Dispatchers.IO) { blog.cancelSchedule(current) }
                path = report.path
                sha = report.sha
                val saved = current.copy(path = report.path, sha = report.sha)
                val storedKey = DraftStore.keyForRemote(report.path)
                withContext(Dispatchers.IO) {
                    drafts.save(storedKey, saved)
                    if (draftKey != storedKey) drafts.delete(draftKey)
                }
                captureBaseline()
                notice = Notice("已取消排期", report.detail, finished = true)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                drafts.save(draftKey, toDocument())
                notice = Notice("没有取消排期", exception.message ?: "请检查网络和令牌")
            } finally {
                busy = null
            }
        }
    }

    fun publish(asDraft: Boolean, asMdx: Boolean = false, scheduled: Boolean = false) {
        if (title.isBlank()) {
            notice = Notice("还没有标题", "标题会写成文件名，也是文章题目。")
            return
        }
        if (!asDraft && !scheduled && PublishSchedule.isFuture(date)) {
            stageCurrentFutureDate()
            return
        }
        val writeMdx = asMdx && engine == SiteEngine.Astro && blog.settings.outputDirectory == null
        syncSource(parsingMdx() || writeMdx)
        viewModelScope.launch {
            cancelPendingPersist()
            busy = when {
                asDraft -> "正在存草稿"
                scheduled -> "正在排期"
                writeMdx -> "正在存成 MDX"
                else -> "正在发布"
            }
            try {
                val document = toDocument()
                date = document.date
                val report = withContext(Dispatchers.IO) {
                    blog.publish(document, asDraft, asMdx = writeMdx, scheduled = scheduled)
                }
                path = report.path
                sha = report.sha
                clearPendingImages(report.path)
                drafts.delete(draftKey)
                if (!asDraft) privateDraft?.removeAfterPublish()
                val resultTitle = when {
                    asDraft -> "草稿已保存"
                    scheduled -> "已排期"
                    blog.settings.siteUrl.isNotBlank() -> "已提交发布"
                    else -> "已发布"
                }
                notice = Notice(resultTitle, report.detail, finished = true)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                drafts.save(draftKey, toDocument())
                notice = Notice("没有发出去", exception.message ?: "请检查网络和令牌")
            } finally {
                busy = null
            }
        }
    }

    private fun stageCurrentFutureDate() {
        val parsed = PublishSchedule.parse(date)
        if (parsed == null) {
            notice = Notice("日期无法识别", "请在文章信息里改成可以识别的日期，或改用定时发布。")
            return
        }
        stageSchedule(parsed, reschedule = scheduledPost)
    }

    private fun stageSchedule(parsed: ZonedDateTime, reschedule: Boolean) {
        viewModelScope.launch {
            busy = "正在确认排期"
            try {
                val label = PublishSchedule.display(parsed)
                val body = withContext(Dispatchers.IO) { blog.scheduleConfirmation(label) }
                busy = null
                scheduleGate = ScheduleGate.Confirm(
                    frontMatterDate = PublishSchedule.format(parsed, engine),
                    body = body,
                    reschedule = reschedule,
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                notice = Notice("没有排上", exception.message ?: "请稍后再试")
            } finally {
                busy = null
            }
        }
    }

    fun canFormatInline(): Boolean {
        if (mode == WriteMode.Source) return true
        val block = blocks.firstOrNull { it.id == activeId }?.block
        return block is Block.Paragraph || block is Block.Heading || block is Block.Quote ||
            block is Block.BulletList || block is Block.OrderedList ||
            (block is Block.Table && TableEdit.cellText(block, activeItem) != null)
    }

    private fun insertSpecial(create: () -> Block) {
        val index = indexOf(activeId)
        val current = blocks.getOrNull(index)
        if (current != null && current.block is Block.Paragraph && current.block.text.isBlank()) {
            blocks[index] = current.copy(block = create())
            activeId = current.id
        } else {
            insertAfter(create())
            return
        }
        focusToken++
        revision++
        scheduleSave()
    }

    private fun insertAfter(block: Block) {
        val created = EditorBlock(nextId(), block)
        val index = indexOf(activeId)
        val at = if (index < 0) blocks.size else index + 1
        blocks.add(at, created)
        activeId = created.id
        focusToken++
        revision++
        scheduleSave()
    }

    private fun splitTextBlock(index: Int, text: String, at: Int) {
        val left = text.substring(0, at)
        val right = text.substring(at + 1)
        val current = blocks[index]
        val heading = current.block as? Block.Heading
        blocks[index] = current.copy(
            block = if (heading != null) heading.copy(text = left) else Block.Paragraph(left),
        )
        val created = EditorBlock(nextId(), Block.Paragraph(right))
        blocks.add(index + 1, created)
        activeId = created.id
        activeItem = 0
        selectionStart = 0
        selectionEnd = 0
        focusToken++
        revision++
        scheduleSave()
    }

    private fun splitListItem(index: Int, item: Int, text: String, at: Int) {
        val current = blocks[index]
        val items = when (val block = current.block) {
            is Block.BulletList -> block.items.toMutableList()
            is Block.OrderedList -> block.items.toMutableList()
            else -> return
        }
        val left = text.substring(0, at)
        val right = text.substring(at + 1)
        if (item in items.indices) items[item] = left else items += left
        items.add(item + 1, right)
        val updated = when (current.block) {
            is Block.BulletList -> Block.BulletList(items)
            else -> Block.OrderedList(items)
        }
        blocks[index] = current.copy(block = updated)
        activeItem = item + 1
        selectionStart = 0
        selectionEnd = 0
        revision++
        focusToken++
        scheduleSave()
    }

    private fun clearPendingImages(markdownPath: String) {
        for (index in blocks.indices) {
            val image = blocks[index].block as? Block.Image ?: continue
            val pending = image.pendingFile ?: continue
            blocks[index] = blocks[index].copy(
                block = image.copy(
                    pendingFile = null,
                    src = ImageHosts.articleUrl(blog.settings, pending.substringAfterLast('/'))
                        ?: HexoPaths.imagePublicSrc(
                            markdownPath,
                            pending.substringAfterLast('/'),
                            blog.settings.imageMode,
                            blog.settings.imageDirectory,
                            blog.settings.assetsDirectory,
                        ),
                ),
            )
        }
    }

    private fun bind(document: PostDocument) {
        discarded = false
        title = document.title
        date = document.date
        series = document.series.orEmpty()
        seriesIndexText = document.seriesIndex?.toString().orEmpty()
        pinned = document.pinned
        extrasText = document.extras.joinToString("\n")
        slug = document.slug
        aplayer = document.aplayer
        top = document.top
        stickyText = document.sticky?.toString().orEmpty()
        abbrlink = document.abbrlink
        categoryKey = document.categoryKey
        hadTags = document.hadTagsKey
        hadCategories = document.hadCategoriesKey
        extras = document.extras
        tags.clear()
        tags.addAll(document.tags)
        categories.clear()
        categories.addAll(document.categories)
        authors.clear()
        authors.addAll(document.authors)
        uuid = document.uuid
        path = document.path ?: remotePath
        sha = document.sha
        blocks.clear()
        val source = document.blocks.ifEmpty { listOf(Block.Paragraph("")) }
        source.forEach { blocks += EditorBlock(nextId(), it) }
        captureBaseline()
    }

    private fun captureBaseline() {
        baselineDocument = toDocument()
        baselineSnapshot = snapshot()
    }

    private fun snapshot(): String = buildString {
        append(title.trim())
        append('\u0000')
        append(date)
        append('\u0000')
        append(series)
        append('\u0000')
        append(seriesIndexText.trim())
        append('\u0000')
        append(pinned)
        append('\u0000')
        append(extrasText.trim())
        append('\u0000')
        append(slug.trim())
        append('\u0000')
        append(aplayer)
        append('\u0000')
        append(top)
        append('\u0000')
        append(stickyText)
        append('\u0000')
        append(tags.joinToString("\u0001"))
        append('\u0000')
        append(categories.joinToString("\u0001"))
        append('\u0000')
        append(authors.joinToString("\u0001"))
        append('\u0000')
        val body = if (mode == WriteMode.Source) sourceText else serializeBlocks(blocks.map { it.block })
        append(body.trimEnd())
    }

    private fun toDocument(): PostDocument = PostDocument(
        path = path,
        sha = sha,
        title = title.trim(),
        date = PublishSchedule.immediateDate(date, blog.settings.engine),
        authors = authors.toList(),
        uuid = uuid,
        tags = tags.toList(),
        categories = categories.toList(),
        categoryKey = categoryKey,
        hadTagsKey = hadTags || tags.isNotEmpty(),
        hadCategoriesKey = hadCategories || categories.isNotEmpty(),
        series = series.trim().ifBlank { null },
        seriesIndex = seriesIndexText.trim().toIntOrNull(),
        pinned = pinned,
        aplayer = aplayer,
        top = top,
        sticky = stickyText.toIntOrNull(),
        abbrlink = abbrlink,
        extras = if (extrasText == extras.joinToString("\n")) extras else FrontMatterCodec.extrasFromText(extrasText),
        slug = slug.trim(),
        blocks = blocks.map { it.block },
    )

    private suspend fun cancelPendingPersist() {
        val job = saveJob
        saveJob = null
        job?.cancelAndJoin()
    }

    private fun launchPersist(syncBeforeWrite: Boolean) {
        if (discarded) return
        val previous = saveJob
        previous?.cancel()
        saveJob = viewModelScope.launch {
            previous?.join()
            delay(500)
            if (discarded) return@launch
            if (syncBeforeWrite) syncSource()
            persistLock.withLock {
                currentCoroutineContext().ensureActive()
                persistCurrent()
            }
        }
    }

    private suspend fun persistCurrent() {
        // 调用方已持有 persistLock。丢弃在释放锁之前置终态，排队中的保存在这里停下来。
        if (discarded) return
        // 在主线程一次性拍快照，再切到 IO，避免标题与正文来自不同时刻。
        val document = toDocument()
        val privateTitle = title.trim()
        val markdown = if (privateDraft != null) manuscriptMarkdown() else null
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (privateDraft != null) {
                privateDraft.save(privateTitle, checkNotNull(markdown))
            } else {
                drafts.save(draftKey, document)
            }
        }
        fromLocal = true
    }

    private fun scheduleSave() {
        launchPersist(syncBeforeWrite = true)
    }

    private fun parsingMdx(): Boolean =
        path?.substringAfterLast('/')?.endsWith(".mdx", ignoreCase = true) == true

    private fun syncSource(mdx: Boolean = parsingMdx()) {
        if (mode != WriteMode.Source) return
        val parsed = withPending(parseBlocks(sourceText, mdx).ifEmpty { listOf(Block.Paragraph("")) }, pendingImages())
        blocks.clear()
        parsed.forEach { blocks += EditorBlock(nextId(), it) }
    }

    private fun pendingImages(): List<Block.Image> =
        blocks.map { it.block }.filterIsInstance<Block.Image>().filter { !it.pendingFile.isNullOrBlank() }

    /** 源码里解析出来的图片按文件名接回还没上传的本地文件。 */
    private fun withPending(parsed: List<Block>, pending: List<Block.Image>): List<Block> = parsed.map { block ->
        if (block is Block.Image) {
            val match = pending.find { it.src.substringAfterLast('/') == block.src.substringAfterLast('/') }
            if (match != null) block.copy(pendingFile = match.pendingFile, alt = block.alt.ifBlank { match.alt }) else block
        } else {
            block
        }
    }

    private fun insertSource(snippet: String) {
        val start = sourceSelectionStart.coerceIn(0, sourceText.length)
        val end = sourceSelectionEnd.coerceIn(start, sourceText.length)
        sourceText = sourceText.substring(0, start) + snippet + sourceText.substring(end)
        sourceSelectionStart = start + snippet.length
        sourceSelectionEnd = sourceSelectionStart
        sourceRevision++
        scheduleSave()
    }

    private fun headingOnLine(text: String, cursor: Int, level: Int): String {
        val safeCursor = cursor.coerceIn(0, text.length)
        val start = text.lastIndexOf('\n', (safeCursor - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val end = text.indexOf('\n', safeCursor).let { if (it < 0) text.length else it }
        val body = text.substring(start, end).replace(Regex("^#{1,6}\\s+"), "")
        return text.substring(0, start) + "#".repeat(level) + " " + body + text.substring(end)
    }

    private fun nextId() = ids++

    private fun indexOf(id: Long?) = blocks.indexOfFirst { it.id == id }

    private fun textOf(block: Block, item: Int): String? = when (block) {
        is Block.Paragraph -> block.text
        is Block.Heading -> block.text
        is Block.Quote -> block.text
        is Block.BulletList -> block.items.getOrElse(item) { "" }
        is Block.OrderedList -> block.items.getOrElse(item) { "" }
        is Block.Table -> TableEdit.cellText(block, item)
        else -> null
    }

    private fun withText(block: Block, item: Int, text: String): Block = when (block) {
        is Block.Paragraph -> block.copy(text = text)
        is Block.Heading -> block.copy(text = text)
        is Block.Quote -> block.copy(text = text)
        is Block.BulletList -> block.copy(items = block.items.replaceAt(item, text))
        is Block.OrderedList -> block.copy(items = block.items.replaceAt(item, text))
        is Block.Table -> TableEdit.withCellText(block, item, text)
        else -> block
    }

    private fun replacePlain(block: Block, text: String): Block = when (block) {
        is Block.Code -> block.copy(code = text)
        is Block.Math -> block.copy(latex = text)
        is Block.Raw -> block.copy(text = text)
        is Block.Quote -> block.copy(text = text)
        else -> block
    }

    private fun plain(block: Block): String = when (block) {
        is Block.Paragraph -> block.text
        is Block.Heading -> block.text
        is Block.Quote -> block.text
        is Block.BulletList -> block.items.joinToString("\n")
        is Block.OrderedList -> block.items.joinToString("\n")
        is Block.Code -> block.code
        is Block.Math -> block.latex
        is Block.Raw -> block.text
        else -> ""
    }

    private fun <T> List<T>.replaceAt(index: Int, value: T): List<T> {
        val copy = toMutableList()
        while (copy.size <= index) {
            @Suppress("UNCHECKED_CAST")
            copy += "" as T
        }
        copy[index] = value
        return copy
    }

    private fun insertedNewline(old: String, proposed: String): Int? {
        if (proposed.length != old.length + 1) return null
        val prefix = old.zip(proposed).takeWhile { it.first == it.second }.count()
        if (prefix >= proposed.length || proposed[prefix] != '\n') return null
        return if (proposed.removeRange(prefix, prefix + 1) == old) prefix else null
    }
}

class EditorViewModelFactory(
    private val blog: BlogService,
    private val drafts: DraftStore,
    private val draftKey: String,
    private val remotePath: String?,
    private val privateDraft: PrivateManuscriptBinding? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        EditorViewModel(blog, drafts, draftKey, remotePath, privateDraft) as T
}
