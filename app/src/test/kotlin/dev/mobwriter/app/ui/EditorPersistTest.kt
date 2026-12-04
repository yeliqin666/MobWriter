package dev.mobwriter.app.ui

import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.data.DraftStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    @Test
    fun saveNowAfterDiscardDoesNotRecreateADeletedDraft() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val drafts = DraftStore(context, "persist-discard-save")
        val vm = EditorViewModel(blog(), drafts, "k-discard-save", null)
        pumpUntil { !vm.loading }
        vm.title = "不该留下"
        val done = CompletableDeferred<Unit>()
        main.launch {
            vm.discardSession()
            vm.saveNow()
            done.complete(Unit)
        }
        pumpUntil { done.isCompleted }
        assertNull(drafts.load("k-discard-save"))
    }

    @Test
    fun saveNowWaitingForDiscardDoesNotResurrectLiveEdits() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val vm = editorWithBlockingBaseline("persist-wait-save", writes) {
            if (!entered.isCompleted) {
                entered.complete(Unit)
                runBlocking { release.await() }
            }
        }
        pumpUntil { !vm.loading }
        vm.title = "新标题"
        val discarded = CompletableDeferred<Unit>()
        main.launch {
            vm.discardSession()
            discarded.complete(Unit)
        }
        pumpUntil { entered.isCompleted }
        val saved = CompletableDeferred<Unit>()
        main.launch {
            vm.saveNow()
            saved.complete(Unit)
        }
        val looper = shadowOf(Looper.getMainLooper())
        repeat(20) {
            looper.idle()
            Thread.sleep(15)
        }
        assertFalse(saved.isCompleted)
        release.complete(Unit)
        pumpUntil { discarded.isCompleted && saved.isCompleted }
        synchronized(writes) { assertEquals(listOf("原标题"), writes.toList()) }
    }

    @Test
    fun titlePersistWaitingForDiscardDoesNotResurrectLiveEdits() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val vm = editorWithBlockingBaseline("persist-wait-title", writes) {
            if (!entered.isCompleted) {
                entered.complete(Unit)
                runBlocking { release.await() }
            }
        }
        pumpUntil { !vm.loading }
        vm.title = "新标题"
        val discarded = CompletableDeferred<Unit>()
        main.launch {
            vm.discardSession()
            discarded.complete(Unit)
        }
        pumpUntil { entered.isCompleted }
        vm.scheduleTitleSave()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofMillis(800))
        repeat(10) {
            looper.idle()
            Thread.sleep(20)
        }
        synchronized(writes) { assertFalse(writes.contains("新标题")) }
        val waiting = vm.activeJobs()
        assertTrue(waiting.isNotEmpty())
        release.complete(Unit)
        pumpUntil { discarded.isCompleted && waiting.all { it.isCompleted } }
        synchronized(writes) { assertEquals(listOf("原标题"), writes.toList()) }
    }

    @Test
    fun syncWaitingForDiscardDoesNotResurrectLiveEdits() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val synced = CompletableDeferred<Unit>()
        val vm = editorWithBlockingBaseline(
            "persist-wait-sync",
            writes,
            sync = {
                synced.complete(Unit)
                true
            },
        ) {
            if (!entered.isCompleted) {
                entered.complete(Unit)
                runBlocking { release.await() }
            }
        }
        pumpUntil { !vm.loading }
        vm.title = "新标题"
        val discarded = CompletableDeferred<Unit>()
        main.launch {
            vm.discardSession()
            discarded.complete(Unit)
        }
        pumpUntil { entered.isCompleted }
        vm.saveAndSyncPrivate()
        val looper = shadowOf(Looper.getMainLooper())
        repeat(20) {
            looper.idle()
            Thread.sleep(15)
        }
        assertFalse(synced.isCompleted)
        val waiting = vm.activeJobs()
        assertTrue(waiting.isNotEmpty())
        release.complete(Unit)
        pumpUntil { discarded.isCompleted && waiting.all { it.isCompleted } }
        synchronized(writes) { assertEquals(listOf("原标题"), writes.toList()) }
        assertFalse(synced.isCompleted)
    }

    @Test
    fun cancelledDiscardDoesNotBlockALaterSave() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val vm = editorWithBlockingBaseline("persist-cancel-discard", writes) {
            if (!entered.isCompleted) {
                entered.complete(Unit)
                runBlocking { release.await() }
            }
        }
        pumpUntil { !vm.loading }
        val job = main.launch { vm.discardSession() }
        pumpUntil { entered.isCompleted }
        job.cancel()
        release.complete(Unit)
        pumpUntil { job.isCompleted }
        assertTrue(job.isCancelled)
        vm.title = "后来保存"
        val done = CompletableDeferred<Unit>()
        main.launch {
            vm.saveNow()
            done.complete(Unit)
        }
        pumpUntil { done.isCompleted }
        synchronized(writes) { assertTrue(writes.contains("后来保存")) }
    }

    /** 正在跑的保存协程。跳过写入和真正写到 IO 都会让它结束，不依赖 save 回调。 */
    private fun EditorViewModel.activeJobs(): List<Job> {
        val scopeJob = viewModelScope.coroutineContext[Job] ?: return emptyList()
        return scopeJob.children.filter { it.isActive }.toList()
    }

    private fun editorWithBlockingBaseline(
        accountId: String,
        writes: MutableList<String>,
        sync: suspend () -> Boolean = { true },
        onBaseline: () -> Unit = {},
    ): EditorViewModel {
        val binding = PrivateManuscriptBinding(
            load = { "原标题" to "正文" },
            save = { title, _ ->
                if (title == "原标题") onBaseline()
                synchronized(writes) { writes += title }
            },
            sync = sync,
            labelAsDraft = false,
        )
        return EditorViewModel(
            blog(),
            DraftStore(ApplicationProvider.getApplicationContext(), accountId),
            "m-1",
            null,
            binding,
        )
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
