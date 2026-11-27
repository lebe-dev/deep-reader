# Data Flows

## 1. Ingestion and Two-Stage Enrichment Pipeline

```mermaid
stateDiagram-v2
    [*] --> queued: POST /api/articles
    queued --> fetching: Worker claims article
    fetching --> fetch_failed: Network/parse error
    fetching --> blocked: Bot wall / captcha detected
    fetching --> fetched: Extracted, tokenized, lemmatized
    fetched --> enriching: Enrichment starts
    enriching --> enrich_failed: Retries exhausted
    enriching --> enriched: Validated & saved
    enriched --> topup_queued: Re-enrich (topup)
    enriched --> fetched: Re-enrich (full)
    topup_queued --> enriched: Gaps merged
    fetch_failed --> queued: Manual retry
    blocked --> queued: Manual retry
    enrich_failed --> fetched: Manual retry
```

1. **Ingestion (`internal/ingest`)**: Normalizes the URL, computes a URL hash for deduplication, inserts the article as `queued`, and notifies `enrich.Pool`.
2. **Fetch stage (`internal/enrich`)**:
   - Claims an eligible article (`queued` or crash-stranded `fetching`) via an in-memory `inflight` set.
   - Runs `ports.Extractor` (Hacker News thread router, `markdown.new` chain, or `go-readability`).
   - Checks extracted content against built-in and user-configured bot-wall signatures; if matched, transitions to `blocked` without calling the model provider.
   - Optionally normalizes text, runs `tokenize.Tokenize` to produce byte-offset tokens, and annotates each token with its dictionary lemma via `ports.Lemmatizer`.
   - Saves content and transitions to `fetched` (or `fetch_failed` on error).
3. **Enrich stage (`internal/enrich`)**:
   - Picks up `fetched` (or crash-stranded `enriching`) articles.
   - Optionally generates an English summary (unless `skip_summary` is set).
   - Splits tokens into chunks bounded by `chunk_tokens`, filters out words already present in the user's vocabulary (`internal/enrich/known.go`), and calls `ports.LLMClient` per chunk.
   - Validates and merges sentence translations, difficult words, and multi-word phrases, updating `progress_stage` per chunk.
   - Persists the enrichment payload and transitions to `enriched` (or `enrich_failed` with `raw_llm_response` captured for inspection after `LLMMaxRetries` exponential-backoff attempts).
4. **Re-enrichment**:
   - `full` mode resets the article to `fetched` and re-runs enrichment from scratch.
   - `topup` mode sets `topup_queued`, identifies token spans not covered by existing sentence translations, and merges new translations into the existing payload.

## 2. Vocabulary Capture and Reader Overlay

1. **Passive capture**: Tapping an annotated word or phrase in the reader records a lookup event locally (`applyTranslationLocally`), inserts/updates the `vocab_entries` cache in IndexedDB, and queues a `lookup` event in the outbox.
2. **Manual save**: Long-pressing or right-clicking any word (or selecting a phrase range) creates a `manual_lookup` outbox entry. When online, the sync drain calls `POST /api/translate` to fetch an in-context translation and persists the entry.
3. **Matching & overlay**: Entries are keyed canonically (`internal/vocab`, `frontend/src/lib/vocab/key.ts`) by dictionary lemma (falling back to lowercased surface text). During future article enrichments, known lemmas are excluded from model prompts, and the reader overlays saved vocabulary hints directly onto matching tokens.
4. **Deletion**: Deleting a word at `/words` creates a soft-delete tombstone (`vocab_delete`), which is synced to the server and pruned after its retention window.

## 3. Offline-First Sync

1. On app load, focus, reconnect, or periodic timer, the sync engine drains the IndexedDB `outbox` (batched `lookup` events first, then FIFO for progress, thread collapse, settings, article actions, and manual lookups).
2. After draining, it calls `GET /api/config?since=<last_server_time>` to pull server changes and updates local IndexedDB tables.
3. Reading progress (`PUT /api/articles/:id/progress`) and folded discussion branches (`PUT /api/articles/:id/collapse`) use last-write-wins semantics by client timestamp.

## 4. Public Page Publishing

1. `POST /api/articles/:id/publish` renders an enriched article into a self-contained HTML file with Open Graph metadata (`internal/publish`) and stores a record in `publications` with an unguessable token and configured TTL.
2. `GET /p/:token` serves the static HTML file without authentication while valid, or `404` once expired or revoked (`DELETE /api/articles/:id/publish`).
3. A background sweeper (`RunPublicationSweeper`) periodically removes expired and orphaned HTML files from disk.
