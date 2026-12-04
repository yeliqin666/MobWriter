package dev.mobwriter.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.model.AccountSession
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageHostSettings
import dev.mobwriter.app.core.model.ImageStore
import dev.mobwriter.app.core.model.PostDocument
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccountStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun cleanDrafts() {
        File(context.filesDir, "drafts").deleteRecursively()
    }

    @Test
    fun legacyConnectionBecomesAnAccountAndKeepsItsDrafts() {
        val prefs = context.getSharedPreferences("legacy-account", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("owner", "alpha")
            .putString("repo", "blog")
            .putString("token", "token-alpha-kept")
            .commit()
        val loose = DraftStore(context)
        loose.save("n-old", PostDocument(title = "旧草稿"))
        val stored = File(context.filesDir, "drafts/_signed_out/n-old.json")
        val root = File(context.filesDir, "drafts")
        stored.renameTo(File(root, "n-old.json"))

        val session = AccountStore(prefs).load()
        DraftStore.migrateLooseDrafts(context, session.active?.id)

        assertEquals("alpha", session.active?.settings?.owner)
        assertEquals("token-alpha-kept", session.active?.settings?.token)
        assertEquals("旧草稿", DraftStore(context, session.active!!.id).load("n-old")?.document?.title)
        assertFalse(File(root, "n-old.json").exists())
        assertEquals(session.active?.id, AccountStore(prefs).load().activeId)
        assertFalse(prefs.contains("owner"))
        assertFalse(prefs.contains("repo"))
        assertFalse(prefs.contains("token"))
    }

    @Test
    fun deletingTheMigratedAccountRemovesLeftoverTokenKeys() {
        val prefs = context.getSharedPreferences("legacy-delete", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("owner", "alpha")
            .putString("repo", "blog")
            .putString("branch", "main")
            .putString("posts", "source/_posts")
            .putString("images", "post")
            .putBoolean("auto", true)
            .putString("workflow", "publish.yml")
            .putString("token", "token-alpha-kept")
            .commit()
        val store = AccountStore(prefs)
        val migrated = store.load()
        store.save(migrated.remove(migrated.activeId!!))
        assertTrue(store.load().accounts.isEmpty())
        assertFalse(prefs.contains("token"))
        assertFalse(prefs.contains("owner"))
        assertFalse(prefs.contains("repo"))
        assertFalse(prefs.contains("branch"))
        assertFalse(prefs.contains("posts"))
        assertFalse(prefs.contains("images"))
        assertFalse(prefs.contains("auto"))
        assertFalse(prefs.contains("workflow"))
        assertFalse(prefs.getString("accounts", "").orEmpty().contains("token-alpha-kept"))
    }

    @Test
    fun loadDropsLeftoverLegacyKeysWithoutDroppingTheSavedToken() {
        val prefs = context.getSharedPreferences("leftover-keys", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = AccountStore(prefs)
        store.save(AccountSession().add(BlogSettings(owner = "alpha", repo = "blog", token = "token-alpha-kept"), "a"))
        prefs.edit().putString("token", "token-alpha-kept").putString("owner", "alpha").commit()
        val loaded = store.load()
        assertEquals("token-alpha-kept", loaded.active?.settings?.token)
        assertFalse(prefs.contains("token"))
        assertFalse(prefs.contains("owner"))
    }

    @Test
    fun savedAccountsStaySeparateAfterSignOut() {
        val prefs = context.getSharedPreferences("multi-account", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = AccountStore(prefs)
        val session = AccountSession()
            .add(BlogSettings(owner = "alpha", repo = "blog", token = "token-alpha-kept"), "a")
            .add(BlogSettings(owner = "beta", repo = "notes", token = "token-beta-kept"), "b")
        store.save(session)
        DraftStore(context, "a").save("n-a", PostDocument(title = "甲的草稿"))
        DraftStore(context, "b").save("n-b", PostDocument(title = "乙的草稿"))

        store.save(store.load().signOut())
        val signedOut = store.load()
        assertNull(signedOut.active)
        assertEquals("token-alpha-kept", signedOut.accounts.first { it.id == "a" }.settings.token)
        assertEquals("token-beta-kept", signedOut.accounts.first { it.id == "b" }.settings.token)
        assertEquals(listOf("甲的草稿"), DraftStore(context, "a").list().map { it.document.title })
        assertEquals(listOf("乙的草稿"), DraftStore(context, "b").list().map { it.document.title })
        assertEquals("alpha/blog", signedOut.switchTo("a").active?.settings?.let { "${it.owner}/${it.repo}" })
    }

    @Test
    fun imageHostCredentialsStayEncryptedAndLeaveWithTheAccount() {
        val alphaSecret = "plain-secret-alpha-991"
        val betaSecret = "plain-secret-beta-992"
        val alphaAccess = "plain-access-alpha-991"
        val alphaImageToken = "image-token-alpha-991"
        val betaImageToken = "image-token-beta-992"
        installAndroidKeyStore()
        val store = AccountStore(context, "image-host-credentials")
        store.save(
            AccountSession()
                .add(BlogSettings(owner = "alpha", repo = "blog", token = "token-alpha-kept", imageHost = host(alphaAccess, alphaSecret, alphaImageToken)), "a")
                .add(BlogSettings(owner = "beta", repo = "notes", token = "token-beta-kept", imageHost = host("plain-access-beta-992", betaSecret, betaImageToken)), "b"),
        )
        val loaded = store.load()
        assertEquals(alphaSecret, loaded.accounts.first { it.id == "a" }.settings.imageHost.secretKey)
        assertEquals(alphaImageToken, loaded.accounts.first { it.id == "a" }.settings.imageHost.githubToken)
        assertEquals(betaSecret, loaded.accounts.first { it.id == "b" }.settings.imageHost.secretKey)
        assertEquals(betaImageToken, loaded.accounts.first { it.id == "b" }.settings.imageHost.githubToken)
        val stored = plaintextDump()
        assertFalse("credential was written in plaintext", stored.contains(alphaSecret))
        assertFalse("credential was written in plaintext", stored.contains(betaSecret))
        assertFalse("credential was written in plaintext", stored.contains(alphaAccess))
        assertFalse("credential was written in plaintext", stored.contains(alphaImageToken))
        assertFalse("credential was written in plaintext", stored.contains(betaImageToken))
        store.save(loaded.remove("a"))
        val after = store.load()
        assertTrue(after.accounts.none { it.id == "a" || it.settings.imageHost.secretKey == alphaSecret || it.settings.imageHost.githubToken == alphaImageToken })
        assertEquals(betaSecret, after.accounts.single().settings.imageHost.secretKey)
        assertEquals(betaImageToken, after.accounts.single().settings.imageHost.githubToken)
        val dumped = plaintextDump()
        assertFalse("deleted credential remained in plaintext", dumped.contains(alphaSecret))
        assertFalse("deleted credential remained in plaintext", dumped.contains(alphaImageToken))
        assertFalse("credential was written in plaintext", dumped.contains(betaSecret))
        assertFalse("credential was written in plaintext", dumped.contains(betaImageToken))
        assertFalse("credential was written in plaintext", dumped.contains(alphaAccess))
    }

    @Test
    fun deletingOneAccountKeepsTheOtherDraftsAndAvatarCache() {
        DraftStore(context, "a").save("n-a", PostDocument(title = "甲的草稿"))
        DraftStore(context, "b").save("n-b", PostDocument(title = "乙的草稿"))
        val cache = AvatarCache(context)
        cache.write("a", byteArrayOf(1, 2, 3))
        cache.write("b", byteArrayOf(4, 5, 6))
        DraftStore.deleteAccountFiles(context, "a")
        cache.delete("a")
        assertTrue(DraftStore(context, "a").list().isEmpty())
        assertEquals(listOf("乙的草稿"), DraftStore(context, "b").list().map { it.document.title })
        assertNull(cache.read("a"))
        assertArrayEquals(byteArrayOf(4, 5, 6), cache.read("b"))
    }

    private fun host(accessKey: String, secretKey: String, githubToken: String = "") = ImageHostSettings(
        store = ImageStore.S3,
        endpoint = "https://storage.example",
        region = "lab",
        bucket = "photos",
        objectPrefix = "blog",
        accessKey = accessKey,
        secretKey = secretKey,
        githubToken = githubToken,
        publicPrefix = "https://public.example/files",
    )

    private fun installAndroidKeyStore() {
        if (Security.getProvider("AndroidKeyStore") == null) {
            Security.insertProviderAt(TestAndroidKeyStoreProvider(), 1)
        }
    }

    private fun plaintextDump(): String {
        val root = File(context.applicationInfo.dataDir)
        return root.walkTopDown().filter { it.isFile }.joinToString("\n") { file ->
            runCatching { file.readBytes().toString(Charsets.ISO_8859_1) }.getOrDefault("")
        }
    }
}

/**
 * 单元测试里没有系统密钥库。这个替身只让现有的加密偏好能创建主密钥，
 * 好检查落盘内容里没有明文凭据。它不替代手机上的系统密钥库。
 */
class TestAndroidKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "unit test keystore") {
    init {
        put("KeyStore.AndroidKeyStore", TestAndroidKeyStore::class.java.name)
        put("KeyGenerator.AES", TestAndroidAesGenerator::class.java.name)
    }
}

class TestAndroidKeyStore : KeyStoreSpi() {
    override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
    override fun engineGetCertificateChain(alias: String?) = null
    override fun engineGetCertificate(alias: String?) = null
    override fun engineGetCreationDate(alias: String?) = null
    override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<java.security.cert.Certificate>?) {
        keys[alias] = key
    }
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<java.security.cert.Certificate>?) =
        throw UnsupportedOperationException()
    override fun engineSetCertificateEntry(alias: String, cert: java.security.cert.Certificate) =
        throw UnsupportedOperationException()
    override fun engineDeleteEntry(alias: String) {
        keys.remove(alias)
    }
    override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
    override fun engineContainsAlias(alias: String) = keys.containsKey(alias)
    override fun engineSize() = keys.size
    override fun engineIsKeyEntry(alias: String) = keys.containsKey(alias)
    override fun engineIsCertificateEntry(alias: String) = false
    override fun engineGetCertificateAlias(cert: java.security.cert.Certificate?) = null
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit

    companion object {
        val keys = HashMap<String, Key>()
    }
}

class TestAndroidAesGenerator : KeyGeneratorSpi() {
    private var spec: AlgorithmParameterSpec? = null

    override fun engineInit(random: SecureRandom) = Unit

    override fun engineInit(keysize: Int, random: SecureRandom?) = Unit

    override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) {
        spec = params
    }

    override fun engineGenerateKey(): SecretKey {
        val alias = (spec as KeyGenParameterSpec).keystoreAlias
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        TestAndroidKeyStore.keys[alias] = key
        return key
    }
}
