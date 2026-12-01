package dev.mobwriter.app.ui

import dev.mobwriter.app.BuildConfig
import android.content.ActivityNotFoundException
import androidx.browser.customtabs.CustomTabsIntent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.mobwriter.app.core.sync.*
import dev.mobwriter.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var register by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    fun submit() {
        if (busy || username.isBlank() || password.isEmpty()) return
        focusManager.clearFocus()
        busy = true
        error = ""
        notice = ""
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    val base = store.officialAddress(BuildConfig.UPDATE_OWNER, BuildConfig.UPDATE_REPO)
                    val api = SyncClient(base)
                    if (register) {
                        api.register(username, password)
                        null
                    } else {
                        CloudAccount(base, api.login(username, password)).also(store::save)
                    }
                }
                password = ""
                showPassword = false
                if (next == null) {
                    username = username.trim()
                    register = false
                    notice = "注册成功，请输入密码登录。"
                } else {
                    account = next
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncError) {
                error = e.message ?: "账号请求失败，请重试。"
            } catch (e: Exception) {
                error = "暂时无法连接 MobWriter，请稍后重试。"
            } finally {
                busy = false
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        val minContentHeight = (maxHeight - 48.dp).coerceAtLeast(0.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .heightIn(min = minContentHeight),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MobWriterBrand(logoSize = 80.dp)
                Spacer(Modifier.height(28.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        InkSegment(listOf("登录", "注册"), if (register) 1 else 0, onSelect = {
                            if (!busy) {
                                register = it == 1
                                showPassword = false
                                notice = ""
                                error = ""
                            }
                        })
                        InkField(
                            value = username,
                            onValueChange = { if (!busy) username = it },
                            label = "账号名",
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        )
                        InkField(
                            value = password,
                            onValueChange = { if (!busy) password = it },
                            label = "密码",
                            supporting = if (register) "至少 10 个字符" else "",
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            trailing = {
                                AppIconButton(
                                    label = if (showPassword) "隐藏密码" else "显示密码",
                                    onClick = { showPassword = !showPassword },
                                    tint = Muted,
                                ) {
                                    Icon(
                                        if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                    )
                                }
                            },
                        )
                        if (notice.isNotEmpty()) {
                            Text(
                                notice,
                                color = Moss,
                                style = MiuixTheme.textStyles.footnote1,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        if (error.isNotEmpty()) {
                            Text(
                                error,
                                color = Cinnabar,
                                style = MiuixTheme.textStyles.footnote1,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        TextButton(
                            text = if (busy) "请稍候…" else if (register) "创建账号" else "登录",
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            enabled = !busy && username.isNotBlank() && password.isNotEmpty(),
                            onClick = ::submit,
                        )
                    }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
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
    var pending by remember { mutableStateOf<String?>(null) }
    fun refresh() { scope.launch {
        try {
            providers = withContext(Dispatchers.IO) { account.api().providers() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = "无法读取绑定状态，请重试。" }
    } }
    val changes by HostingChanges.collectAsState()
    LifecycleResumeEffect(account.scope, changes) { refresh(); onPauseOrDispose {} }
    InkPage("托管账号", onBack = back) {
        item { InkGroup("平台授权") {
            providers.forEach { provider ->
                val name = when (provider.provider) {
                    "github" -> "GitHub"
                    "cloudflare" -> "Cloudflare Pages"
                    "vercel" -> "Vercel"
                    else -> provider.provider
                }
                val summary = when {
                    pending == provider.provider -> "正在处理…"
                    provider.linked -> "已绑定 · 点击解除"
                    provider.available -> "前往授权"
                    else -> "暂未开放"
                }
                ArrowPreference(title = name, summary = summary, onClick = {
                    if (pending != null) return@ArrowPreference
                    pending = provider.provider
                    error = ""
                    scope.launch {
                        try {
                            if (provider.linked) {
                                withContext(Dispatchers.IO) { account.api().disconnect(provider.provider) }
                                refresh()
                            } else {
                                val url = withContext(Dispatchers.IO) { account.api().authorize(provider.provider) }
                                CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(ctx, Uri.parse(url))
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: ActivityNotFoundException) { error = "手机上没有可打开授权页的浏览器。" }
                        catch (e: SyncError) {
                            error = if (e.status == 503) "MobWriter 尚未开放 $name 绑定。" else e.message ?: "授权失败，请重试。"
                        }
                        catch (e: Exception) { error = "无法打开 $name 授权，请重试。" }
                        finally { pending = null }
                    }
                })
            }
            if (error.isNotEmpty()) Text(error, color = Cinnabar)
            if (providers.isEmpty()) {
                if (error.isEmpty()) Text("正在读取绑定状态…", color = Muted)
                else ArrowPreference(title = "重试", onClick = { error = ""; refresh() })
            }
        } }
    }
}
