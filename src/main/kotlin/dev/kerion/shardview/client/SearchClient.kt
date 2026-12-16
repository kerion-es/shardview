package dev.kerion.shardview.client

import dev.kerion.shardview.connection.AuthType
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.stripUserInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.X509ExtendedTrustManager

data class IndexInfo(
    val name: String,
    val health: String,
    val status: String,
    val luceneDocs: Long,
    val sizeBytes: Long,
)

/** Elasticsearch 8/9 and OpenSearch 2/3 share these read endpoints and their error format. */
class SearchClient(
    private val connection: Connection,
    private val secret: String?,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) : AutoCloseable {
    private val http: HttpClient =
        HttpClient
            .newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .apply { if (connection.insecureTls) sslContext(trustAll()) }
            .build()

    fun health(): JsonObject = getObject("_cluster/health")

    fun indices(): List<IndexInfo> =
        parse(send("GET", "_cat/indices?format=json&bytes=b&s=index&h=health,status,index,docs.count,store.size"))
            .let { it as? JsonArray ?: JsonArray(emptyList()) }
            .map { row ->
                val o = row.asObject()
                IndexInfo(
                    name = o.text("index"),
                    health = o.text("health"),
                    status = o.text("status"),
                    luceneDocs = o.text("docs.count").toLongOrNull() ?: 0,
                    sizeBytes = o.text("store.size").toLongOrNull() ?: 0,
                )
            }

    override fun close() = http.close()

    /** Alias names by index name. */
    fun aliases(): Map<String, List<String>> =
        (parse(send("GET", "_cat/aliases?format=json&h=alias,index")) as? JsonArray ?: JsonArray(emptyList()))
            .map { it.asObject() }
            .groupBy({ it.text("index") }, { it.text("alias") })

    fun mapping(index: String): JsonObject = getObject("$index/_mapping", index)

    fun search(
        index: String,
        body: JsonObject,
    ): JsonObject = parse(send("POST", "$index/_search", body.toString(), index)).asObject()

    fun count(
        index: String,
        body: JsonObject? = null,
    ): Long {
        val response = parse(send("POST", "$index/_count", body?.toString() ?: "{}", index)).asObject()
        return response["count"]?.jsonPrimitive?.longOrNull ?: throw SearchException("The count response has no count: $response")
    }

    /** The document, or null when the index exists but has no document with that id. */
    fun document(
        index: String,
        id: String,
    ): JsonObject? {
        val encodedId = URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20")
        return try {
            getObject("$index/_doc/$encodedId", index)
        } catch (e: SearchException) {
            if (e.status == HTTP_NOT_FOUND && e.errorType == null) null else throw e
        }
    }

    /** The single way out to the cluster; the guard runs before anything is sent. */
    fun send(
        method: String,
        pathAndQuery: String,
        body: String? = null,
        index: String? = null,
    ): String {
        ReadOnlyGuard.check(method, pathAndQuery)
        val request = buildRequest(connection, secret, method, pathAndQuery, body)
        val response = execute(request)
        val bytes = response.body().use { it.readNBytes(maxBytes + 1) }
        val text = String(bytes, 0, minOf(bytes.size, maxBytes), StandardCharsets.UTF_8)
        if (response.statusCode() >= HTTP_BAD_REQUEST) throw errorOf(connection, response.statusCode(), text, index)
        if (bytes.size > maxBytes) {
            throw ResponseTooLarge(maxBytes)
        }
        return text
    }

    private fun execute(request: HttpRequest): HttpResponse<InputStream> =
        try {
            http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (e: IOException) {
            throw unreachable(connection, e)
        }

    private fun getObject(
        path: String,
        index: String? = null,
    ): JsonObject = parse(send("GET", path, index = index)).asObject()

    companion object {
        const val DEFAULT_MAX_BYTES: Int = 16 * 1024 * 1024
        private val CONNECT_TIMEOUT = Duration.ofSeconds(10)

        fun parse(text: String): JsonElement =
            try {
                Json.parseToJsonElement(text)
            } catch (e: IllegalArgumentException) {
                throw SearchException("The server answered something that is not JSON: ${e.message}", cause = e)
            }

        private fun trustAll(): SSLContext {
            // An X509ExtendedTrustManager is not wrapped by the JDK, so this also skips the host name check,
            // which is what "do not verify TLS" means for a self-signed development cluster.
            val trustAll =
                object : X509ExtendedTrustManager() {
                    override fun checkClientTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                    ) = Unit

                    override fun checkServerTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                    ) = Unit

                    override fun checkClientTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                        socket: Socket,
                    ) = Unit

                    override fun checkServerTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                        socket: Socket,
                    ) = Unit

                    override fun checkClientTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                        engine: SSLEngine,
                    ) = Unit

                    override fun checkServerTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                        engine: SSLEngine,
                    ) = Unit

                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
            return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        }
    }
}

internal fun unreachable(
    connection: Connection,
    e: IOException,
): SearchException {
    val causes = generateSequence<Throwable>(e) { it.cause }.toList()
    val reason =
        when {
            causes.any { it is SSLHandshakeException || it is CertificateException } ->
                return SearchException(
                    "The certificate of '${connection.name}' is not trusted (self-signed?). " +
                        "Tick 'Do not verify the TLS certificate' only if you trust this server.",
                    cause = e,
                )
            causes.any { it is ConnectException } -> "connection refused"
            causes.any { it is HttpTimeoutException } -> "timed out"
            else -> e.message ?: e.javaClass.simpleName
        }
    return SearchException("Cannot reach '${connection.name}' at ${stripUserInfo(connection.url)}: $reason", cause = e)
}

private fun JsonElement.asObject(): JsonObject =
    this as? JsonObject ?: throw SearchException("Unexpected response, expected a JSON object: ${toString().take(ERROR_BODY_CHARS)}")

private fun buildRequest(
    connection: Connection,
    secret: String?,
    method: String,
    pathAndQuery: String,
    body: String?,
): HttpRequest =
    try {
        HttpRequest
            .newBuilder(URI.create(stripUserInfo(connection.url).trimEnd('/') + "/" + pathAndQuery))
            .timeout(REQUEST_TIMEOUT)
            .header("Accept", "application/json")
            .apply { authorization(connection, secret)?.let { header("Authorization", it) } }
            .apply {
                if (body == null) {
                    GET()
                } else {
                    header("Content-Type", "application/json")
                    method(method, HttpRequest.BodyPublishers.ofString(body))
                }
            }.build()
    } catch (e: IllegalArgumentException) {
        throw SearchException("The URL of '${connection.name}' is not valid: ${connection.url} (${e.message})", cause = e)
    }

private fun authorization(
    connection: Connection,
    secret: String?,
): String? =
    when (connection.auth) {
        AuthType.NONE -> null
        AuthType.BASIC ->
            "Basic " +
                Base64.getEncoder().encodeToString("${connection.username}:${secret.orEmpty()}".toByteArray(StandardCharsets.UTF_8))
        AuthType.API_KEY -> "ApiKey ${secret.orEmpty()}"
    }

private val REQUEST_TIMEOUT = Duration.ofSeconds(60)

private const val HTTP_BAD_REQUEST = 400
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val ERROR_BODY_CHARS = 500

private fun errorOf(
    connection: Connection,
    status: Int,
    body: String,
    index: String?,
): SearchException {
    val error = runCatching { Json.parseToJsonElement(body).jsonObject["error"] }.getOrNull()
    val details = error as? JsonObject
    val type = details?.text("type")?.ifEmpty { null }
    val reason = rootReason(details) ?: (error as? JsonPrimitive)?.content ?: body.take(ERROR_BODY_CHARS)
    val message =
        when {
            type == "index_not_found_exception" -> "Index '${index ?: reason}' does not exist on '${connection.name}'."
            status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN ->
                "'${connection.name}' refused the credentials (HTTP $status): $reason"
            status == HTTP_BAD_REQUEST -> "The query is malformed: $reason"
            else -> "'${connection.name}' answered HTTP $status: $reason"
        }
    return SearchException(message, status, type)
}

// The top-level reason of a failed search is often just "all shards failed"; the cause is deeper.
private fun rootReason(error: JsonObject?): String? {
    val root = (error?.get("root_cause") as? JsonArray)?.firstOrNull() as? JsonObject
    return (root ?: error)?.text("reason")?.ifEmpty { null }
}

private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.content.orEmpty()
