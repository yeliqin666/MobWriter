package dev.mobwriter.app.ui

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.data.DraftStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorPersistTest {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Test
    fun saveNowWaitsUntilTheDraftFileIsWritten() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val drafts = DraftStore(context, "persist-now")
        val vm = EditorViewModel(blog(), drafts, "k-now", null)
        pumpUntil { !vm.loading }
        vm.title = "立刻保存"
        val done = CompletableDeferred<Unit>()
        main.launch {
            vm.saveNow()
            done.complete(Unit)
        }
        pumpUntil { done.isCompleted }
        assertEquals("立刻保存", drafts.load("k-now")?.document?.title)
    }

    @Test
    fun discardIsNotOverwrittenByATitlePersistThatAlreadyStarted() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val binding = PrivateManuscriptBinding(
            load = { "原标题" to "正文" },
            save = { title, _ ->
                if (title == "新标题") {
                    if (!started.isCompleted) started.complete(Unit)
                    runBlocking { release.await() }
                }
                synchronized(writes) { writes += title }
            },
            sync = { true },
            labelAsDraft = false,
        )
        val vm = EditorViewModel(blog(), DraftStore(ApplicationProvider.getApplicationContext(), "persist-discard"), "m-1", null, binding)
        pumpUntil { !vm.loading }
        assertEquals("原标题", vm.title)
        vm.title = "新标题"
        vm.scheduleTitleSave()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        pumpUntil { started.isCompleted }
        synchronized(writes) { assertTrue(writes.isEmpty()) }
        val discarded = CompletableDeferred<Unit>()
        main.launch {
            vm.discardSession()
            discarded.complete(Unit)
        }
        val looper = shadowOf(Looper.getMainLooper())
        repeat(10) {
            looper.idle()
            Thread.sleep(20)
        }
        synchronized(writes) { assertFalse(writes.contains("原标题")) }
        release.complete(Unit)
        pumpUntil { discarded.isCompleted }
        synchronized(writes) { assertEquals("原标题", writes.last()) }
    }

    @Test
    fun discardBeforeTheDebounceDeletesANewDraft() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val drafts = DraftStore(context, "persist-delete")
        val vm = EditorViewModel(blog(), drafts, "k-delete", null)
        pumpUntil { !vm.loading }
        vm.title = "来不及写下"
        vm.scheduleTitleSave()
        val discarded = CompletableDeferred<Unit>()
        main.launch {
            vm.discardSession()
            discarded.complete(Unit)
        }
        pumpUntil { discarded.isCompleted }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        assertNull(drafts.load("k-delete"))
    }

    private fun blog() = BlogService(
        GitHubClient({ HttpResponse(200, byteArrayOf()) }, ""),
        BlogSettings(),
    )

    private fun pumpUntil(ready: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 4_000
        while (!ready() && System.currentTimeMillis() < deadline) {
            looper.idle()
            Thread.sleep(15)
        }
        assertTrue(ready())
    }
}
