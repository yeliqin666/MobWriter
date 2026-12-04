package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.github.OkHttpTransport
import dev.mobwriter.app.core.markdown.FrontMatterCodec
import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.BuildStatus
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.searchText
import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.core.model.PublishReport
import dev.mobwriter.app.core.model.SiteDefaults
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.core.net.PublicUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.io.File

data class BlogProfile(
    val author: String = "",
    val avatar: ByteArray? = null,
    val avatarMissing: Boolean = false,
)

class BlogService(
    private val github: GitHubClient,
    val settings: BlogSettings,
    private val readLocal: (String) -> ByteArray = { File(it).readBytes() },
    private val uploads: HttpTransport? = null,
    private val clock: java.time.Clock = java.time.Clock.systemUTC(),
) {
    private fun publishedSite(): PublishedSite {
        val site = PublishedSite.read(settings.siteUrl, github::readPublicFile)
        if (site.hosting != settings.hosting || (site.hosting == null && site.repository != "${settings.owner}/${settings.repo}") || site.branch != settings.branch ||
            site.outputDirectory != settings.outputDirectory || site.postsPath != settings.postsPath || site.engine != settings.engine) {
            throw BlogException("博客的发布位置已更换，请到「账户信息」重新绑定。")
        }
        return site
    }

    /**
     * 列出文章（递归扫描子目录）。[known] 是上次的结果：目录里 sha 没变的文章直接沿用，只下载新增和改过的，
     * 平常刷新尽量减少目录请求。
     */
    fun listPosts(known: List<PostSummary> = emptyList()): List<PostSummary> = runBlocking {
        if (settings.siteUrl.isNotBlank()) return@runBlocking publishedSite().posts.map { it.summary() }.sortedByDescending { it.date }
        val entries = collectMarkdownEntries(settings.postsPath)
        val cached = known.associateBy { it.path }
        coroutineScope {
            entries.map { entry ->
                async(Dispatchers.IO) {
                    cached[entry.path]?.takeIf { it.sha == entry.sha && entry.sha.isNotBlank() }?.let { return@async it }
                    val result = runCatching { summaryOf(entry.path, entry.sha) }
                    val failure = result.exceptionOrNull()
                    // 只有真正解析不出内容才标记损坏；网络/服务端临时错误不缓存为 broken，下次刷新可重试。
                    val broken = failure != null && failure !is BlogException
                    result.getOrElse {
                        PostSummary(entry.path, entry.sha, HexoPaths.stripMarkdownExtension(entry.name), "", emptyList(), emptyList(), broken = broken)
                    }
                }
            }.awaitAll()
        }.sortedByDescending { it.date }
    }

    private suspend fun collectMarkdownEntries(rootPath: String): List<dev.mobwriter.app.core.github.RemoteEntry> {
        val normalizedRoot = rootPath.trim().trim('/')
        val topEntries = github.listDirectory(settings.owner, settings.repo, normalizedRoot, settings.branch)
        val hasDirs = topEntries.any { it.type == "dir" }
        if (hasDirs) {
            val tree = runCatching { github.listTreePaths(settings.owner, settings.repo, settings.branch) }.getOrNull()
            if (tree != null) {
                val prefix = if (normalizedRoot.isEmpty()) "" else "$normalizedRoot/"
                val matched = tree.filter { entry ->
                    (prefix.isEmpty() || entry.path.startsWith(prefix)) && isMarkdownFile(entry.name)
                }
                if (matched.isNotEmpty()) return matched
            }
        }
        val collected = topEntries.filter { it.type == "file" && isMarkdownFile(it.name) }.toMutableList()
        if (!hasDirs) return collected

        suspend fun walk(dirs: List<dev.mobwriter.app.core.github.RemoteEntry>, depth: Int) {
            if (dirs.isEmpty() || depth > 5) return
            val children = coroutineScope {
                dirs.map { dir ->
                    async(Dispatchers.IO) {
                        runCatching { github.listDirectory(settings.owner, settings.repo, dir.path, settings.branch) }.getOrDefault(emptyList())
                    }
                }.awaitAll()
            }.flatten()
            collected += children.filter { it.type == "file" && isMarkdownFile(it.name) }
            walk(children.filter { it.type == "dir" }, depth + 1)
        }
        walk(topEntries.filter { it.type == "dir" }, 1)
        return collected
    }

    private fun isMarkdownFile(name: String): Boolean {
        if (name.endsWith(".mdx", ignoreCase = true)) return settings.engine == SiteEngine.Astro
        return name.endsWith(".md", ignoreCase = true)
    }

    fun load(path: String): PostDocument {
        if (settings.siteUrl.isNotBlank() && path.startsWith(settings.postsPath + "/")) {
            val post = publishedSite().posts.firstOrNull { it.path == path } ?: throw BlogException("这篇文章已移走。")
            if (post.markdown) {
                val snapshot = PublishedSite.siteRoot(settings.siteUrl).resolve("mobwriter/markdown/${post.sha}.md")
                val bytes = github.readPublicFile(snapshot.toString())
                val hash = java.security.MessageDigest.getInstance("SHA-1").apply {
                    update("blob ${bytes.size}\u0000".encodeToByteArray())
                }.digest(bytes).joinToString("") { "%02x".format(it) }
                if (hash != post.sha) throw BlogException("博客正在部署，请稍后刷新。")
                return PostCodec.parse(bytes.decodeToString(), path, post.sha)
            }
            val url = requireNotNull(PublishedSite.articleUrl(PublishedSite.siteRoot(settings.siteUrl), post.url)).toString()
            val blocks = ArticleHtml.blocks(github.readPublicFile(url).decodeToString(), url)
            if (settings.outputDirectory != null) return PostDocument(
                path = path, sha = post.sha, blocks = blocks, title = post.title, date = post.date, tags = post.tags,
                categories = post.categories, series = post.series, seriesIndex = post.seriesIndex,
            )
            // Keep theme-specific front matter, including fields the editor does not know.
            val source = try {
                github.readText(settings.owner, settings.repo, path, settings.branch)
            } catch (e: BlogException) {
                if (e.code != 404) throw e
                null
            }
            val metadata = source?.first?.let { FrontMatterCodec.parse(it).first } ?: PostDocument()
            return metadata.copy(path = path, sha = source?.second, blocks = blocks, title = post.title, date = post.date,
                tags = post.tags, categories = post.categories, series = post.series, seriesIndex = post.seriesIndex)
        }
        val (text, sha) = github.readText(settings.owner, settings.repo, path, settings.branch)
        return PostCodec.parse(text, path, sha)
    }

    fun loadImage(repoPath: String): ByteArray {
        if (PublicUrls.cleartextBlocked(repoPath)) {
            throw BlogException("图片需使用 HTTPS。明文 HTTP 无法加载。")
        }
        return if (repoPath.startsWith("https://") || repoPath.startsWith("http://")) github.readPublicBytes(repoPath)
        else github.readBytes(settings.owner, settings.repo, repoPath, settings.branch)
    }

    /**
     * 读取当前博客的作者名，以及主题正在使用的头像。
     * 先找仓库 `source` 和主题 `source` 里的文件，再请求公开地址。配置里没有头像时 [BlogProfile.avatarMissing] 为 true。
     */
    fun loadProfile(): BlogProfile {
        if (settings.token.isBlank() || settings.owner.isBlank() || settings.repo.isBlank()) {
            return BlogProfile(avatarMissing = true)
        }
        return runCatching { readProfile() }.getOrDefault(BlogProfile())
    }

    fun loadAvatar(): ByteArray? = loadProfile().avatar

    private fun readProfile(): BlogProfile {
        if (settings.engine == SiteEngine.Astro) return BlogProfile(avatarMissing = true)
        val siteYaml = readOptionalText("_config.yml") ?: return BlogProfile()
        val author = HexoAvatar.parseAuthor(siteYaml)
        val site = HexoAvatar.parseSite(siteYaml)
        if (!HexoAvatar.isThemeName(site.theme)) return BlogProfile(author = author, avatarMissing = true)
        val avatar = HexoAvatar.chooseAvatar(
            readOptionalText("_config.${site.theme}.yml"),
            readOptionalText("themes/${site.theme}/_config.yml"),
        ) ?: return BlogProfile(author = author, avatarMissing = true)
        val resolved = HexoAvatar.resolve(site, avatar) ?: return BlogProfile(author = author, avatarMissing = true)
        resolved.sourcePath?.let { path -> readOptionalBytes(path)?.let { return BlogProfile(author, it, avatarMissing = false) } }
        resolved.themeSourcePath?.let { path -> readOptionalBytes(path)?.let { return BlogProfile(author, it, avatarMissing = false) } }
        if (PublicUrls.cleartextBlocked(resolved.publicUrl)) {
            return BlogProfile(author = author, avatarMissing = false)
        }
        if (resolved.publicUrl.startsWith("https://") || resolved.publicUrl.startsWith("http://")) {
            val bytes = runCatching { github.readPublicBytes(resolved.publicUrl) }.getOrNull()
            if (bytes != null) return BlogProfile(author, bytes, avatarMissing = false)
        }
        return BlogProfile(author = author, avatarMissing = false)
    }

    private fun readOptionalText(path: String): String? =
        runCatching { github.readText(settings.owner, settings.repo, path, settings.branch).first }.getOrNull()

    private fun readOptionalBytes(path: String): ByteArray? =
        runCatching { github.readBytes(settings.owner, settings.repo, path, settings.branch) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }

    /**
     * 博客仓库里有没有可选的定时重建工作流。没有、或暂时读不到时返回 false 以外的结果由调用方解释。
     * 这里只查询，不会创建或提交工作流。
     */
    fun scheduleWorkflowInstalled(): Boolean? {
        if (settings.owner.isBlank() || settings.repo.isBlank()) return null
        return runCatching {
            github.fileExists(settings.owner, settings.repo, PublishSchedule.WORKFLOW_PATH, settings.branch)
        }.getOrNull()
    }

    /** 确认框要用的说明。工作流没装上时会带上模板位置。 */
    fun scheduleConfirmation(whenLabel: String): String =
        PublishSchedule.confirmation(whenLabel, settings.engine, scheduleWorkflowInstalled() == true)

    fun publish(
        document: PostDocument,
        asDraft: Boolean = false,
        retainOriginal: Boolean = false,
        asMdx: Boolean = false,
        scheduled: Boolean = false,
        cancelSchedule: Boolean = false,
    ): PublishReport {
        if (document.title.isBlank()) throw BlogException("先写标题。")
        if (scheduled) {
            if (settings.outputDirectory != null) throw BlogException("静态站点不能靠 Front-matter 定时发布。")
            if (!PublishSchedule.isFuture(document.date)) throw BlogException("定时发布要选一个将来的北京时间。")
        }
        if (settings.outputDirectory != null) {
            if (asDraft) throw BlogException("草稿保存在本机。")
            return StaticPublisher(github, settings, readLocal, uploads ?: defaultUploads, clock).publish(document)
        }
        val oldPath = document.path
        val oldSha = document.sha
        val directory = if (asDraft) HexoPaths.draftsDirectory(settings.postsPath) else settings.postsPath.trim().trim('/')
        val extension = savedExtension(document, asMdx)
        val fileName = HexoPaths.fileNameFor(document.title, document.slug, extension)
        val alreadyMdx = document.path?.substringAfterLast('/')?.endsWith(".mdx", ignoreCase = true) == true
        val replaceWithMdx = asMdx && extension == ".mdx" && !alreadyMdx
        val staying = !replaceWithMdx && oldPath != null && (oldPath.substringBeforeLast('/', "") == directory ||
            (!asDraft && settings.siteUrl.isNotBlank() && oldPath.startsWith("$directory/")))
        val preferred = HexoPaths.join(directory, fileName)
        val existingCopySha = if (asDraft && retainOriginal && !staying) shaOf(preferred) else null
        val path = when {
            staying -> oldPath
            existingCopySha != null -> preferred
            else -> uniquePath(directory, fileName)
        }
        val prepared = uploadImages(shapeForSite(document), path)
        val markdown = PostCodec.render(prepared.copy(path = path))
        val shaForWrite = when {
            staying -> oldSha
            existingCopySha != null -> existingCopySha
            else -> null
        }
        val message = when {
            cancelSchedule -> "取消排期：${document.title}"
            asDraft -> "草稿：${document.title}"
            scheduled && staying -> "改期：${document.title}"
            scheduled -> "排期：${document.title}"
            staying -> "更新：${document.title}"
            else -> "发布：${document.title}"
        }
        val sha = github.write(
            settings.owner,
            settings.repo,
            path,
            markdown.toByteArray(Charsets.UTF_8),
            message,
            settings.branch,
            shaForWrite,
        )
        if (!retainOriginal && oldPath != null && oldPath != path && !oldSha.isNullOrBlank()) {
            val removeMessage = if (cancelSchedule) "取消排期：${document.title}" else "移出草稿：${document.title}"
            runCatching {
                github.delete(settings.owner, settings.repo, oldPath, removeMessage, settings.branch, oldSha)
            }
        }
        val build = if (asDraft || !settings.autoBuild) {
            val skipped = if (!asDraft && settings.siteUrl.isNotBlank()) "已提交，等待托管平台部署。博客上线后刷新即可看到。" else if (asDraft) "已存成草稿，生成站点时不会带上它。" else "已写入仓库。自动构建已关闭。"
            BuildStatus.Skipped to skipped
        } else {
            dispatch()
        }
        // 定时发布只改文章。工作流模板由用户自己复制，这里不往博客仓库提交。
        val detail = if (scheduled) {
            val label = PublishSchedule.display(document.date).ifBlank { document.date }
            build.second + "\n" + scheduleConfirmation(label)
        } else {
            build.second
        }
        return PublishReport(path, sha, build.first, detail)
    }

    /** 改期：仍写在文章目录，Front-matter 换成新的将来时间。 */
    fun reschedule(document: PostDocument, date: String): PublishReport =
        publish(document.copy(date = date), scheduled = true)

    /**
     * 取消排期默认移回草稿目录，避免文章留在文章目录里被下一次构建带上线。
     */
    fun cancelSchedule(document: PostDocument): PublishReport {
        if (document.path.isNullOrBlank() || document.sha.isNullOrBlank()) {
            throw BlogException("这篇文章还没提交，不用取消排期。")
        }
        val report = publish(document, asDraft = true, retainOriginal = false, cancelSchedule = true)
        return report.copy(detail = "已取消排期，文章移回草稿，不会因此上线。")
    }

    /** 立即发布：写成给定时间（默认是现在），不再按未来日期排期。调用前要另行确认。 */
    fun publishNow(document: PostDocument, date: String = HexoPaths.timestamp(settings.engine)): PublishReport {
        if (PublishSchedule.isFuture(date)) throw BlogException("立即发布使用现在或过去的时间。")
        return publish(document.copy(date = date), scheduled = false)
    }

    private fun summaryOf(path: String, sha: String): PostSummary {
        val document = load(path)
        return PostSummary(
            path = path,
            sha = sha,
            title = document.title.ifBlank { HexoPaths.stripMarkdownExtension(path.substringAfterLast('/')) },
            date = document.date,
            tags = document.tags,
            categories = document.categories,
            series = document.series,
            seriesIndex = when (settings.engine) {
                SiteEngine.Astro -> document.seriesIndex
                SiteEngine.Hexo -> SeriesIndex.read(document, settings.seriesIndexKey)
            },
            plain = document.blocks.joinToString("\n") { it.searchText() },
        )
    }

    /**
     * Astro 把 series_index 当成正式字段，并要求专栏名已经写在专栏名单里。
     * Hexo 只有设置了主题序号字段时才补号，字段名不是 series_index 时写进其他字段。
     */
    private fun shapeForSite(document: PostDocument): PostDocument {
        val shaped = if (settings.engine == SiteEngine.Astro) astroDocument(document) else document
        val series = shaped.series?.trim().orEmpty()
        val missing = when (settings.engine) {
            SiteEngine.Astro -> series.isNotEmpty() && shaped.seriesIndex == null
            SiteEngine.Hexo -> series.isNotEmpty() && settings.seriesIndexKey.isNotBlank() &&
                SeriesIndex.read(shaped, settings.seriesIndexKey) == null
        }
        return if (missing) SeriesNumbers.apply(shaped, listPosts(), settings) else shaped
    }

    private fun astroDocument(document: PostDocument): PostDocument {
        val series = document.series?.trim().orEmpty()
        if (series.isNotEmpty()) {
            val file = HexoPaths.normalizeRepoPath(settings.seriesFile, SiteDefaults.SERIES_FILE)
            SeriesCatalog.requireKnown(series, readOptionalText(file), file)
        }
        return document.copy(
            uuid = document.uuid.ifBlank { java.util.UUID.randomUUID().toString() },
            aplayer = false,
            top = false,
            sticky = null,
            abbrlink = null,
            extras = document.extras.filterNot { FrontMatterCodec.topKey(it) in astroDropped },
        )
    }

    private fun uploadImages(document: PostDocument, markdownPath: String): PostDocument {
        if (ImageHosts.usesExternal(settings)) {
            return ImageUploader(github, settings, readLocal, uploads ?: defaultUploads, clock).place(document)
        }
        val blocks = document.blocks.map { block ->
            if (block !is Block.Image || block.pendingFile.isNullOrBlank()) block
            else {
                val fileName = block.pendingFile.substringAfterLast('/')
                val remote = HexoPaths.imageRemotePath(
                    settings.postsPath,
                    markdownPath,
                    fileName,
                    settings.imageMode,
                    settings.imageDirectory,
                    settings.assetsDirectory,
                )
                val bytes = readLocal(block.pendingFile)
                val existing = runCatching {
                    github.readText(settings.owner, settings.repo, remote, settings.branch).second
                }.getOrNull()
                github.write(settings.owner, settings.repo, remote, bytes, "配图：$fileName", settings.branch, existing)
                block.copy(
                    src = HexoPaths.imagePublicSrc(
                        markdownPath,
                        fileName,
                        settings.imageMode,
                        settings.imageDirectory,
                        settings.assetsDirectory,
                    ),
                    pendingFile = null,
                )
            }
        }
        return document.copy(blocks = blocks)
    }

    /**
     * 新建仍用 .md。Astro 上点「保存为 MDX」或已经打开的 .mdx 才用 .mdx。Hexo 只写 .md。
     */
    private fun savedExtension(document: PostDocument, asMdx: Boolean): String {
        if (settings.engine != SiteEngine.Astro) return ".md"
        val fileName = document.path?.substringAfterLast('/').orEmpty()
        return if (asMdx || fileName.endsWith(".mdx", ignoreCase = true)) ".mdx" else ".md"
    }

    /** 重名时保留原来的后缀：标题.mdx 变成 标题-2.mdx，而不是标题.mdx-2.md。 */
    private fun uniquePath(directory: String, fileName: String): String {
        var candidate = HexoPaths.join(directory, fileName)
        var number = 2
        val extension = HexoPaths.markdownExtension(fileName)
        val base = HexoPaths.stripMarkdownExtension(fileName)
        while (exists(candidate)) {
            candidate = HexoPaths.join(directory, "$base-$number$extension")
            number++
        }
        return candidate
    }

    private fun exists(path: String): Boolean = shaOf(path) != null

    private fun shaOf(path: String): String? = runCatching {
        github.readText(settings.owner, settings.repo, path, settings.branch).second
    }.getOrNull()

    private fun dispatch(): Pair<BuildStatus, String> {
        val code = github.dispatch(settings.owner, settings.repo, settings.workflow, settings.branch)
        return when (code) {
            204 -> BuildStatus.Started to startedDetail()
            404 -> BuildStatus.WorkflowMissing to missingWorkflowDetail()
            401, 403 -> BuildStatus.Failed to "文章已写入仓库，但令牌不能触发 Actions。"
            else -> BuildStatus.Failed to "文章已写入仓库，自动构建没有启动（$code）。"
        }
    }

    private fun startedDetail(): String = when (settings.engine) {
        SiteEngine.Hexo -> "文章已提交，站点开始按仓库里的 Hexo 配置构建。"
        SiteEngine.Astro -> "文章已提交，站点开始构建。"
    }

    private fun missingWorkflowDetail(): String = when (settings.engine) {
        SiteEngine.Hexo -> "文章已写入仓库。还没有自动构建工作流，站点要等下次在电脑上执行 hexo 部署后更新。模板在应用项目的 deploy/publish.yml。"
        SiteEngine.Astro -> "文章已写入仓库。还没有自动构建工作流，站点要等下次部署后更新。"
    }

    private companion object {
        val astroDropped = setOf("top", "aplayer", "sticky", "abbrlink", "mathjax", "updated")
        val defaultUploads by lazy { OkHttpTransport() }
    }
}
