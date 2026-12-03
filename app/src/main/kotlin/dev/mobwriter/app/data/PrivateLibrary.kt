package dev.mobwriter.app.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import androidx.work.*
import dev.mobwriter.app.core.sync.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.TimeUnit

internal val HostingChanges = MutableStateFlow(0L)

internal data class CloudAccount(val address: String, val session: SyncSession) {
    val scope = "$address|${session.userId}"
    fun api() = SyncClient(address, session.token)
}

internal class PrivateAccountStore(context: Context) {
    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            "mobwriter.private.account", masterKey, context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { throw IllegalStateException("无法打开加密的账号存储，请重试。", it) }
    private fun address(): String = prefs.getString("address", "").orEmpty()

    fun officialAddress(owner: String, repo: String): String {
        val cached = prefs.getString("officialOrigin", null)
        val age = System.currentTimeMillis() - prefs.getLong("officialOriginChecked", 0)
        if (cached != null && age in 0 until TimeUnit.DAYS.toMillis(1)) return cached
        val origin = SyncClient.officialAddress(owner, repo)
        prefs.edit().putString("officialOrigin", origin)
            .putLong("officialOriginChecked", System.currentTimeMillis()).apply()
        return origin
    }
    fun load(): CloudAccount? {
        val token = prefs.getString("token", null) ?: return null
        val session = SyncSession(
            userId = prefs.getString("id", "").orEmpty(),
            username = prefs.getString("name", "").orEmpty(),
            token = token,
            nickname = prefs.getString("nickname", "").orEmpty(),
            avatar = prefs.getString("avatar", "").orEmpty(),
        )
        return CloudAccount(address(), session)
    }
    fun save(account: CloudAccount) {
        check(prefs.edit()
            .putString("address", account.address)
            .putString("id", account.session.userId)
            .putString("name", account.session.username)
            .putString("nickname", account.session.nickname)
            .putString("avatar", account.session.avatar)
            .putString("token", account.session.token).commit())
    }
    fun forget() { check(prefs.edit().remove("token").remove("id").remove("name").remove("nickname").remove("avatar").commit()) }
}

internal data class PrivateEntry(val doc: Manuscript, val dirty: Boolean, val generation: Long)
internal data class PrivateSummary(val id: String, val title: String, val kind: String, val dirty: Boolean)

internal class PrivateLibrary private constructor(context: Context) : SQLiteOpenHelper(context, "private-library.db", null, 1) {
    val changes = MutableStateFlow(0L)
    private val mutex = Mutex()
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE docs(scope TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,
            kind TEXT NOT NULL,title TEXT NOT NULL,markdown TEXT NOT NULL,dirty INTEGER NOT NULL,
            generation INTEGER NOT NULL,PRIMARY KEY(scope,id))""")
        db.execSQL("CREATE TABLE positions(scope TEXT PRIMARY KEY,cursor INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    private fun entry(c: Cursor) = PrivateEntry(Manuscript(c.getString(0),c.getLong(1),c.getString(2),c.getString(3),c.getString(4)),c.getInt(5)!=0,c.getLong(6))
    fun get(scope: String, id: String): PrivateEntry? = readableDatabase.rawQuery(
        "SELECT id,revision,kind,title,markdown,dirty,generation FROM docs WHERE scope=? AND id=?", arrayOf(scope,id)
    ).use { if (it.moveToFirst()) entry(it) else null }
    fun list(scope: String): List<PrivateSummary> = readableDatabase.rawQuery(
        "SELECT id,title,kind,dirty FROM docs WHERE scope=? ORDER BY title COLLATE NOCASE,id",arrayOf(scope)
    ).use { c -> buildList { while(c.moveToNext()) add(PrivateSummary(c.getString(0),c.getString(1),c.getString(2),c.getInt(3)!=0)) } }

    private fun write(scope: String, doc: Manuscript, dirty: Boolean, generation: Long): PrivateEntry {
        writableDatabase.insertWithOnConflict("docs", null, ContentValues().apply {
            put("scope",scope); put("id",doc.id); put("revision",doc.revision); put("kind",doc.kind)
            put("title",doc.title); put("markdown",doc.markdown); put("dirty",if(dirty) 1 else 0); put("generation",generation)
        },SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        return PrivateEntry(doc,dirty,generation)
    }

    @Synchronized private fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } }
        finally { db.endTransaction(); changes.value++ }
    }

    fun save(scope: String, doc: Manuscript, expected: Long): PrivateEntry = transaction {
        val current = get(scope,doc.id)
        if (current != null && current.generation != expected)
            write(scope, copyOf(doc), true, 1)
        else write(scope, doc.copy(revision=current?.doc?.revision ?: 0), true, expected + 1)
    }

    fun removeLocal(scope: String, id: String) = transaction {
        writableDatabase.delete("docs", "scope=? AND id=?", arrayOf(scope, id))
    }
    private fun copyOf(doc: Manuscript) = doc.copy(id=UUID.randomUUID().toString(), revision=0,
        title=doc.title.ifBlank { "未命名" }.take(1000) + "（编辑副本）")

    suspend fun sync(account: CloudAccount) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val scope = account.scope
            val api = account.api()
            fun push() {
                for (id in list(scope).filter { it.dirty }.map { it.id }) {
                    val sent = get(scope,id) ?: continue
                    if (!sent.dirty) continue
                    val result = api.put(sent.doc)
                    transaction {
                        val local = get(scope,id) ?: return@transaction
                        if (result.conflict) {
                            write(scope, copyOf(local.doc), true, 1)
                            write(scope,result.document,false,local.generation+1)
                        } else {
                            // A keystroke while the request was in flight is based on the acknowledged version.
                            write(scope,local.doc.copy(revision=result.document.revision),
                                local.generation != sent.generation,local.generation)
                        }
                    }
                }
            }
            push()
            var cursor = readableDatabase.rawQuery("SELECT cursor FROM positions WHERE scope=?",arrayOf(scope))
                .use { if(it.moveToFirst()) it.getLong(0) else 0 }
            do {
                val page = api.changes(cursor)
                for (change in page.changes) {
                    if ((get(scope,change.id)?.doc?.revision ?: 0) >= change.revision) continue
                    val remote = api.get(change.id)
                    transaction {
                        val local = get(scope,change.id)
                        if (local?.dirty == true) write(scope,copyOf(local.doc),true,1)
                        write(scope,remote,false,(local?.generation ?: 0)+1)
                    }
                }
                cursor = page.cursor
                writableDatabase.execSQL("INSERT OR REPLACE INTO positions VALUES(?,?)",arrayOf<Any>(scope,cursor))
            } while (page.more)
            push()
        }
    }

    companion object {
        @Volatile private var instance: PrivateLibrary? = null
        fun open(context: Context) = instance ?: synchronized(this) {
            instance ?: PrivateLibrary(context.applicationContext).also { instance = it }
        }
    }
}

class PrivateSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val account = try {
            PrivateAccountStore(applicationContext).load()
        } catch (e: IllegalStateException) {
            val message = e.message ?: "无法打开加密的账号存储，请重试。"
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(applicationContext, message, android.widget.Toast.LENGTH_LONG).show()
            }
            return Result.failure()
        } ?: return Result.success()
        return try {
            PrivateLibrary.open(applicationContext).sync(account)
            Result.success()
        } catch (e: SyncError) {
            if (e.status in 400..499 && e.status != 429) Result.failure() else Result.retry()
        } catch (e: java.io.IOException) { Result.retry() }
    }
    companion object {
        fun schedule(context: Context) {
            val work = OneTimeWorkRequestBuilder<PrivateSyncWorker>()
                .setInitialDelay(2,TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("private-sync",ExistingWorkPolicy.KEEP,work)
        }
    }
}
