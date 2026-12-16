# /// script
# requires-python = ">=3.11"
# dependencies = ["mcp>=1.9,<2"]
# ///
"""Call one tool on the IDE's MCP server, as an external MCP client would.

Usage: mcp_call.py SSE_URL TOOL [JSON_ARGUMENTS]
Prints the tool's text output; exits 2 if the tool is not listed, 1 if the call is an error.
"""

import asyncio
import json
import sys

from mcp import ClientSession
from mcp.client.sse import sse_client


async def call(url: str, tool: str, arguments: dict[str, object]) -> int:
    async with sse_client(url) as (read, write), ClientSession(read, write) as session:
        await session.initialize()
        listed = {t.name for t in (await session.list_tools()).tools}
        if tool not in listed:
            print(f"tool {tool} not listed; server has: {sorted(listed)}", file=sys.stderr)
            return 2
        result = await session.call_tool(tool, arguments)
        for content in result.content:
            print(getattr(content, "text", content))
        return 1 if result.isError else 0


def main() -> None:
    url, tool = sys.argv[1], sys.argv[2]
    arguments = json.loads(sys.argv[3]) if len(sys.argv) > 3 else {}
    sys.exit(asyncio.run(call(url, tool, arguments)))


if __name__ == "__main__":
    main()
