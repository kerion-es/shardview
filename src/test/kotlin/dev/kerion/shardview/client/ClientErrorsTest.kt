package dev.kerion.shardview.client

import com.sun.net.httpserver.HttpServer
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionSource
import dev.kerion.shardview.tools.ShardviewTools
import dev.kerion.shardview.tools.ToolError
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class ClientErrorsTest {
    private var status = 200
    private var reply = "[]"
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val bytes = reply.toByteArray()
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
    private val connection = Connection("fake", "http://127.0.0.1:${server.address.port}")
    private val tools =
        ShardviewTools(
            object : ConnectionSource {
                override fun connections() = listOf(connection)

                override fun secret(connection: Connection): String? = null
            },
        )

    @After
    fun stop() = server.stop(0)

    private fun failure(url: String): String =
        assertThrows(SearchException::class.java) { SearchClient(Connection("x", url), null).use { it.health() } }.message.orEmpty()

    @Test
    fun `unparseable URLs are reported as invalid`() {
        assertTrue(failure("http://my host:9200"), failure("http://my host:9200").startsWith("The URL of 'x' is not valid"))
        assertTrue(failure("http://host:abc").startsWith("The URL of 'x' is not valid"))
    }

    @Test
    fun `a body that is not an object is an unexpected response`() {
        reply = "[1]"
        assertTrue(failure(connection.url).startsWith("Unexpected response"))
        val search =
            assertThrows(SearchException::class.java) { SearchClient(connection, null).use { it.search("books", JsonObject(emptyMap())) } }
        assertTrue(search.message, search.message!!.startsWith("Unexpected response"))
    }

    @Test
    fun `an error status wins over the size limit`() {
        status = 500
        reply = """{"error":{"type":"boom","reason":"${"x".repeat(2000)}"}}"""
        val error = assertThrows(SearchException::class.java) { SearchClient(connection, null, 100).use { it.health() } }
        assertEquals(500, error.status)
    }

    @Test
    fun `tools say what is wrong with an index or an id`() {
        fun message(block: () -> Unit) = assertThrows(ToolError::class.java) { block() }.message.orEmpty()
        assertTrue(message { tools.getMapping("fake", "_all") }.contains("must not start with '_'"))
        assertTrue(message { tools.getMapping("fake", "my index") }.contains("not a valid index name"))
        assertTrue(message { tools.count("fake", "..", null) }.contains("not a valid index name"))
        assertTrue(message { tools.getDocument("fake", "books", "") }.contains("document id"))
        assertTrue(message { tools.getDocument("fake", "books", "..") }.contains("document id"))
    }

    @Test
    fun `every tool call is capped in bytes`() {
        reply = """{"x":"${"y".repeat(ShardviewTools.MAX_RESPONSE_BYTES)}"}"""
        assertTrue(assertThrows(ToolError::class.java) { tools.clusterHealth("fake") }.message!!.startsWith("The response is larger"))
    }
}
