# Dialo semantic search plan

## Model settings

Add **Embedding model** to **Settings → AI → Models**, alongside Chat assistant, Live voice, Image generation, Image edit, and Speech-to-text. Reuse the existing provider and model picker. Store the embedding selection independently so changing it affects only semantic search.

- Extend the capability definitions and persisted selections in `AiStore.kt` and surface the new row in `AiSettingsScreen.kt`.
- Offer `BAAI/bge-m3` under Superlinked SIE once an embeddings probe confirms that the selected account can return a dense vector. Curate compatible IDs for the preset. For custom providers, validate the chosen model with a short synthetic input before saving it.
- Let users enable or disable semantic indexing from the embedding settings. Before the first hosted indexing run, explain that searchable notes, transcript excerpts, and search queries go to the selected provider. Use the existing credential handling for that provider.

## Storage and indexing

- Keep existing Android call records as the source of truth. Store the search index on the same device in an app-private file encrypted through `SecretStore`. Store vectors, call IDs, source type, transcript offsets, and a source revision. Read excerpts from the call record when displaying results.
- Index call notes, summaries, and transcript chunks in background work. Split transcripts at speaker boundaries where possible and retain timestamps. Backfill existing records after opt-in. Deduplicate by call ID, chunk ID, source revision, and model configuration so retries are safe.
- Record the provider, model ID, vector dimension, and chunking version with the index. When these change, build a fresh index and switch to it once it is ready. Delete vectors when the corresponding record is deleted, and provide an action to clear the index.

## Search experience

Add a search field to Android call history. Embed the query with the selected model, rank chunks by cosine similarity, and group results by call. Show the call date, best matching excerpt, and timestamp when available. Keep ordinary keyword search available while indexing or when the provider is unavailable.

Start with exact similarity over the local index. Measure index size and search latency on a representative call history before choosing a dedicated vector database. Add Postgres with pgvector only if website or cross-device search becomes a requirement, with per-user access control and deletion tied to the source records.

## Implementation order and acceptance

1. **Picker and provider** — Confirm the selected model returns dense embeddings. Verify the new choice survives an app restart and existing saved model choices still load.
2. **Encrypted index** — Backfill synthetic call records, verify that edits and deletions update the index, and retry an interrupted indexing run without duplicating entries. Verify that switching models never compares vectors from different models.
3. **Call history search** — Confirm that a query such as “Who promised to send the invoice?” finds a call containing “I’ll email you the bill tomorrow.” Verify that tapping the result opens the correct call and that keyword search still works when the embedding provider is unavailable.
