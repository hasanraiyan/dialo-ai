# On-device semantic search for Dialo

## What runs on the phone

Users can search their existing call notes and transcripts by meaning from Android Call History. The phone runs the embedding model, builds the index, ranks matches, and opens the original records. The whole flow works in airplane mode. It needs no API key, base URL, backend endpoint, or MCP server.

## Model settings

Add an **Embedding model** row to **Settings → AI → Models**, alongside Chat, Live voice, Image, and Speech-to-text. Offer models that can run inside the Android app. Start with one compact multilingual model and evaluate it on the connected Samsung, including English, Hindi, and Hinglish queries. Bundle its tokenizer and model with the app so the first search can work offline.

Use the existing settings pattern to store the local model selection. Before adding a second model, check APK size, memory use, indexing speed, and search quality on representative devices.

## Index and storage

- Use the encrypted Android `CallRecords` store as the source of truth. Split transcripts at speaker boundaries, retain timestamps, and index notes and summaries separately.
- Store vectors in an app-private encrypted index backed by `SecretStore`. Keep a reference to each source record and chunk so results can display the original excerpt. Keep the index out of cloud backups and diagnostic logs.
- Run the first backfill in the background. Reindex edited records and delete their vectors when the records are deleted. Use source revisions to make interrupted work safe to retry.
- When the embedding model changes, build a new index from the saved records. Keep the current model and index active until the new index is ready, then switch them together. If rebuilding fails, keep the current index and allow a retry. Keep keyword search available throughout.

## Where search appears

- **Call History:** Add a search field with matching calls, excerpts, and timestamps. A tap opens the source record.
- **Dialo Chat:** Add a local search action that displays the same results in chat. The query and excerpts stay inside the app. Test assistant-generated answers only with an on-device chat model before adding automatic tool routing.

## Build order and acceptance

1. Run a candidate embedding model entirely on the phone and check memory use and latency.
2. Build the encrypted index and wire it to record creation, edits, and deletion.
3. Add the Call History search UI and the local chat action.
4. Test in airplane mode. Confirm that “Who promised to send the invoice?” finds “I’ll email you the bill tomorrow,” that tapping the result opens the correct call, and that deleting the call removes its match. Verify that interrupted indexing and model switching preserve saved records and keep search usable.
