package dev.kerion.shardview.client

import com.sun.net.httpserver.HttpServer
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionSource
import dev.kerion.shardview.tools.ShardviewTools
import dev.kerion.shardview.tools.ToolError
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class ResponseLimitTest {
    private val body = """{"hits":{"hits":["${"x".repeat(ShardviewTools.MAX_RESPONSE_BYTES)}"]}}""".toByteArray()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    private val connection = Connection("big", "http://127.0.0.1:${server.address.port}")

    @After
    fun stop() = server.stop(0)

    @Test
    fun `search tool refuses a response over its byte limit`() {
        val tools =
            ShardviewTools(
                object : ConnectionSource {
                    override fun connections() = listOf(connection)

                    override fun secret(connection: Connection): String? = null
                },
            )
        val error = assertThrows(ToolError::class.java) { tools.search("big", "books", "{}") }
        assertTrue(error.message, error.message!!.startsWith("The response is larger than ${ShardviewTools.MAX_RESPONSE_BYTES} bytes"))
    }

    @Test
    fun `the console reads the same response whole`() {
        assertTrue(SearchClient(connection, null).send("POST", "books/_search", "{}").length >= body.size)
    }
}
