package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.ImageHosts
import dev.mobwriter.app.core.blog.ImageTarget
import dev.mobwriter.app.core.blog.S3Signer
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageHostSettings
import dev.mobwriter.app.core.model.ImageStore
import dev.mobwriter.app.core.model.PostDocument
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageHostTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-18T03:04:05Z"), ZoneOffset.UTC)
    private val secret = "test-secret-key-991"
    private val access = "test-access-key-991"

    @Test
    fun legacySettingsStayInTheBlogRepository() {
        val settings = BlogSettings()
        assertEquals(ImageStore.Repository, settings.imageHost.store)
        assertEquals("", settings.imageHost.endpoint)
        assertEquals("", settings.imageHost.secretKey)
        assertNull(ImageHosts.articleUrl(settings, "photo.webp"))
        val legacy = Json.decodeFromString<BlogSettings>("""{"owner":"a","repo":"b","token":"t"}""")
        assertEquals(ImageStore.Repository, legacy.imageHost.store)
        assertEquals("t", legacy.token)
    }

    @Test
    fun publicUrlsUseOnlyTheAddressTheUserTyped() {
        val s3 = s3Target(publicPrefix = "https://public.example/files")
        assertEquals(
            "https://public.example/files/blog/photo.webp",
            ImageHosts.publicUrl(s3, "/tmp/photo.webp"),
        )
        assertEquals(
            "https://public.example/files/blog/photo.webp",
            ImageHosts.publicUrl(s3.copy(publicPrefix = "https://public.example/files/"), "photo.webp"),
        )
        val github = githubTarget("https://images.example/{owner}/{repo}@{branch}/{path}")
        assertEquals(
            "https://images.example/img-owner/img-repo@main/blog/photo.webp",
            ImageHosts.publicUrl(github, "photo.webp"),
        )
        val prefixed = githubTarget("https://images.example/raw")
        assertEquals("https://images.example/raw/blog/photo.webp", ImageHosts.publicUrl(prefixed, "photo.webp"))
        assertEquals(
            "https://public.example/files/blog/a%20b.webp",
            ImageHosts.publicUrl(s3, "a b.webp"),
        )
    }

    @Test
    fun httpAndIncompleteHostsAreRejectedBeforeAnyUpload() {
        val http = s3Settings().copy(imageHost = s3Settings().imageHost.copy(publicPrefix = "http://public.example/files"))
        assertTrue(ImageHosts.plan(http) is dev.mobwriter.app.core.blog.ImageHostPlan.Invalid)
        val missing = s3Settings().copy(imageHost = s3Settings().imageHost.copy(secretKey = ""))
        assertTrue(ImageHosts.plan(missing) is dev.mobwriter.app.core.blog.ImageHostPlan.Invalid)
        assertFailsWith<BlogException> { ImageHosts.publicUrl(s3Target(publicPrefix = "http://public.example/files"), "photo.webp") }
        assertFailsWith<BlogException> {
            ImageHosts.publicUrl(s3Target(publicPrefix = "https://public.example/" + secret), "photo.webp")
        }
    }

    @Test
    fun s3SignatureUsesTheTypedEndpointAndKeepsTheSecretOutOfTheRequest() {
        val request = S3Signer.signedPut(
            endpoint = "https://storage.example",
            region = "lab",
            bucket = "photos",
            key = "blog/photo.webp",
            bytes = "webp-bytes".toByteArray(),
            accessKey = access,
            secretKey = secret,
            contentType = "image/webp",
            clock = clock,
        )
        assertEquals("PUT", request.method)
        assertEquals("https://storage.example/photos/blog/photo.webp", request.url)
        assertEquals("image/webp", request.contentType)
        assertContentEquals("webp-bytes".toByteArray(), request.bodyBytes)
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            S3Signer.sha256Hex(byteArrayOf()),
        )
        assertEquals(
            "41ba365b918842ef0b5eac14288ed693d97774538feaa7721c10311f065b98fc",
            request.headers.getValue("x-amz-content-sha256"),
        )
        val authorization = request.headers.getValue("Authorization")
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=$access/20261118/lab/s3/aws4_request, SignedHeaders=content-type;host;x-amz-content-sha256;x-amz-date, Signature=890aebbb106b255b47a47fffa695cc6515638e698b5eb8624cf907cf27245478",
            authorization,
        )
        assertFalse(authorization.contains(secret))
        assertFalse(request.url.contains(secret))
        assertFalse(request.headers.values.any { it.contains(secret) })
        assertEquals("storage.example", request.headers.getValue("Host"))
    }

    @Test
    fun unconfiguredPublishKeepsImagesInTheBlogRepo() {
        val photo = tempPhoto()
        try {
            val transport = ImageHostTransport { githubAck(it) }
            val document = note(
                Block.Image("old", "./Note/old.webp"),
                Block.Image("new", "photo.webp", pendingFile = photo.absolutePath),
            )
            publish(BlogSettings(owner = "example-owner", repo = "example-blog", branch = "main", token = "token", autoBuild = false), document, transport)
            val markdown = blogMarkdown(transport)
            assertTrue(markdown.contains("](./Note/old.webp)"))
            assertTrue(markdown.contains("](./Note/photo.webp)"))
            assertFalse(markdown.contains("https://"))
            assertTrue(transport.seen.any { it.method == "PUT" && it.url.contains("/example-blog/contents/") && it.url.contains("photo.webp") })
            assertTrue(transport.seen.none { it.url.contains("storage.example") || it.url.contains("img-repo") })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun s3PublishRewritesOnlyNewImagesAndSkipsTheBlogRepo() {
        val photo = tempPhoto()
        try {
            val transport = ImageHostTransport { request ->
                if (request.url.startsWith("https://storage.example/")) HttpResponse(200, ByteArray(0))
                else githubAck(request)
            }
            val document = note(
                Block.Image("old", "./Note/old.webp"),
                Block.Image("new", "photo.webp", pendingFile = photo.absolutePath),
            )
            publish(s3Settings(), document, transport)
            val markdown = blogMarkdown(transport)
            assertTrue(markdown.contains("](./Note/old.webp)"))
            assertTrue(markdown.contains("](https://public.example/files/blog/photo.webp)"))
            assertFalse(markdown.contains(secret))
            assertFalse(markdown.contains(access))
            assertFalse(markdown.contains(photo.absolutePath))
            val upload = transport.seen.single { it.url.startsWith("https://storage.example/") }
            assertEquals("https://storage.example/photos/blog/photo.webp", upload.url)
            assertContentEquals(photo.readBytes(), upload.bodyBytes)
            assertFalse(upload.headers.values.any { it.contains(secret) })
            assertTrue(transport.seen.none { it.method == "PUT" && it.url.contains("/example-blog/contents/") && it.url.contains("photo.webp") })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun githubImageRepoPublishUsesTheTemplateAndNotTheBlogRepo() {
        val photo = tempPhoto()
        try {
            val transport = ImageHostTransport { githubAck(it) }
            val document = note(
                Block.Image("old", "./Note/old.webp"),
                Block.Image("new", "photo.webp", pendingFile = photo.absolutePath),
            )
            publish(githubSettings(), document, transport)
            val markdown = blogMarkdown(transport)
            assertTrue(markdown.contains("](./Note/old.webp)"))
            assertTrue(markdown.contains("](https://images.example/img-owner/img-repo@main/blog/photo.webp)"))
            assertFalse(markdown.contains("token"))
            val imagePut = transport.seen.single { it.method == "PUT" && it.url.contains("/img-owner/img-repo/contents/") }
            assertTrue(imagePut.url.contains("/blog/photo.webp"))
            assertTrue(transport.seen.none { it.method == "PUT" && it.url.contains("/example-blog/contents/") && it.url.contains("photo.webp") })
            assertTrue(transport.seen.filter { it.url.contains("/img-owner/img-repo/") }.all { it.headers["Authorization"] == "Bearer token" })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun separateGithubTokenIsUsedOnlyForTheImageRepo() {
        val photo = tempPhoto()
        val login = "login-token-aaa"
        val image = "image-token-bbb"
        try {
            val transport = ImageHostTransport { githubAck(it) }
            val document = note(Block.Image("new", "photo.webp", pendingFile = photo.absolutePath))
            publish(githubSettings(image), document, transport, login)
            val markdown = blogMarkdown(transport)
            assertTrue(markdown.contains("](https://images.example/img-owner/img-repo@main/blog/photo.webp)"))
            assertFalse(markdown.contains(image))
            assertFalse(markdown.contains(login))
            assertTrue(transport.seen.filter { it.url.contains("/img-owner/img-repo/") }.all { it.headers["Authorization"] == "Bearer $image" })
            assertTrue(transport.seen.filter { it.url.contains("/example-owner/example-blog/") }.all { it.headers["Authorization"] == "Bearer $login" })
            assertTrue(transport.seen.none { it.url.contains(image) || it.url.contains(login) })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun emptyGithubTokenFallsBackToTheLoginToken() {
        val photo = tempPhoto()
        val login = "login-token-aaa"
        try {
            val transport = ImageHostTransport { githubAck(it) }
            val document = note(Block.Image("new", "photo.webp", pendingFile = photo.absolutePath))
            publish(githubSettings(""), document, transport, login)
            val markdown = blogMarkdown(transport)
            assertFalse(markdown.contains(login))
            assertTrue(transport.seen.isNotEmpty())
            assertTrue(transport.seen.all { it.headers["Authorization"] == "Bearer $login" })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun failedUploadLeavesThePendingImageAndWritesNoArticle() {
        val photo = tempPhoto()
        try {
            val transport = ImageHostTransport { request ->
                if (request.url.startsWith("https://storage.example/")) HttpResponse(500, "denied".toByteArray())
                else githubAck(request)
            }
            val document = note(Block.Image("new", "photo.webp", pendingFile = photo.absolutePath))
            val error = assertFailsWith<BlogException> { publish(s3Settings(), document, transport) }
            assertTrue(error.message!!.contains("新图片仍留在文章里"))
            assertFalse(error.message!!.contains(secret))
            assertFalse(error.message!!.contains(access))
            val pending = document.blocks.filterIsInstance<Block.Image>().single()
            assertEquals(photo.absolutePath, pending.pendingFile)
            assertEquals("photo.webp", pending.src)
            assertTrue(transport.seen.none { it.method == "PUT" && it.url.contains("/example-blog/") })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun incompleteHostDoesNotFallBackToTheBlogRepo() {
        val photo = tempPhoto()
        try {
            val transport = ImageHostTransport { githubAck(it) }
            val settings = s3Settings().copy(imageHost = s3Settings().imageHost.copy(secretKey = ""))
            val document = note(Block.Image("new", "photo.webp", pendingFile = photo.absolutePath))
            val error = assertFailsWith<BlogException> { publish(settings, document, transport) }
            assertTrue(error.message!!.contains("还没填完整"))
            assertEquals(photo.absolutePath, (document.blocks.single() as Block.Image).pendingFile)
            assertTrue(transport.seen.none { it.method == "PUT" })
            assertTrue(transport.seen.none { it.url.contains("storage.example") })
        } finally {
            photo.parentFile?.deleteRecursively()
        }
    }

    private fun publish(
        settings: BlogSettings,
        document: PostDocument,
        transport: ImageHostTransport,
        loginToken: String = "token",
    ) {
        BlogService(
            GitHubClient(transport, loginToken),
            settings,
            uploads = transport,
            clock = clock,
        ).publish(document)
    }

    private fun s3Settings() = BlogSettings(
        owner = "example-owner",
        repo = "example-blog",
        branch = "main",
        token = "token",
        autoBuild = false,
        imageHost = ImageHostSettings(
            store = ImageStore.S3,
            endpoint = "https://storage.example",
            region = "lab",
            bucket = "photos",
            objectPrefix = "blog",
            accessKey = access,
            secretKey = secret,
            publicPrefix = "https://public.example/files",
        ),
    )

    private fun githubSettings(imageToken: String = "") = BlogSettings(
        owner = "example-owner",
        repo = "example-blog",
        branch = "main",
        token = "token",
        autoBuild = false,
        imageHost = ImageHostSettings(
            store = ImageStore.GitHub,
            objectPrefix = "blog",
            githubOwner = "img-owner",
            githubRepo = "img-repo",
            githubBranch = "main",
            githubToken = imageToken,
            publicTemplate = "https://images.example/{owner}/{repo}@{branch}/{path}",
        ),
    )

    private fun s3Target(publicPrefix: String) = ImageTarget.S3(
        endpoint = "https://storage.example",
        region = "lab",
        bucket = "photos",
        objectPrefix = "blog",
        accessKey = access,
        secretKey = secret,
        publicPrefix = publicPrefix,
    )

    private fun githubTarget(template: String) = ImageTarget.GitHub(
        owner = "img-owner",
        repo = "img-repo",
        branch = "main",
        objectPrefix = "blog",
        publicTemplate = template,
    )

    private fun note(vararg blocks: Block) = PostDocument(title = "Note", blocks = blocks.toList())

    private fun tempPhoto(): File {
        val directory = File(System.getProperty("java.io.tmpdir"), "mobwriter-image-host-${System.nanoTime()}")
        directory.mkdirs()
        val photo = File(directory, "photo.webp")
        photo.writeBytes(byteArrayOf(1, 2, 3, 4))
        return photo
    }

    private fun blogMarkdown(transport: ImageHostTransport): String {
        val write = transport.seen.single {
            it.method == "PUT" && it.url.contains("/example-blog/contents/") && it.url.contains("Note.md")
        }
        val content = Json.parseToJsonElement(write.body!!).jsonObject.getValue("content").jsonPrimitive.content
        return Base64.getDecoder().decode(content).decodeToString()
    }

    private fun githubAck(request: HttpRequest): HttpResponse = when (request.method) {
        "PUT" -> HttpResponse(201, """{"content":{"sha":"written"}}""".toByteArray())
        "GET" -> HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
        else -> HttpResponse(204, ByteArray(0))
    }
}

private class ImageHostTransport(
    private val handler: (HttpRequest) -> HttpResponse,
) : HttpTransport {
    val seen = mutableListOf<HttpRequest>()
    override fun execute(request: HttpRequest): HttpResponse {
        seen += request
        return handler(request)
    }
}
