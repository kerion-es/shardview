package dev.kerion.shardview.client

import com.sun.net.httpserver.HttpServer
import dev.kerion.shardview.connection.Connection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class ReadOnlyGuardTest {
    private val writes =
        listOf(
            "DELETE" to "books",
            "DELETE" to "books/_doc/1",
            "PUT" to "books",
            "PUT" to "books/_mapping",
            "PUT" to "books/_doc/1",
            "POST" to "books/_doc",
            "POST" to "books/_doc/1",
            "POST" to "_bulk",
            "POST" to "books/_bulk",
            "PUT" to "_bulk",
            "POST" to "books/_update_by_query",
            "POST" to "books/_delete_by_query",
            "POST" to "_update_by_query",
            "POST" to "books/_update/1",
            "POST" to "books/_close",
            "POST" to "books/_forcemerge",
            "PUT" to "_cluster/settings",
            "POST" to "_reindex",
            "POST" to "_aliases",
            "POST" to "_all/_search/../_delete_by_query",
            "GET" to "_search/../../_bulk",
            "POST" to "_snapshot/repo/snap/_restore",
            "PUT" to "_ingest/pipeline/p",
            "POST" to "_scripts/s",
            "POST" to "_tasks/_cancel",
            "HEAD" to "books",
            "PATCH" to "books/_search",
            "GET" to "books/_search#fragment",
            "GET" to "_nodes/shutdown",
        )

    private val reads =
        listOf(
            "GET" to "_cat/indices?format=json&bytes=b",
            "GET" to "_cat/indices/books",
            "GET" to "_cat/aliases?format=json",
            "GET" to "_cluster/health",
            "GET" to "books/_mapping",
            "GET" to "books/_search",
            "POST" to "books/_search",
            "POST" to "logs-*,books/_search",
            "POST" to "books/_count",
            "GET" to "books/_doc/1",
            "GET" to "books/_doc/a%2Fb",
        )

    private lateinit var server: HttpServer
    private val received = AtomicInteger()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            received.incrementAndGet()
            val body = "{}".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After
    fun stopServer() = server.stop(0)

    private fun client() = SearchClient(Connection("fake", "http://127.0.0.1:${server.address.port}"), null)

    @Test
    fun `writes are rejected and never reach the server`() {
        for ((method, path) in writes) {
            assertFalse("$method $path", ReadOnlyGuard.isAllowed(method, path))
            assertThrows("$method $path", ReadOnlyViolation::class.java) { client().send(method, path, "{}") }
        }
        assertEquals(0, received.get())
    }

    @Test
    fun `reads are allowed and do reach the server`() {
        for ((method, path) in reads) {
            assertTrue("$method $path", ReadOnlyGuard.isAllowed(method, path))
            client().send(method, path, if (method == "POST") "{}" else null)
        }
        assertEquals(reads.size, received.get())
    }
}
