package dev.kerion.shardview.client

import com.sun.net.httpserver.HttpServer
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionSource
import dev.kerion.shardview.connection.stripUserInfo
import dev.kerion.shardview.tools.ShardviewTools
import dev.kerion.shardview.tools.ToolError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

class AgentOutputTest {
    private val replies = mutableMapOf<String, String>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val bytes = (replies[exchange.requestURI.path] ?: "{}").toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
    private var connection = Connection("fake", "http://127.0.0.1:${server.address.port}")
    private val tools by lazy {
        ShardviewTools(
            object : ConnectionSource {
                override fun connections() = listOf(connection)

                override fun secret(connection: Connection): String? = null
            },
        )
    }

    @After
    fun stop() = server.stop(0)

    private fun message(block: () -> Unit) = assertThrows(ToolError::class.java) { block() }.message.orEmpty()

    @Test
    fun `list_indices names the Lucene count so it is not read as the document count, and carries aliases`() {
        replies["/_cat/indices"] = """[{"health":"green","status":"open","index":"a","docs.count":"1800","store.size":"10"}]"""
        replies["/_cat/aliases"] = """[{"alias":"current","index":"a"},{"alias":"all","index":"a"},{"alias":"x","index":"gone"}]"""
        val row =
            Json
                .parseToJsonElement(tools.listIndices("fake"))
                .jsonArray
                .single()
                .jsonObject
        assertEquals(1800L, row["lucene_docs"]!!.jsonPrimitive.content.toLong())
        assertNull(row["docs"])
        assertEquals(listOf("current", "all"), row["aliases"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `list_indices leaves out the aliases of an index that has none`() {
        replies["/_cat/indices"] = """[{"health":"green","status":"open","index":"a","docs.count":"1","store.size":"10"}]"""
        replies["/_cat/aliases"] = "[]"
        assertFalse(tools.listIndices("fake").contains("aliases"))
    }

    @Test
    fun `credentials in a URL are never returned`() {
        connection = Connection("fake", "https://user:p%40ss@host.example:9200/prefix")
        val url =
            Json
                .parseToJsonElement(tools.listConnections())
                .jsonArray
                .single()
                .jsonObject["url"]!!
                .jsonPrimitive.content
        assertEquals("https://host.example:9200/prefix", url)
        assertEquals("http://localhost:9200", stripUserInfo("http://localhost:9200"))
        assertEquals("http://h:1", stripUserInfo("http://u:p@w@h:1"))
    }

    @Test
    fun `get_document explains that wildcards and lists are not accepted`() {
        listOf("logs-*", "a,b").forEach {
            val text = message { tools.getDocument("fake", it, "1") }
            assertTrue(text, text.contains("one index name") && text.contains("wildcards"))
        }
    }

    @Test
    fun `the too-large message only suggests what the tool can do`() {
        replies["/books/_doc/1"] = """{"x":"${"y".repeat(ShardviewTools.MAX_RESPONSE_BYTES)}"}"""
        assertFalse(message { tools.getDocument("fake", "books", "1") }.contains("_source"))
        replies["/books/_search"] = replies.getValue("/books/_doc/1")
        assertTrue(message { tools.search("fake", "books", "{}") }.contains("_source"))
    }

    @Test
    fun `a refused connection says so`() {
        val port = ServerSocket(0).use { it.localPort }
        val error =
            assertThrows(SearchException::class.java) {
                SearchClient(Connection("down", "http://127.0.0.1:$port"), null).use { it.health() }
            }
        assertTrue(error.message, error.message!!.contains("connection refused"))
        assertFalse(error.message, error.message!!.contains("ConnectException"))
    }

    @Test
    fun `an untrusted certificate is explained`() {
        val failure = SSLHandshakeException("PKIX path building failed").apply { initCause(CertificateException("x")) }
        assertEquals(
            "The certificate of 'es' is not trusted (self-signed?). " +
                "Tick 'Do not verify the TLS certificate' only if you trust this server.",
            unreachable(Connection("es", "https://h:9200"), failure).message,
        )
    }

    @Test
    fun `a timeout is said in words`() {
        val timeout = java.net.http.HttpConnectTimeoutException("HTTP connect timed out")
        val text = unreachable(Connection("es", "http://h:9200"), timeout).message
        assertTrue(text, text!!.contains("timed out"))
        assertTrue(unreachable(Connection("es", "http://h:9200"), IOException("boom")).message!!.endsWith("boom"))
    }
}
