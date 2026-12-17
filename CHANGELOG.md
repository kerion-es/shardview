# Changelog

## 0.1.1

- The connection list no longer uses a platform API that is scheduled for removal.

## 0.1.0

First release.

- Connections to Elasticsearch 8/9 and OpenSearch 2/3, with no authentication, username and password, or API key; secrets in
  the IDE password safe; optional skipping of TLS verification for development clusters.
- Tool window: indices with health, document count and size; the mapping of an index; a `_search` console.
- Read-only MCP tools for agents connected to the IDE's MCP server: `list_connections`, `cluster_health`, `list_indices`,
  `get_mapping`, `search`, `count` and `get_document`.
- Every request is checked against an allowlist of read endpoints before it is sent; writes are rejected.
