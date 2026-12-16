package dev.kerion.shardview.engine

import dev.kerion.shardview.client.ReadOnlyViolation
import dev.kerion.shardview.client.SearchClient
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionSource
import dev.kerion.shardview.tools.ShardviewTools
import dev.kerion.shardview.tools.ToolError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs against a live engine loaded with testdata/ (bin/check does both). */
class EngineTest {
    private val connection =
        Connection(
            "local",
            System.getenv("SHARDVIEW_ENGINE_URL") ?: error("SHARDVIEW_ENGINE_URL is not set; run engine tests through bin/check"),
        )
    private val client = SearchClient(connection, null)
    private val tools =
        ShardviewTools(
            object : ConnectionSource {
                override fun connections() = listOf(connection)

                override fun secret(connection: Connection): String? = null
            },
        )

    private fun json(text: String) = Json.parseToJsonElement(text)

    private fun errorOf(block: () -> Unit): String = assertThrows(ToolError::class.java, block).message.orEmpty()

    @Test
    fun `client reads health, indices, mapping, count and documents`() {
        assertEquals("green", client.health()["status"]?.jsonPrimitive?.content)
        val books = client.indices().single { it.name == "books" }
        assertEquals(25L, books.luceneDocs)
        assertEquals("green", books.health)
        assertTrue(books.sizeBytes > 0)
        val properties =
            client
                .mapping("books")["books"]!!
                .jsonObject["mappings"]!!
                .jsonObject["properties"]!!
                .jsonObject
        assertEquals("keyword", properties["author"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(3L, client.count("books", json("""{"query":{"term":{"author":"Ursula K. Le Guin"}}}""").jsonObject))
        assertEquals(
            "Dune",
            client
                .document("books", "1")!!["_source"]!!
                .jsonObject["title"]!!
                .jsonPrimitive.content,
        )
        assertEquals(null, client.document("books", "no-such-id"))
        assertTrue(client.aliases().values.all { it.isNotEmpty() })
    }

    @Test
    fun `writes are refused even with a live engine, and the data stays`() {
        assertThrows(ReadOnlyViolation::class.java) { client.send("DELETE", "books") }
        assertThrows(ReadOnlyViolation::class.java) { client.send("POST", "books/_delete_by_query", """{"query":{"match_all":{}}}""") }
        assertThrows(ReadOnlyViolation::class.java) { client.send("POST", "_bulk", """{"delete":{"_index":"books","_id":"1"}}""" + "\n") }
        assertThrows(ReadOnlyViolation::class.java) { client.send("PUT", "created-by-shardview", "{}") }
        assertEquals(25L, client.count("books"))
        assertTrue(client.indices().none { it.name == "created-by-shardview" })
    }

    @Test
    fun `tools answer what an agent asks`() {
        assertEquals(
            "local",
            json(tools.listConnections())
                .jsonArray
                .single()
                .jsonObject["name"]!!
                .jsonPrimitive.content,
        )
        assertEquals("green", json(tools.clusterHealth("local")).jsonObject["status"]!!.jsonPrimitive.content)
        val indices = json(tools.listIndices("local")).jsonArray.map { it.jsonObject }
        assertEquals(25L, indices.single { it["index"]!!.jsonPrimitive.content == "books" }["lucene_docs"]!!.jsonPrimitive.long)
        assertTrue(tools.getMapping("local", "authors").contains("\"name\""))

        val hits = json(tools.search("local", "books", """{"query":{"match":{"title":"dune"}}}""")).jsonObject["hits"]!!.jsonObject
        assertEquals(
            "1",
            hits["hits"]!!
                .jsonArray
                .single()
                .jsonObject["_id"]!!
                .jsonPrimitive.content,
        )
        val scifi = json(tools.count("local", "books", """{"query":{"term":{"genres":"science fiction"}}}""")).jsonObject
        assertEquals(10, scifi["count"]!!.jsonPrimitive.int)
        assertEquals(25, json(tools.count("local", "books", null)).jsonObject["count"]!!.jsonPrimitive.int)
        assertEquals(
            "Frankenstein",
            json(tools.getDocument("local", "books", "25"))
                .jsonObject["_source"]!!
                .jsonObject["title"]!!
                .jsonPrimitive.content,
        )
    }

    @Test
    fun `tools give clear errors`() {
        assertTrue(errorOf { tools.clusterHealth("nope") }.startsWith("No connection named 'nope'. Configured connections: local"))
        assertEquals("Index 'missing' does not exist on 'local'.", errorOf { tools.getMapping("local", "missing") })
        assertEquals("Index 'missing' does not exist on 'local'.", errorOf { tools.search("local", "missing", "{}") })
        assertTrue(errorOf { tools.search("local", "books", "{\"query\":") }.startsWith("The query is not valid JSON"))
        assertTrue(errorOf { tools.search("local", "books", "[1]") }.startsWith("The query must be a JSON object"))
        assertTrue(errorOf { tools.search("local", "books", """{"query":{"no_such_query":{}}}""") }.startsWith("The query is malformed: "))
        assertTrue(errorOf { tools.search("local", "books", """{"size":101}""") }.startsWith("size must be a number no larger than 100"))
        assertEquals("Document '999' not found in index 'books'.", errorOf { tools.getDocument("local", "books", "999") })
    }

    @Test
    fun `search accepts the maximum of 100 hits`() {
        val hits = json(tools.search("local", "books", """{"size":100}""")).jsonObject["hits"]!!.jsonObject
        assertEquals(25, (hits["hits"] as JsonArray).size)
    }
}
