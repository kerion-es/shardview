package dev.kerion.shardview.tools

import dev.kerion.shardview.client.ResponseTooLarge
import dev.kerion.shardview.client.SearchClient
import dev.kerion.shardview.client.SearchException
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionSource
import dev.kerion.shardview.connection.stripUserInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

class ToolError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** What the MCP tools do, apart from the MCP plumbing; every failure is a [ToolError] with a message for the agent. */
class ShardviewTools(
    private val source: ConnectionSource,
) {
    fun listConnections(): String =
        buildJsonArray {
            source.connections().forEach {
                add(
                    buildJsonObject {
                        put("name", it.name)
                        put("url", stripUserInfo(it.url))
                        put("auth", it.auth.name.lowercase())
                    },
                )
            }
        }.toString()

    fun clusterHealth(connection: String): String = call(connection) { it.health().toString() }

    fun listIndices(connection: String): String =
        call(connection) { client ->
            val aliases = client.aliases()
            buildJsonArray {
                client.indices().forEach {
                    add(
                        buildJsonObject {
                            put("index", it.name)
                            put("health", it.health)
                            put("status", it.status)
                            put("lucene_docs", it.luceneDocs)
                            put("size_bytes", it.sizeBytes)
                            aliases[it.name]?.let { names -> put("aliases", JsonArray(names.map(::JsonPrimitive))) }
                        },
                    )
                }
            }.toString()
        }

    fun getMapping(
        connection: String,
        index: String,
    ): String {
        checkIndex(index)
        return call(connection) { it.mapping(index).toString() }
    }

    fun search(
        connection: String,
        index: String,
        query: String,
    ): String {
        checkIndex(index)
        val body = queryObject(query)
        val size = body["size"]
        if (size != null && ((size as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE) > MAX_HITS) {
            throw ToolError("size must be a number no larger than $MAX_HITS; page with from/search_after for more.")
        }
        return call(connection, "Ask for fewer hits, limit the fields with _source, or narrow the query.") {
            it.search(index, body).toString()
        }
    }

    fun count(
        connection: String,
        index: String,
        query: String?,
    ): String {
        checkIndex(index)
        val body = query?.takeIf { it.isNotBlank() }?.let { queryObject(it) }
        return call(connection) { buildJsonObject { put("count", it.count(index, body)) }.toString() }
    }

    fun getDocument(
        connection: String,
        index: String,
        id: String,
    ): String {
        checkIndex(index, single = true)
        if (id.isEmpty() || id == "." || id == "..") throw ToolError("'$id' is not a valid document id.")
        return call(connection) {
            it.document(index, id)?.toString() ?: throw ToolError("Document '$id' not found in index '$index'.")
        }
    }

    private fun <T> call(
        name: String,
        tooLargeAdvice: String = "",
        block: (SearchClient) -> T,
    ): T {
        val connection = connection(name)
        return try {
            SearchClient(connection, source.secret(connection), MAX_RESPONSE_BYTES).use(block)
        } catch (e: ResponseTooLarge) {
            throw ToolError("${e.message} $tooLargeAdvice".trim(), e)
        } catch (e: SearchException) {
            throw ToolError(e.message.orEmpty(), e)
        }
    }

    private fun checkIndex(
        index: String,
        single: Boolean = false,
    ) {
        val problem =
            when {
                single && ('*' in index || ',' in index) ->
                    "This tool takes one index name; wildcards and comma-separated lists are not accepted."
                index.startsWith("_") -> "Index '$index' must not start with '_'; give an index name or a wildcard."
                !VALID_INDEX.matches(index) || index == "." || index == ".." -> "'$index' is not a valid index name."
                else -> null
            }
        if (problem != null) throw ToolError(problem)
    }

    private fun connection(name: String): Connection =
        source.find(name) ?: run {
            val known = source.connections().joinToString { it.name }.ifEmpty { "none; add one in Settings | Tools | Shardview" }
            throw ToolError("No connection named '$name'. Configured connections: $known.")
        }

    private fun queryObject(query: String): JsonObject {
        val parsed =
            try {
                Json.parseToJsonElement(query)
            } catch (e: IllegalArgumentException) {
                throw ToolError("The query is not valid JSON: ${e.message}", e)
            }
        return parsed as? JsonObject
            ?: throw ToolError("""The query must be a JSON object with query DSL, for example {"query":{"match_all":{}}}.""")
    }

    companion object {
        private val VALID_INDEX = Regex("""[^/\\?#%\s"<>|]+""")
        const val MAX_HITS: Int = 100
        const val MAX_RESPONSE_BYTES: Int = 256 * 1024
    }
}
