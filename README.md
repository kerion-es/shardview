# Shardview

A free, open-source Elasticsearch and OpenSearch client for JetBrains IDEs that also gives the AI agents connected to the
IDE read-only tools to query your clusters.

- Browse the indices of each connection: health, Lucene document count and size.
- See the mapping of an index.
- Run `_search` queries from a JSON console.
- Let agents list connections, read cluster health, indices and mappings, search, count and fetch documents, through the
  IDE's own MCP server.

Works with Elasticsearch 8/9 and OpenSearch 2/3, in IntelliJ-based IDEs from 2025.2 on.

## Read-only, and how that is enforced

Shardview cannot change your data. Every request, from the tool window and from the agent tools alike, goes through a single
method that checks it against a fixed allowlist before anything leaves the IDE:

| Method      | Path                                                        |
|-------------|-------------------------------------------------------------|
| GET         | `_cat/indices`, `_cat/indices/{index}`, `_cat/aliases`, `_cluster/health` |
| GET         | `{index}/_mapping`, `{index}/_doc/{id}`                     |
| GET, POST   | `{index}/_search`, `{index}/_count`                         |

Anything else, such as `DELETE`, `PUT`, `_bulk`, `_update_by_query` or `_delete_by_query`, is rejected with an error. An index name
never starts with `_`, so endpoints like `_bulk` cannot pass as an index. The allowlist is
[`ReadOnlyGuard`](src/main/kotlin/dev/kerion/shardview/client/ReadOnlyGuard.kt); its tests try write requests against a live
engine of every supported version and check that the data is unchanged.

Agent tools are also bounded: the `size` of a search is capped at 100 and every response is capped at 256 KB.

Passwords and API keys are stored in the IDE password safe, never in the settings files.

## Install

From JetBrains Marketplace: **Settings | Plugins | Marketplace**, search for *Shardview*.

From a build: `./gradlew buildPlugin`, then **Settings | Plugins | ⚙ | Install Plugin from Disk** and pick
`build/distributions/shardview-<version>.zip`.

Then add a connection in **Settings | Tools | Shardview**: a name, the URL (`http://localhost:9200`), and no authentication,
a username and password, or an API key. Put credentials in the fields, not in the URL; a URL with `user:pass@` is rejected.
**Test Connection** checks it.

Default Elasticsearch 8/9 installs serve HTTPS with a self-signed certificate. For such a development cluster, tick
**Do not verify the TLS certificate** in the connection; only do it for servers you trust.

## Connect an agent

The tools are served by the MCP server bundled with the IDE (2025.2 and later):

1. Open **Settings | Tools | MCP Server** and tick **Enable MCP Server**.
2. Connect the agent:
   - **Claude Code**: press **Auto-Configure** next to it in that page, or run
     `claude mcp add --transport sse jetbrains http://127.0.0.1:64342/sse` (use the port that page shows).
   - **JetBrains AI Assistant, Junie and other MCP clients**: add an MCP server in the client's settings with the configuration
     from **Copy SSE Config** (or **Copy Stdio Config** for clients that only start local processes).
3. Ask the agent about your data. It sees the Shardview tools next to the IDE's own.

## Tools

| Tool               | Arguments                        | Returns                                             |
|--------------------|----------------------------------|-----------------------------------------------------|
| `list_connections` |                                  | Name, URL and auth type of each connection          |
| `cluster_health`   | `connection`                     | `_cluster/health`                                   |
| `list_indices`     | `connection`                     | Health, status, `lucene_docs`, size and aliases     |
| `get_mapping`      | `connection`, `index`            | The mapping of the index                            |
| `search`           | `connection`, `index`, `query`   | The raw `_search` response; `query` is query DSL    |
| `count`            | `connection`, `index`, `query`?  | `{"count": n}`                                      |
| `get_document`     | `connection`, `index`, `id`      | The document                                        |

`lucene_docs` is the engine's `docs.count`, which also counts the hidden documents of nested fields; use `count` for the number of
documents. `index` accepts comma-separated names and wildcards (`get_document` takes a single name). Errors come back as tool errors with a message meant for the agent, such as
`Index 'missing' does not exist on 'local'.` or `size must be a number no larger than 100; page with from/search_after for more.`

Examples, from the end-to-end test against Elasticsearch 9:

```
list_connections {}
[{"name":"local","url":"http://127.0.0.1:19200","auth":"none"}]

list_indices {"connection":"local"}
[{"index":"authors","health":"green","status":"open","lucene_docs":23,"size_bytes":7027},
 {"index":"books","health":"green","status":"open","lucene_docs":25,"size_bytes":12849}]

search {"connection":"local","index":"books","query":"{\"query\":{\"match\":{\"title\":\"dune\"}},\"_source\":[\"title\",\"author\"]}"}
{"took":25,"timed_out":false,"_shards":{"total":1,"successful":1,"skipped":0,"failed":0},
 "hits":{"total":{"value":1,"relation":"eq"},"max_score":3.8594427,
 "hits":[{"_index":"books","_id":"1","_score":3.8594427,"_source":{"title":"Dune","author":"Frank Herbert"}}]}}
```

## Development

`bin/check` is the gate: build, unit and platform tests, ktlint, detekt and shellcheck, plus the engine tests and the MCP
end-to-end run against each engine whose Docker image is present. `bin/check --full` runs everything against every
supported engine, pulling the images, and adds the plugin verifier. `bin/estado` shows what was tested last and how it went.
CI runs the full gate against each engine and the verifier against several IDE versions.

## License

[Apache-2.0](LICENSE)
