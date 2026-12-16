package dev.kerion.shardview.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import dev.kerion.shardview.connection.ConnectionStore
import dev.kerion.shardview.tools.ShardviewTools
import dev.kerion.shardview.tools.ToolError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CONNECTION = "Name of a Shardview connection, as returned by list_connections."
private const val INDEX = "Index name; comma-separated names and wildcards are allowed."

@Suppress("unused") // Called by the MCP server through reflection.
class ShardviewToolset : McpToolset {
    @McpTool(name = "list_connections")
    @McpDescription("Lists the search clusters configured in Shardview (name, URL, auth type). All Shardview tools are read-only.")
    suspend fun listConnections(): String = tool { listConnections() }

    @McpTool(name = "cluster_health")
    @McpDescription("Returns the _cluster/health of a connection.")
    suspend fun clusterHealth(
        @McpDescription(CONNECTION) connection: String,
    ): String = tool { clusterHealth(connection) }

    @McpTool(name = "list_indices")
    @McpDescription(
        "Lists the indices of a connection with health, status, size in bytes, and their aliases when they have any. " +
            "lucene_docs is the engine's docs.count: it includes the hidden documents of nested fields, so it can be a multiple " +
            "of the real number of documents. Use the count tool for the number of top-level documents.",
    )
    suspend fun listIndices(
        @McpDescription(CONNECTION) connection: String,
    ): String = tool { listIndices(connection) }

    @McpTool(name = "get_mapping")
    @McpDescription("Returns the mapping (field names and types) of an index.")
    suspend fun getMapping(
        @McpDescription(CONNECTION) connection: String,
        @McpDescription(INDEX) index: String,
    ): String = tool { getMapping(connection, index) }

    @McpTool(name = "search")
    @McpDescription(
        "Runs a _search with a query DSL body and returns the raw response. " +
            "size is limited to ${ShardviewTools.MAX_HITS} hits and the response to ${ShardviewTools.MAX_RESPONSE_BYTES} bytes.",
    )
    suspend fun search(
        @McpDescription(CONNECTION) connection: String,
        @McpDescription(INDEX) index: String,
        @McpDescription("""Query DSL body as a JSON object, for example {"query":{"match":{"title":"dune"}},"size":5}.""")
        query: String,
    ): String = tool { search(connection, index, query) }

    @McpTool(name = "count")
    @McpDescription("Counts the documents of an index, optionally those matching a query.")
    suspend fun count(
        @McpDescription(CONNECTION) connection: String,
        @McpDescription(INDEX) index: String,
        @McpDescription("""Optional body as a JSON object, for example {"query":{"term":{"status":"open"}}}.""")
        query: String? = null,
    ): String = tool { count(connection, index, query) }

    @McpTool(name = "get_document")
    @McpDescription("Returns one document by its id. Takes one concrete index name, not wildcards or lists.")
    suspend fun getDocument(
        @McpDescription(CONNECTION) connection: String,
        @McpDescription("One index name, no wildcards.") index: String,
        @McpDescription("Document id.") id: String,
    ): String = tool { getDocument(connection, index, id) }

    private suspend fun tool(block: ShardviewTools.() -> String): String =
        withContext(Dispatchers.IO) {
            try {
                ShardviewTools(ConnectionStore.getInstance()).block()
            } catch (e: ToolError) {
                mcpFail(e.message.orEmpty())
            }
        }
}
