package dev.mobwriter.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mobwriter.app.core.blog.PublishSchedule
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.ZonedDateTime

/** 选择将来的北京时间。点「下一步」只进入确认，此时还不提交文章。 */
@Composable
internal fun SchedulePickSheet(
    title: String,
    initialDate: String,
    initialTime: String,
    onDismiss: () -> Unit,
    onNext: (String, String) -> Unit,
) {
    var date by remember { mutableStateOf(initialDate) }
    var time by remember { mutableStateOf(initialTime) }
    val parsed = PublishSchedule.fromFields(date, time)
    val future = parsed != null && parsed.isAfter(ZonedDateTime.now(PublishSchedule.zone))
    InkSheet(
        onDismiss = onDismiss,
        title = title,
        primary = "下一步",
        primaryEnabled = future,
        onPrimary = { onNext(date.trim(), time.trim()) },
    ) {
        Text(
            "选择将来的北京时间。文章要等你确认后才会提交。",
            color = Muted,
            style = MiuixTheme.textStyles.footnote1,
        )
        InkField(date, { date = it }, "日期", supporting = "例如 2026-12-06")
        InkField(time, { time = it }, "时间", supporting = "例如 09:30，24 小时制")
        if (parsed != null) {
            Text(PublishSchedule.display(parsed), color = Ink, style = MiuixTheme.textStyles.body2)
        }
        if (parsed != null && !future) {
            Text("要选一个将来的北京时间。", color = Cinnabar, style = MiuixTheme.textStyles.footnote1)
        }
        Spacer(Modifier.height(4.dp))
    }
}
