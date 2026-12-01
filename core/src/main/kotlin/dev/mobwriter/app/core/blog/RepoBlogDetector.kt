package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.RemoteEntry
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageMode
import dev.mobwriter.app.core.model.SiteDefaults
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.core.sync.GitHubRepository

sealed interface DetectedBlog {
    data class Source(val settings: BlogSettings, val summary: String) : DetectedBlog
    data class PublishedPages(val siteUrl: String, val owner: String, val repo: String, val defaultBranch: String) : DetectedBlog
    data class ManualRequired(val owner: String, val repo: String, val defaultBranch: String) : DetectedBlog
}

object RepoBlogDetector {
    private val preferredSourceBranches = listOf("source", "hexo", "astro", "src", "blog", "content", "main", "master")
    private val astroConfigFiles = setOf("astro.config.mjs", "astro.config.ts", "astro.config.mts", "astro.config.cjs")
    private val astroPostCandidates = listOf("src/content/blog", "src/content/posts", "src/content/post", "src/content/articles", "src/pages/posts")
    private val astroAssetCandidates = listOf("src/assets/imgs", "src/assets/images", "src/assets")
    private val preferredWorkflows = listOf("deploy.yml", "deploy.yaml", "publish.yml", "publish.yaml", "pages.yml", "pages.yaml")

    fun detect(github: GitHubClient, repo: GitHubRepository, token: String): DetectedBlog {
        val defaultBranch = repo.defaultBranch.ifBlank { "main" }
        val defaultRoot = listDir(github, repo.owner, repo.name, "", defaultBranch)
        detectOnBranch(github, repo, defaultBranch, defaultRoot, token)?.let { return it }

        val branches = runCatching { github.listBranches(repo.owner, repo.name) }.getOrDefault(emptyList())
        val extraBranches = preferredSourceBranches
            .filter { candidate -> branches.any { it.equals(candidate, ignoreCase = true) } }
            .map { candidate -> branches.first { it.equals(candidate, ignoreCase = true) } }
            .filterNot { it == defaultBranch }
            .take(4)

        for (branch in extraBranches) {
            val root = listDir(github, repo.owner, repo.name, "", branch)
            detectOnBranch(github, repo, branch, root, token)?.let { return it }
        }

        val siteUrl = resolvePublishedUrl(github, repo, defaultBranch, defaultRoot)
        if (siteUrl != null) {
            return DetectedBlog.PublishedPages(siteUrl, repo.owner, repo.name, defaultBranch)
        }
        return DetectedBlog.ManualRequired(repo.owner, repo.name, defaultBranch)
    }

    private fun detectOnBranch(
        github: GitHubClient,
        repo: GitHubRepository,
        branch: String,
        root: List<RemoteEntry>,
        token: String,
    ): DetectedBlog.Source? {
        if (root.isEmpty()) return null
        val rootNames = root.map { it.name.lowercase() }.toSet()
        val rootDirs = root.filter { it.type == "dir" }.map { it.name.lowercase() }.toSet()

        if (rootDirs.contains("source")) {
            val sourceEntries = listDir(github, repo.owner, repo.name, "source", branch)
            if (sourceEntries.any { it.type == "dir" && it.name == "_posts" }) {
                val imageMode = if (sourceEntries.any { it.type == "dir" && it.name == "images" }) {
                    ImageMode.SourceImages
                } else {
                    ImageMode.PostFolder
                }
                val workflow = detectWorkflow(github, repo.owner, repo.name, branch, rootDirs)
                val settings = BlogSettings(
                    owner = repo.owner,
                    repo = repo.name,
                    branch = branch,
                    postsPath = "source/_posts",
                    engine = SiteEngine.Hexo,
                    imageMode = imageMode,
                    autoBuild = workflow.isNotBlank(),
                    workflow = workflow.ifBlank { "publish.yml" },
                    token = token,
                    authProvider = "github",
                )
                return DetectedBlog.Source(settings, "Hexo · source/_posts")
            }
        }

        val hasAstroConfig = rootNames.any { it in astroConfigFiles }
        val srcEntries = if (rootDirs.contains("src")) listDir(github, repo.owner, repo.name, "src", branch) else emptyList()
        val hasSrcContent = srcEntries.any { it.type == "dir" && it.name == "content" }
        if (hasAstroConfig || hasSrcContent) {
            val postsPath = findAstroPostsPath(github, repo.owner, repo.name, branch, hasSrcContent)
            if (postsPath != null) {
                val assetsDir = findAstroAssetsDir(github, repo.owner, repo.name, branch, srcEntries)
                val workflow = detectWorkflow(github, repo.owner, repo.name, branch, rootDirs)
                val settings = BlogSettings(
                    owner = repo.owner,
                    repo = repo.name,
                    branch = branch,
                    postsPath = postsPath,
                    engine = SiteEngine.Astro,
                    imageMode = ImageMode.Assets,
                    assetsDirectory = assetsDir,
                    autoBuild = workflow.isNotBlank(),
                    workflow = workflow.ifBlank { "publish.yml" },
                    token = token,
                    authProvider = "github",
                )
                return DetectedBlog.Source(settings, "Astro · $postsPath")
            }
        }

        return null
    }

    private fun findAstroPostsPath(
        github: GitHubClient,
        owner: String,
        repo: String,
        branch: String,
        hasSrcContent: Boolean,
    ): String? {
        for (candidate in astroPostCandidates) {
            val entries = listDir(github, owner, repo, candidate, branch)
            if (entries.isNotEmpty()) return candidate
        }
        if (!hasSrcContent) return null
        val contentDirs = listDir(github, owner, repo, "src/content", branch).filter { it.type == "dir" }
        for (dir in contentDirs) {
            val entries = listDir(github, owner, repo, dir.path, branch)
            if (entries.any { it.type == "file" && (it.name.endsWith(".md") || it.name.endsWith(".mdx")) }) {
                return dir.path
            }
        }
        return contentDirs.firstOrNull()?.path
    }

    private fun findAstroAssetsDir(
        github: GitHubClient,
        owner: String,
        repo: String,
        branch: String,
        srcEntries: List<RemoteEntry>,
    ): String {
        if (srcEntries.none { it.type == "dir" && it.name == "assets" }) return SiteDefaults.ASTRO_ASSETS
        for (candidate in astroAssetCandidates) {
            if (listDir(github, owner, repo, candidate, branch).isNotEmpty()) return candidate
        }
        return SiteDefaults.ASTRO_ASSETS
    }

    private fun detectWorkflow(
        github: GitHubClient,
        owner: String,
        repo: String,
        branch: String,
        rootDirs: Set<String>,
    ): String {
        if (!rootDirs.contains(".github")) return ""
        val workflows = listDir(github, owner, repo, ".github/workflows", branch)
            .filter { it.type == "file" && (it.name.endsWith(".yml") || it.name.endsWith(".yaml")) }
            .map { it.name }
        if (workflows.isEmpty()) return ""
        return preferredWorkflows.firstOrNull { pref -> workflows.any { it.equals(pref, ignoreCase = true) } }
            ?.let { pref -> workflows.first { it.equals(pref, ignoreCase = true) } }
            ?: workflows.first()
    }

    private fun resolvePublishedUrl(
        github: GitHubClient,
        repo: GitHubRepository,
        branch: String,
        root: List<RemoteEntry>,
    ): String? {
        val hasCname = root.any { it.type == "file" && it.name.equals("CNAME", ignoreCase = true) }
        val hasIndexHtml = root.any { it.type == "file" && it.name.equals("index.html", ignoreCase = true) }
        if (hasCname) {
            val cname = runCatching {
                github.readText(repo.owner, repo.name, "CNAME", branch).first
                    .lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            }.getOrNull()
            if (!cname.isNullOrBlank() && cname.contains('.') && !cname.contains(' ')) {
                return "https://${cname.removePrefix("https://").removePrefix("http://").trimEnd('/')}/"
            }
        }
        val homepage = repo.homepage.trim()
        if (homepage.startsWith("https://") || homepage.startsWith("http://")) {
            return homepage.trimEnd('/') + "/"
        }
        if (repo.name.endsWith(".github.io", ignoreCase = true)) {
            return "https://${repo.name.lowercase()}/"
        }
        if (repo.hasPages || hasIndexHtml) {
            return "https://${repo.owner.lowercase()}.github.io/${repo.name}/"
        }
        return null
    }

    private fun listDir(github: GitHubClient, owner: String, repo: String, path: String, branch: String): List<RemoteEntry> =
        runCatching { github.listDirectory(owner, repo, path, branch) }.getOrDefault(emptyList())
}
