package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.core.model.SiteEngine
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 已排期和已到时间的文章。已排期按上线时间从早到晚。 */
data class ScheduleSplit(
    val scheduled: List<PostSummary>,
    val published: List<PostSummary>,
)

/**
 * 定时发布只认北京时间。应用不跑云端排期，到点重新构建靠用户仓库里自己的 Actions。
 * 工作流模板放在应用项目里，不会自动提交到博客仓库。
 */
object PublishSchedule {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    const val WORKFLOW_PATH = ".github/workflows/mobwriter-schedule.yml"
    const val HEXO_TEMPLATE = "deploy/schedule.yml"
    const val ASTRO_TEMPLATE = "deploy/schedule-astro.yml"

    private val hexoDateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val hexoDateMinute = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val isoDateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    fun now(): ZonedDateTime = ZonedDateTime.now(zone)

    /** 空字符串、无法识别的文本返回 null。没有时区的时间按北京时间理解。 */
    fun parse(raw: String): ZonedDateTime? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        parseOffset(text)?.let { return it }
        val local = runCatching { LocalDateTime.parse(text, hexoDateTime) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(text, hexoDateMinute) }.getOrNull()
        if (local != null) return local.atZone(zone)
        val day = runCatching { LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull() ?: return null
        return day.atStartOfDay(zone)
    }

    /** 严格晚于 [now] 才算已排期。当前这一秒的自动时间不算。 */
    fun isFuture(raw: String, now: ZonedDateTime = ZonedDateTime.now(zone)): Boolean {
        val parsed = parse(raw) ?: return false
        return parsed.isAfter(now.withZoneSameInstant(zone))
    }

    fun format(time: ZonedDateTime, engine: SiteEngine): String {
        val shanghai = time.withZoneSameInstant(zone).withNano(0)
        return if (engine == SiteEngine.Astro) shanghai.format(isoDateTime) else shanghai.toLocalDateTime().format(hexoDateTime)
    }

    /** 留空则写成现在的北京时间；填了就原样保留，立即发布不会改掉它。 */
    fun immediateDate(edited: String, engine: SiteEngine, now: ZonedDateTime = ZonedDateTime.now(zone)): String {
        val trimmed = edited.trim()
        if (trimmed.isEmpty()) return format(now, engine)
        return trimmed
    }

    fun display(time: ZonedDateTime): String {
        val local = time.withZoneSameInstant(zone)
        return "%d年%d月%d日 %02d:%02d（北京时间）".format(
            local.year,
            local.monthValue,
            local.dayOfMonth,
            local.hour,
            local.minute,
        )
    }

    fun display(raw: String): String = parse(raw)?.let(::display) ?: raw.trim()

    /** 日期 `yyyy-MM-dd`，时间 `HH:mm`，都按北京时间。 */
    fun fromFields(date: String, time: String): ZonedDateTime? {
        val day = runCatching { LocalDate.parse(date.trim()) }.getOrNull() ?: return null
        val parts = time.trim().split(':')
        if (parts.size !in 2..3) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        val second = parts.getOrNull(2)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return day.atTime(hour, minute, second).atZone(zone)
    }

    fun fieldsOf(raw: String): Pair<String, String>? {
        val time = parse(raw) ?: return null
        val local = time.withZoneSameInstant(zone)
        return local.toLocalDate().toString() to "%02d:%02d".format(local.hour, local.minute)
    }

    fun suggestedFields(now: ZonedDateTime = ZonedDateTime.now(zone)): Pair<String, String> {
        val local = now.withZoneSameInstant(zone).plusDays(1)
        return local.toLocalDate().toString() to "09:00"
    }

    fun split(posts: List<PostSummary>, now: ZonedDateTime = ZonedDateTime.now(zone)): ScheduleSplit {
        val (scheduled, published) = posts.partition { isFuture(it.date, now) }
        return ScheduleSplit(scheduled.sortedBy { parse(it.date) }, published)
    }

    fun templatePath(engine: SiteEngine): String =
        if (engine == SiteEngine.Astro) ASTRO_TEMPLATE else HEXO_TEMPLATE

    /**
     * 确认框正文。站点必须在构建时跳过未来日期，再到点用用户自己的 Actions 重建；
     * 应用没有云端排期，不能保证公开站点会在所选时间出现这篇文章。
     */
    fun confirmation(whenLabel: String, engine: SiteEngine, workflowInstalled: Boolean): String = buildString {
        append("文章会在确认后写入文章目录，Front-matter 使用")
        append(whenLabel)
        append("。")
        append(when (engine) {
            SiteEngine.Hexo -> "站点生成时需要跳过未来日期的文章（Hexo 请把 future 设为 false），再由你自己的 GitHub Actions 到点重新构建；否则文章可能一提交就出现在站点上。"
            SiteEngine.Astro -> "站点生成时需要跳过未来日期的文章（Astro 请在构建时排除），再由你自己的 GitHub Actions 到点重新构建；否则文章可能一提交就出现在站点上。"
        })
        append("墨哺没有云端排期服务，不能单独保证文章会在所选时间出现在公开站点上。")
        if (!workflowInstalled) append(missingWorkflowExplanation(engine))
    }

    fun missingWorkflowExplanation(engine: SiteEngine): String {
        val template = templatePath(engine)
        return "仓库里还没有安装定时重新构建的工作流。可选模板在应用项目的 $template，只使用 GitHub Secrets 占位，不会自动提交到你的博客仓库。未安装时，到点不会自动重新构建。"
    }

    fun publishNowConfirmation(): String =
        "将离开排期，把日期改成现在的北京时间并立刻提交。这是另一次确认；取消则继续按原定时间排期。"

    fun cancelConfirmation(): String =
        "取消排期后，文章会移回草稿，不会上线。这样可以避免一取消就出现在站点上。"

    private fun parseOffset(text: String): ZonedDateTime? {
        runCatching { OffsetDateTime.parse(text) }.getOrNull()?.let { return it.atZoneSameInstant(zone).withNano(0) }
        return runCatching { ZonedDateTime.parse(text).withZoneSameInstant(zone).withNano(0) }.getOrNull()
    }
}
