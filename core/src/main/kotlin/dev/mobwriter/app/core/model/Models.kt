package dev.mobwriter.app.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class SiteEngine {
    /** 主题字段不统一：置顶用 top，系列序号的字段名由设置指定。 */
    Hexo,

    /** 专栏用 series 与 series_index，置顶用 pinned，图片用站内相对路径。 */
    Astro,
}

@Serializable
enum class ImageMode {
    /** 图片放进与文章同名的资源文件夹，正文只保留相对路径。 */
    PostFolder,

    /** 图片放进 source/ 下的目录，正文写成站点根路径，如 /images/文件名。 */
    SourceImages,

    /** 图片放进站点资源目录，正文写成从文章到该文件的相对路径。 */
    Assets,
}

/**
 * 插图压缩档位。声明顺序就是账户设置里的分段顺序。
 * 三档都走同一条「按最长边缩小，再编码有损 WebP」路径；重新编码会去掉定位和设备信息，旋转在编码前应用。
 * [Standard] 与原先固定的最长边 1920、质量 80 相同。
 */
@Serializable
enum class ImageCompressTier(val maxEdge: Int, val webpQuality: Int) {
    Clear(2560, 90),
    Standard(1920, 80),
    Compact(1280, 60),
}

object SiteDefaults {
    const val HEXO_IMAGES = "source/images"
    const val ASTRO_ASSETS = "src/assets/imgs"
    const val SERIES_FILE = "source/_data/series.yml"
}

/**
 * 新图片放进博客仓库，还是上传到用户自己填写的图床。
 * 默认 [ImageStore.Repository]，已有账号不选就不会改变原来的存放方式。
 */
@Serializable
enum class ImageStore {
    Repository,
    S3,
    GitHub,
}

/**
 * 图床由用户逐项填写。这里不保存任何服务商域名。
 * [accessKey] 和 [secretKey] 只应出现在加密存储里。
 */
@Serializable
data class ImageHostSettings(
    val store: ImageStore = ImageStore.Repository,
    /** S3 兼容接口的 HTTPS 根地址，不含存储桶。 */
    val endpoint: String = "",
    val region: String = "",
    val bucket: String = "",
    /** 对象键前缀。可留空。GitHub 图片仓库里也用它当目录。 */
    val objectPrefix: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
    /** 正文里使用的 HTTPS 前缀。对象键会接在末尾。 */
    val publicPrefix: String = "",
    val githubOwner: String = "",
    val githubRepo: String = "",
    val githubBranch: String = "main",
    /**
     * 只用于图片仓库的令牌。留空则用当前登录令牌。
     * 跟账号一起放在加密存储里。
     */
    val githubToken: String = "",
    /** 用户填写的公开地址模板。可用 {path}、{file}、{owner}、{repo}、{branch}。 */
    val publicTemplate: String = "",
)

@Serializable
data class HostingTarget(
    val provider: String,
    val project: String = "",
    val account: String = "",
)

@Serializable
data class BlogSettings(
    val owner: String = "",
    val repo: String = "",
    val branch: String = "main",
    val postsPath: String = "source/_posts",
    val engine: SiteEngine = SiteEngine.Hexo,
    val imageMode: ImageMode = ImageMode.PostFolder,
    /** SourceImages 模式下的仓库目录，须在 source/ 之下。 */
    val imageDirectory: String = SiteDefaults.HEXO_IMAGES,
    /** Assets 模式下的仓库目录。 */
    val assetsDirectory: String = SiteDefaults.ASTRO_ASSETS,
    /** 插图写入前的压缩档位。按站点保存，默认与原先的 1920 / WebP 80 相同。 */
    val imageCompress: ImageCompressTier = ImageCompressTier.Standard,
    /**
     * 新图片的存放位置。默认仍放进博客仓库。
     * 图床密钥跟这个账号一起放在手机的加密存储里，不进仓库。
     */
    val imageHost: ImageHostSettings = ImageHostSettings(),
    /**
     * Hexo 主题用来给系列排序的 Front-matter 字段名，如 series_index。
     * 留空则不自动编号。Astro 固定使用 series_index，不读这项。
     */
    val seriesIndexKey: String = "",
    /** Astro 专栏名单。文章里的 series 必须是其中的顶层键。 */
    val seriesFile: String = SiteDefaults.SERIES_FILE,
    val autoBuild: Boolean = true,
    val workflow: String = "publish.yml",
    val token: String = "",
    val siteUrl: String = "",
    val outputDirectory: String? = null,
    val hosting: HostingTarget? = null,
    val authProvider: String = "",
)

@Serializable
enum class Align { Left, Center, Right }

@Serializable
sealed interface Block {
    @Serializable
    @SerialName("p")
    data class Paragraph(val text: String) : Block

    @Serializable
    @SerialName("h")
    data class Heading(val level: Int, val text: String) : Block

    @Serializable
    @SerialName("q")
    data class Quote(val text: String, val alert: String? = null) : Block

    @Serializable
    @SerialName("ul")
    data class BulletList(val items: List<String>) : Block

    @Serializable
    @SerialName("ol")
    data class OrderedList(val items: List<String>) : Block

    @Serializable
    @SerialName("code")
    data class Code(val language: String = "", val code: String) : Block

    /** 独立公式块。latex 里只有公式本身，不包含 $$。 */
    @Serializable
    @SerialName("math")
    data class Math(val latex: String) : Block

    @Serializable
    @SerialName("img")
    data class Image(
        val alt: String,
        val src: String,
        val pendingFile: String? = null,
    ) : Block

    @Serializable
    @SerialName("table")
    data class Table(
        val header: List<String>,
        val aligns: List<Align>,
        val rows: List<List<String>>,
        /** 编辑时是否把第一行画成表头。写回时这一行始终还在，不会被丢掉。 */
        val headerRow: Boolean = true,
    ) : Block

    @Serializable
    @SerialName("rule")
    data class Rule(val mark: String = "---") : Block

    @Serializable
    @SerialName("raw")
    data class Raw(val text: String) : Block
}

/** 搜索用的纯文本。公式和分隔线不参与匹配。 */
fun Block.searchText(): String = when (this) {
    is Block.Paragraph -> text
    is Block.Heading -> text
    is Block.Quote -> text
    is Block.BulletList -> items.joinToString("\n")
    is Block.OrderedList -> items.joinToString("\n")
    is Block.Code -> code
    is Block.Image -> alt
    is Block.Table -> (header + rows.flatten()).joinToString(" ")
    is Block.Raw -> text
    is Block.Math, is Block.Rule -> ""
}

@Serializable
data class PostDocument(
    val path: String? = null,
    val sha: String? = null,
    val title: String = "",
    val date: String = "",
    /** 作者。一个人写成一行，多个人写成列表。 */
    val authors: List<String> = emptyList(),
    /** 文章稳定标识。Astro 新建时生成，已有的原样保留。 */
    val uuid: String = "",
    val tags: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val categoryKey: String? = null,
    val hadTagsKey: Boolean = false,
    val hadCategoriesKey: Boolean = false,
    val series: String? = null,
    /** 专栏阅读顺序。Astro 写入 series_index；Hexo 仅在序号字段就是 series_index 时使用。 */
    val seriesIndex: Int? = null,
    val aplayer: Boolean = false,
    val top: Boolean = false,
    /** Astro 的列表置顶。Hexo 仍用 [top]。 */
    val pinned: Boolean = false,
    val sticky: Int? = null,
    val abbrlink: String? = null,
    val extras: List<String> = emptyList(),
    val blocks: List<Block> = emptyList(),
    /** 新文章的文件名，不含扩展名。留空时按标题生成。 */
    val slug: String = "",
)

@Serializable
data class PostSummary(
    val path: String,
    val sha: String,
    val title: String,
    val date: String,
    val tags: List<String>,
    val categories: List<String>,
    val series: String? = null,
    val seriesIndex: Int? = null,
    /** 去掉标记后的正文，只给搜索预览用。 */
    val plain: String = "",
    /** 读取或解析失败时为 true；标题/日期等元信息可能回退成文件名。 */
    val broken: Boolean = false,
)

enum class BuildStatus { Started, Skipped, WorkflowMissing, Failed }

data class PublishReport(
    val path: String,
    val sha: String,
    val build: BuildStatus,
    val detail: String,
)

class BlogException(message: String, val code: Int? = null) : Exception(message)
