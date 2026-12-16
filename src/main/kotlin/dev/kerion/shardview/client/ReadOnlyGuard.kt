package dev.kerion.shardview.client

/**
 * The read-only promise: every request goes through [check] before it leaves the IDE, and only these pass.
 *
 * - `GET _cat/indices`, `GET _cat/indices/{index}`, `GET _cat/aliases`, `GET _cluster/health`
 * - `GET {index}/_mapping`
 * - `GET|POST {index}/_search`, `GET|POST {index}/_count`
 * - `GET {index}/_doc/{id}`
 *
 * An index never starts with `_`, so `_bulk`, `_update_by_query` and the like cannot pose as one.
 */
object ReadOnlyGuard {
    private val index = Regex("""[^_/\\?#%\s"<>|][^/\\?#%\s"<>|]*""")
    private val documentId = Regex("""[^/\\?#\s]+""")
    private val readsWithBody = setOf("_search", "_count")
    private val indexReads = readsWithBody + "_mapping"
    private val clusterReads = setOf(listOf("_cat", "indices"), listOf("_cat", "aliases"), listOf("_cluster", "health"))

    fun check(
        method: String,
        pathAndQuery: String,
    ) {
        if (!isAllowed(method, pathAndQuery)) {
            throw ReadOnlyViolation("Shardview is read-only: $method /${pathAndQuery.trimStart('/')} is not an allowed request.")
        }
    }

    fun isAllowed(
        method: String,
        pathAndQuery: String,
    ): Boolean {
        if ('#' in pathAndQuery) return false
        val segments = pathAndQuery.substringBefore('?').removePrefix("/").split('/')
        return when (method) {
            "GET" -> isAllowedGet(segments)
            "POST" -> segments.size == 2 && isIndex(segments[0]) && segments[1] in readsWithBody
            else -> false
        }
    }

    private fun isAllowedGet(s: List<String>): Boolean {
        val head = s.dropLast(1)
        val last = s.last()
        return s in clusterReads ||
            head == listOf("_cat", "indices") &&
            isIndex(last) ||
            head.size == 1 &&
            isIndex(head[0]) &&
            last in indexReads ||
            head.size == 2 &&
            isIndex(head[0]) &&
            head[1] == "_doc" &&
            isDocumentId(last)
    }

    private fun isIndex(segment: String) = index.matches(segment) && segment != "." && segment != ".."

    private fun isDocumentId(segment: String) = documentId.matches(segment) && segment != "." && segment != ".."
}

class ReadOnlyViolation(
    message: String,
) : SearchException(message)
