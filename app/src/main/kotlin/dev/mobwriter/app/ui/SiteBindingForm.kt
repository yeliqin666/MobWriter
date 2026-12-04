package dev.mobwriter.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import dev.mobwriter.app.core.blog.verifyHosting
import dev.mobwriter.app.core.blog.PublishedSite
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.OkHttpTransport
import dev.mobwriter.app.core.model.BlogSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable
internal fun SiteBindingForm(
    initial: BlogSettings,
    title: String,
    onClose: (() -> Unit)?,
    onSave: (BlogSettings) -> Unit,
    onManual: () -> Unit,
    onImportWeb: ((String) -> Unit)? = null,
    onGitHubRepos: (() -> Unit)? = null,
) {
    var address by remember { mutableStateOf(initial.siteUrl) }
    var token by remember { mutableStateOf("") }
    var discovered by remember(address) { mutableStateOf<PublishedSite?>(null) }
    var error by remember(address, token) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    InkPage(title, onBack = onClose) {
        if (onGitHubRepos != null || onImportWeb != null) {
            item {
                InkGroup("推荐连接方式") {
                    onGitHubRepos?.let { pickRepo ->
                        ArrowPreference(
                            title = "从已绑定的 GitHub 选择仓库",
                            summary = "自动识别 Hexo / Astro 目录，免填令牌",
                            onClick = pickRepo,
                        )
                    }
                    onImportWeb?.let { importWeb ->
                        ArrowPreference(
                            title = "免插件从博客网址导入文章",
                            summary = "支持 github.io、Vercel 及个人博客，直接转成 Markdown 编辑",
                            onClick = { importWeb(address) },
                        )
                    }
                }
            }
        }
        item {
            InkGroup("通过 MobWriter 插件清单绑定") {
                InkField(address, { if (!busy) address = it }, "博客网址", supporting = "仅适用于已安装 MobWriter 构建插件并生成 site.json 的站点。")
                val site = discovered
                if (site == null) {
                    ArrowPreference(title = if (busy) "正在读取博客…" else "读取博客", onClick = {
                        if (!busy && address.isNotBlank()) scope.launch {
                            busy = true
                            try {
                                val client = GitHubClient(OkHttpTransport(), "")
                                discovered = withContext(Dispatchers.IO) { PublishedSite.read(address, client::readPublicFile) }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                val raw = e.localizedMessage.orEmpty()
                                error = if ("404" in raw) "该站点未安装 MobWriter 同步插件，请使用上方「免插件从博客网址导入文章」或「从 GitHub 选择仓库」。" else raw.ifBlank { "读不到站点清单，请确认已启用插件。" }
                            }
                            finally { busy = false }
                        }
                    })
                } else {
                    val target = site.hosting
                    val destination = when (target?.provider) {
                        "vercel" -> "Vercel · ${target.project}"
                        "cloudflare" -> "Cloudflare Pages · ${target.project}"
                        "webdav" -> "WebDAV · ${PublishedSite.siteRoot(address).host}"
                        else -> "${site.repository} · ${site.branch}"
                    }
                    Text("${site.engine} · $destination", color = Ink)
                    val saved = initial.token.takeIf { initial.siteUrl == PublishedSite.siteRoot(address).toString() && initial.hosting == target }.orEmpty()
                    val label = when (target?.provider) {
                        "vercel" -> "Vercel 令牌"
                        "cloudflare" -> "Cloudflare Pages 令牌"
                        "webdav" -> "服务器用户名:应用密码，或访问令牌"
                        else -> "GitHub 令牌"
                    }
                    InkField(token, { token = it }, label,
                        supporting = if (saved.isEmpty()) "使用对此项目有内容读写权限的令牌。" else "已保存，留空则保持不变",
                        visualTransformation = PasswordVisualTransformation())
                    ArrowPreference(title = if (busy) "正在验证…" else "绑定博客", onClick = {
                        val secret = token.trim().ifBlank { saved }
                        if (!busy && secret.isNotBlank()) scope.launch {
                            busy = true
                            try {
                                val settings = site.settings(address, secret).copy(
                                    imageCompress = initial.imageCompress,
                                    imageHost = initial.imageHost,
                                )
                                withContext(Dispatchers.IO) {
                                    verifyHosting(settings, GitHubClient(OkHttpTransport(), secret))
                                }
                                onSave(settings)
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.localizedMessage ?: "绑定失败" }
                            finally { busy = false }
                        }
                    })
                }
                if (error.isNotBlank()) Text(error, color = Cinnabar)
            }
            ArrowPreference(title = "手动填写仓库", summary = "自行填写仓库名、分支与 GitHub 令牌", onClick = onManual)
        }
    }
}
