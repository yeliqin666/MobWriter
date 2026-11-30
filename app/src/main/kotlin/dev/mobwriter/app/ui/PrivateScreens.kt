package dev.mobwriter.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.mobwriter.app.core.sync.*
import dev.mobwriter.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable
internal fun AccountGate(content: @Composable (CloudAccount, () -> Unit) -> Unit) {
    val context = LocalContext.current
    val store = remember { PrivateAccountStore(context) }
    var account by remember { mutableStateOf(store.load()) }
    val current = account
    if (current != null) {
        key(current.scope) { content(current) { store.forget(); account = null } }
        return
    }
    var address by remember { mutableStateOf(store.address()) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val suggested by SuggestedServer.collectAsState()
    LaunchedEffect(suggested) {
        suggested?.let { address = it; password = ""; SuggestedServer.value = null }
    }
    var register by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    InkPage(title = "MobWriter 账号") {
        item { InkGroup("账号") {
            InkSegment(listOf("登录","注册"),if(register) 1 else 0, onSelect = { register = it == 1; error = "" })
            InkField(address,{ address = it },"同步服务器", supporting = "首次填写 HTTPS 地址，之后会记住。")
            InkField(username,{ username = it },"账号名")
            InkField(password,{ password = it },"密码", supporting = if(register) "至少 10 个字符" else "",
                visualTransformation = PasswordVisualTransformation())
            ArrowPreference(title = if(busy) "正在连接…" else if(register) "创建账号" else "登录 MobWriter",onClick = {
                if (!busy) scope.launch {
                    busy = true
                    try {
                        val base = SyncClient.normalize(address)
                        val session = withContext(Dispatchers.IO) { SyncClient(base).authenticate(username,password,register) }
                        val next = CloudAccount(base,session)
                        store.save(next); account = next
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) { error = e.localizedMessage ?: "无法连接服务器" }
                    finally { busy = false }
                }
            })
            if(error.isNotEmpty()) Text(error,color=Cinnabar)
        } }
    }
}

@Composable
internal fun PrivateShelf(account: CloudAccount, open: (String) -> Unit, back: (() -> Unit)? = null,
                           bottomBar: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val library = remember { PrivateLibrary.open(ctx) }
    val generation by library.changes.collectAsState()
    val entries = remember(generation,account.scope) { library.list(account.scope) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun sync() {
        if(busy) return
        scope.launch {
            busy = true
            try { library.sync(account); status = "同步完成" }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { status = e.localizedMessage ?: "本机已保存，等待同步" }
            finally { busy = false }
        }
    }
    LifecycleResumeEffect(account.scope) { sync(); onPauseOrDispose {} }
    fun create(kind: String, title: String = "", text: String = "") {
        val item = library.save(account.scope,Manuscript(UUID.randomUUID().toString(),0,kind,title,text),0)
        PrivateSyncWorker.schedule(ctx)
        open(item.doc.id)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) scope.launch {
            try {
                val (title, text) = withContext(Dispatchers.IO) {
                    val name = ctx.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        if(it.moveToFirst()) it.getString(0) else null
                    } ?: "Markdown 原稿"
                    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readNBytes(2*1024*1024+1) }
                    require(bytes.size <= 2*1024*1024) { "原稿超过 2 MiB。" }
                    name.removeSuffix(".md") to bytes.decodeToString(throwOnInvalidSequence=true)
                }
                create("manuscript",title,text)
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { status = e.localizedMessage ?: "读不到文件" }
        }
    }
    InkPage("私密文稿",onBack=back,bottomBar=bottomBar,refreshing=busy,onRefresh=::sync) {
        item { InkGroup(account.session.username) {
            ArrowPreference(title="新建草稿", onClick={ create("draft") })
            ArrowPreference(title="导入 Markdown 原稿", onClick={ picker.launch(arrayOf("text/*","application/octet-stream","application/markdown")) })
            ArrowPreference(title=if(busy) "正在同步…" else "立即同步",summary=status.ifBlank { null },onClick=::sync)
        } }
        items(entries,key={it.id}) { entry ->
            ArrowPreference(title=entry.title.ifBlank { "未命名文稿" },
                summary=(if(entry.kind=="draft") "草稿" else "Markdown 原稿") + if(entry.dirty) " · 等待同步" else " · 已同步",
                onClick={open(entry.id)})
        }
    }
}

@Composable
internal fun PrivateEditor(account: CloudAccount, id: String, back: () -> Unit) {
    val context = LocalContext.current
    val library = remember { PrivateLibrary.open(context) }
    var entry by remember(account.scope,id) { mutableStateOf(library.get(account.scope,id)) }
    val item = entry ?: return
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(next: Manuscript) {
        val saved = library.save(account.scope,next,entry!!.generation)
        entry = saved
        status = if (saved.doc.id != next.id) "另一处也改了原稿，当前文字已保留为编辑副本。" else "已存到手机"
        PrivateSyncWorker.schedule(context)
    }
    fun sync(exit: Boolean) {
        if(busy) return
        scope.launch {
            busy = true
            try {
                library.sync(account)
                val latest = library.get(account.scope,entry!!.doc.id)
                if (latest != null) entry = latest
                status = if(latest?.dirty == false) "已同步" else "已存到手机，等待同步"
                if(exit) back()
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { status = "已存到手机 · ${e.localizedMessage ?: "连接失败"}" }
            finally { busy = false }
        }
    }
    InkPage("编辑文稿",onBack=back) {
        item { InkGroup("文稿") {
            InkField(item.doc.title,{save(entry!!.doc.copy(title=it))},"标题")
            InkSegment(options=listOf("草稿","Markdown 原稿"),selected=if(item.doc.kind=="draft") 0 else 1,
                onSelect={save(entry!!.doc.copy(kind=if(it==0) "draft" else "manuscript"))})
            InkField(item.doc.markdown,{save(entry!!.doc.copy(markdown=it))},"Markdown 正文",
                modifier=Modifier.heightIn(min=160.dp),singleLine=false)
            ArrowPreference(title=if(busy) "正在同步…" else "保存并同步",onClick={sync(true)})
            if(status.isNotBlank()) Text(status,color=Muted)
        } }
    }
}

@Composable
internal fun HostingAccounts(account: CloudAccount, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var providers by remember { mutableStateOf(emptyList<ProviderStatus>()) }
    var error by remember { mutableStateOf("") }
    fun refresh() { scope.launch {
        try { providers = withContext(Dispatchers.IO) { account.api().providers() } }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { error = e.localizedMessage ?: "无法读取绑定状态" }
    } }
    val changes by HostingChanges.collectAsState()
    LifecycleResumeEffect(account.scope, changes) { refresh(); onPauseOrDispose {} }
    InkPage("托管账号",onBack=back) {
        item { InkGroup("平台授权") {
            providers.forEach { p ->
                val name = when(p.provider) { "github" -> "GitHub"; "cloudflare" -> "Cloudflare Pages"; else -> "Vercel" }
                ArrowPreference(title=name,summary=when { p.linked -> "已绑定 · 点击解除"; p.available -> "点击授权"; else -> "服务器尚未配置平台应用" },onClick={
                    if(p.available || p.linked) scope.launch {
                        try {
                            if(p.linked) { withContext(Dispatchers.IO) { account.api().disconnect(p.provider) }; refresh() }
                            else {
                                val url = withContext(Dispatchers.IO) { account.api().authorize(p.provider) }
                                ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))
                            }
                        } catch(e: CancellationException) { throw e }
                        catch(e: Exception) { error=e.localizedMessage ?: "暂时无法授权" }
                    }
                })
            }
            if(error.isNotEmpty()) Text(error,color=Cinnabar)
        } }
    }
}
