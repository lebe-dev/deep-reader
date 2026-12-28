# Data Flows

## Server YouTube audio extraction

A supported single-video YouTube URL enters the ordinary article queue through the Web UI, Public API, or MCP. The `internal/youtube` router claims it before `markdown.new` and readability. It probes metadata with `yt-dlp`, rejects active streams and over-limit videos, downloads audio, and uses `ffmpeg` to produce sequential 16 kHz mono MP3 chunks. The transcription client sends each chunk to the configured audio provider with compatibility fallbacks; optional chapter outlining and Markdown formatting produce an `audio` source with clickable timestamps. The fetch worker stores this Markdown directly, skipping HTML cleanup, then continues through ordinary enrichment. An error leaves the article `fetch_failed`; the router never scrapes a failed video as HTML. Temporary audio files are deleted when the job exits or is canceled.

## 1. Server Ingestion and Two-Stage Enrichment Pipeline

```mermaid
stateDiagram-v2
    [*] --> queued: POST /api/articles
    queued --> fetching: Worker claims article
    fetching --> fetch_failed: Network/parse error
    fetching --> blocked: Bot wall / captcha detected
    fetching --> fetched: Extracted, tokenized, lemmatized
    fetched --> enriching: Enrichment starts
    enriching --> enrich_failed: A chunk failed permanently
    enriching --> enriched: Validated & saved
    enriched --> topup_queued: Re-enrich (topup)
    enriched --> fetched: Re-enrich (full)
    topup_queued --> enriched: Gaps merged
    fetch_failed --> queued: Manual retry
    blocked --> queued: Manual retry
    enrich_failed --> fetched: Manual retry
```

1. **Ingestion (`internal/ingest`)**: Normalizes the URL, computes a URL hash for deduplication, inserts the article as `queued` and pinned, and notifies `enrich.Pool`. A URL that already exists at a different `ENRICHMENT_VERSION` is re-queued in place instead of duplicated: the stale enrichment is dropped, the stored content is reused, and only an article without text restarts from the fetch stage. Pasted text (`AddText`) skips the fetch stage and is stored `fetched`: for non-audio sources a leading YAML frontmatter block is stripped before hashing, tokenization, and storage, recognized `title`, `author`, and http(s) `source`/`url` fields fill missing metadata, and a paste with frontmatter is stored as Markdown.
2. **Fetch stage (`internal/enrich`)**:
   - Claims an eligible article (`queued` or crash-stranded `fetching`) via an in-memory `inflight` set.
   - Runs `ports.Extractor` (Hacker News thread router, `markdown.new` chain, or `go-readability`). The `markdown.new` -> `go-readability` chain validates extracted prose quality and falls back to `go-readability` (refunding the daily budget unit) when a primary conversion is degraded by navigation chrome, glued links, or a truncated ending.
   - Checks short extracted pages (up to 120 words) against the bot-wall signatures. A user-configured list replaces the built-in one. Detection is skipped for comment threads, which also skip HTML-entity decoding and the optional normalization pass and are stored as Markdown.
   - Optionally normalizes text, runs `tokenize.Tokenize` to produce byte-offset tokens, and annotates each token with its dictionary lemma via `ports.Lemmatizer`.
   - Saves content and transitions to `fetched` (or `fetch_failed` on error).
3. **Enrich stage (`internal/enrich`)**:
   - Picks up `fetched` (or crash-stranded `enriching`) articles.
   - Generates an English summary only when none is stored and `skip_summary` is off; a summary failure is non-terminal and does not block translation.
   - Splits tokens into chunks bounded by `chunk_tokens`, filters out words already present in the user's vocabulary (`internal/enrich/known.go`), and calls `ports.LLMClient` per chunk.
   - Retries each chunk independently with exponential backoff (`LLMMaxRetries`), validates and merges sentence translations, difficult words, and multi-word phrases, persists every successful chunk immediately, and advances `progress_stage` as chunks commit. A permanently failed chunk is skipped so later chunks still run.
   - Persists the final enrichment and transitions to `enriched`, or to `enrich_failed` when at least one chunk never succeeded; `raw_llm_response` is captured for inspection and a retry resumes at the first uncovered chunk.
4. **Re-enrichment**:
   - `full` mode deletes the stored enrichment, resets coverage, moves the article to `fetched`, and re-runs enrichment from scratch (the stored summary is kept).
   - `topup` mode sets `topup_queued`, identifies token spans not covered by existing sentence translations, widens them to whole sentences, applies the same known-vocabulary filtering, and merges new translations into the existing payload. With no uncovered spans it restores `enriched` without calling the provider.

## 2. On-Device Ingestion and Enrichment (Standalone Mode)

Standalone mode runs the same state machine on the device, with Room as the only source of truth:

```mermaid
stateDiagram-v2
    [*] --> queued: addByUrl in LOCAL
    [*] --> fetched: addText in LOCAL
    queued --> fetching: LocalPipelineWorker claims row
    fetching --> fetch_failed: Network or parse error
    fetching --> blocked: Bot-wall signature matched
    fetching --> fetched: Extracted, normalized, tokenized, lemmatized
    fetched --> enriching: Summary and chunked enrichment
    enriching --> enrich_failed: Permanent error or retries exhausted
    enriching --> enriched: All chunks validated and merged
    enriched --> topup_queued: Re-enrich top-up
    enriched --> fetched: Re-enrich full
    topup_queued --> enriched: Gaps merged
    fetch_failed --> queued: Retry
    blocked --> queued: Retry
    enrich_failed --> fetched: Retry resumes remaining chunks
```

1. **Adding content**: `addByUrl` normalizes the link, deduplicates by `url_hash`, inserts a pinned `queued` row, and schedules `LocalPipelineWorker`. `addText` strips a leading YAML frontmatter block from non-audio text, fills missing title, author, and source URL from its recognized fields, derives a title if still empty, marks the payload as Markdown when frontmatter was present (otherwise detects the format), tokenizes and lemmatizes immediately, and writes metadata plus a readable payload as `fetched`, so pasted text can be opened before any network call. A frontmatter-only paste is not stored.
2. **Fetch stage**: the worker extracts through `LocalExtractorRouter`: Hacker News threads from the Algolia items API rendered as Markdown, otherwise `ExtractorChain` (`markdown.new` within the local daily budget with a `Readability4J` fallback). `ExtractorChain` applies the same prose quality-gate fallback to `Readability4J` and preserves word boundaries between adjacent inline links and elements. It checks bot-wall signatures on web content, decodes entities, optionally cleans the body through the active provider, tokenizes and lemmatizes, saves the payload as `fetched`, prefetches Markdown images, and continues into enrichment in the same run.
3. **Enrich stage**: the worker generates a summary, loads the known vocabulary, splits the tokens into chunks, and annotates each unfinished chunk. It commits the merged enrichment, the completed chunk span (`completed_spans_json`), and the `Translating (done/total)` stage to Room after every chunk and stops at the first failed chunk, so a cancelled or retried run resumes at that exact chunk even when finished chunks contain headings or timestamps without sentence translations. The final commit stamps `enriched`, `enriched_at`, `llm_model`, `enrichment_version`, and the coverage.
4. **Top-up**: uncovered spans are widened to whole sentences and sent to the provider in chunk-sized batches; the answer is merged into the stored enrichment. `retry_stage` preserves `topup_queued` across interruptions and failures so a retry resumes top-up rather than full enrichment.
5. **Failures**: a permanent error or an exhausted retry budget keeps completed chunks, sets `enrich_failed`, and stores the error and the truncated provider output for offline inspection. Manual retry skips fetching whenever stored text already exists and resumes at the failed chunk or top-up batch.
6. **Translation queue**: a manually saved term without a translation joins `pending_translations`; `LocalTranslationWorker` drains the queue through the same provider client and writes the answer back into `vocab_entries`.

### Mixed device and server processing

Settings > Processing selects a side for each stage in server mode: download (fetch and extract) and processing (normalization, summary, translations). The choice is copied to the local `local_pipeline` marker of a new article, so articles created earlier keep their route.

1. **Download on the device, process on the server** (`local_fetch`): `LocalPipelineWorker` extracts the page, stores the body as `fetched`, prefetches its images, and queues an `import_article` outbox entry without calling a model. The import asks the server to run the optional normalization pass, and the server then summarizes and enriches the article.
2. **Download on the server, process on the device** (`local_enrich`): the device calls `POST /api/articles/extract` and receives the page without a stored article. It normalizes, tokenizes, summarizes, and enriches locally, then imports the finished article.
3. **Download and process on the device** (`local_all`): the device does both stages and imports the finished article. Pasted text and video transcripts follow this route when processing is assigned to the device, because they have no download stage.
4. **Upload**: the `import_article` payload carries the local ULID, so the server row keeps the same id. Pin, reading progress, folded branches, and Q&A are replayed after the import; the local marker is cleared only when the server confirms the article. If the import endpoint is missing, the dispatcher falls back to `POST /api/articles` and the server re-fetches or re-enriches the article.
5. **Failures**: when the chosen side is unreachable, the downloaded text is kept. A later foreground, reconnect, periodic sync, or outbox drain retries the missing stage; a full pull never deletes a local-pipeline row whose upload is still queued.

## 3. Vocabulary Capture and Reader Overlay

1. **Passive capture**: Tapping an annotated word or phrase in the reader records a lookup event. Server mode merges the entry locally and queues a `lookup` event in the outbox; standalone mode counts the span through `local_lookup_dedupe` and increments the stored count directly.
2. **Manual save**: Long-pressing or right-clicking any word (or selecting a phrase range) saves the term at once. Server mode queues a `manual_lookup` when no translation is known and the drain calls `POST /api/translate`; standalone mode inserts a `pending_translations` row and schedules the translation worker.
3. **Matching & overlay**: Entries are keyed canonically (`internal/vocab`, `frontend/src/lib/vocab/key.ts`, `core/vocab/VocabKey.kt`) by dictionary lemma (falling back to lowercased surface text). During future article enrichments, with vocabulary assistance on, each prompt receives at most 200 known terms that actually occur in the chunk, and a post-pass drops already-known words and phrases from the stored enrichment (sentence translations are untouched). The reader overlays saved vocabulary hints directly onto matching tokens.
4. **Deletion**: Deleting a word at `/words` removes the local entry, queues a soft-delete tombstone (`vocab_delete`) in server mode, and drops any pending translation in standalone mode.

## 4. Offline-First Sync (Server Mode)

1. On app load, foreground, reconnect, mode change, or the periodic timer, the sync engine drains the outbox (batched `lookup` events first, then FIFO for progress, thread collapse, settings, article actions, imports, and manual lookups).
2. After draining, it calls `GET /api/config?since=<last_server_time>` to pull server changes and updates the local Room tables. A full pull also removes articles absent from the server.
3. Reading progress (`PUT /api/articles/:id/progress`), folded discussion branches (`PUT /api/articles/:id/collapse`), and Q&A conversation threads (`PUT /api/articles/:id/chat`) use last-write-wins semantics by timestamp, including empty message lists when a conversation is cleared.
4. After a Markdown payload is committed, the client prefetches its images into the persistent image cache, so the article stays readable with its images offline.
5. Standalone mode never reaches the server: the same triggers wake the on-device pipeline and the translation worker when Room holds queued work.

## 5. Mode Transitions

### Server to standalone

1. The pre-flight reports cached and total articles, missing bodies, outbox size, and connectivity.
2. The migration optionally syncs pending changes and downloads the missing bodies plus their images while the session is still valid.
3. It cancels both sync workers, attempts a best-effort logout with a two-second cap, and commits one transaction: untranslated `manual_lookup` rows become `pending_translations`, the outbox, cursor, server info, Sentry config, and public links are cleared, and `url_hash` is rebuilt from the source URL or the pasted text.
4. The credentials switch to `LOCAL` non-cancellably after the transaction. Article bodies, progress, folded branches, vocabulary, settings, and cached images stay untouched.

### Standalone to server, merge

1. `ServerConnectService` probes, sets up, or logs in against the candidate server through a client bound to that address, so the local library is not cleared by a failed attempt.
2. Every local article is uploaded through `POST /api/articles/import` with its text, tokens, enrichment, summary, model, and timestamps. A `201` insert and a `200` dedupe hit both return the canonical server article. An oversized body, an article without text or tokens, or a server without the endpoint falls back to `POST /api/articles`, which ingests and enriches it again.
3. The local pin, reading progress, and folded branches are replayed against the returned server id.
4. Vocabulary is uploaded as idempotent lookup events in batches, and the reading and prompt settings are optionally patched.
5. Only after every step succeeds does the client cancel local work, clear pending translations, lookup dedupe rows, the outbox, and the sync cursor, write the session, schedule periodic sync, and run a full sync. Any failure stops before this step, so nothing is deleted locally.

### Standalone to server, start fresh

One transaction clears the library, vocabulary, pending queues, lookup dedupe rows, sync state, and outbox; the session is written next and a full sync starts from the server library.

## 6. Backup Export and Restore

1. The user picks a destination through `ActivityResultContracts.CreateDocument("application/zip")`. The exporter streams `manifest.json`, `settings.json`, `providers.json`, `vocab.json`, `lookups.json`, and one `articles/<id>.json` entry per article, so heap follows the largest single body.
2. The archive contains library data, synced settings, device preferences, provider metadata, and counted lookup spans. It never contains the session token, the server URL, the account name, or provider API keys.
3. On import the client validates the manifest and entry names, rejects oversized or unexpected entries, and previews the article, word, and provider counts.
4. Merge keeps the local library and resolves conflicts per row: articles by `url_hash` or stored id with the local enriched body winning, progress and folded branches by timestamp, vocabulary by entry key with the higher count and the newest detail. Replace clears the library tables and restores the archive inside one transaction.

## 7. Audio Transcription (Android)

A YouTube link becomes a readable article through an on-device job queue that ends in the same two-stage enrichment pipeline as any other content.

```mermaid
flowchart TD
    A["Share sheet or library: YouTube link"] --> B["TranscriptionRepository: queued job"]
    B --> C["YoutubeTranscriptionWorker (foreground dataSync)"]
    C --> D["yt-dlp: probe and download audio"]
    D --> E["FFmpeg: 16 kHz mono MP3, 20-minute chunks"]
    E --> F["AudioTranscriptionClient: Whisper per chunk"]
    F --> G["TranscriptOutliner: sections when the creator published none"]
    G --> H["TranscriptFormatter: chapters and timestamp links"]
    H --> I["Atomic handoff"]
    I --> J["SERVER: add_text outbox row"]
    I --> K["LOCAL: Room article"]
    J --> L["Server enrichment"]
    K --> M["LocalPipelineScheduler enrichment"]
    L --> N["GET /api/config delta sync"]
    M --> O["Reader with vocabulary overlays"]
    N --> O
```

1. **Entry**: the add sheet or the share sheet validates the link through `YouTubeUrl`, and `TranscriptionRepository` writes a `queued` job before enqueuing it. The queue is serial, so a second video waits instead of competing for memory and downloads.
2. **Extract**: yt-dlp reads the metadata, rejects livestreams and videos over four hours, and checks free space. The smallest sufficient audio stream is downloaded with progress reporting, then FFmpeg transcodes it to 16 kHz mono 32 kbps MP3 and splits it into 20-minute chunks.
3. **Transcribe**: each chunk goes to the configured Whisper endpoint (OpenAI-compatible or OpenRouter) with the tail of the previous chunk as a continuity prompt, and the returned segment timestamps are shifted by the chunk offset. Every finished chunk is checkpointed in `transcription_jobs`, so a retry resumes at the first unfinished chunk.
4. **Outline**: creator chapters with more than one section are used as-is. Otherwise, when the audio config names an outline model, `TranscriptOutliner` sends the transcript to the same provider in windows and receives section starts with short titles, which are merged and clamped to the video timeline. Any provider failure keeps the creator chapters and never fails the job.
5. **Format**: `TranscriptFormatter` drops overlapping chunk boundaries, groups segments by chapter, breaks paragraphs on pauses and length, and prefixes each chapter heading and paragraph with a clickable `[MM:SS]` link. The result is Markdown.
6. **Handoff**: server mode writes an `add_text` outbox row with the author and `source_type = audio` in the transaction that deletes the job, then drains; standalone mode stores the article in Room and schedules the local pipeline. The temporary audio directory is removed once the transaction commits, before any follow-up scheduling or sync runs.
7. **Enrichment and sync**: the transcript runs through the regular pipeline (summary, chunked translations, known-vocabulary filtering). Server mode pulls the enriched body through the delta sync; standalone mode enriches on the device. The transcript then appears under the Videos filter and opens in the reader, where its chapters and timestamps behave like ordinary Markdown, and its chapter headings form a table of contents before the body.
8. **Failures**: a failed run keeps the completed stages and chunks, marks the job `failed` with a display-safe reason, and offers a retry that resumes at the failed step - skipping probing once metadata is stored, skipping downloading when the finished raw audio is already on disk, skipping FFmpeg when unfinished chunk files exist, skipping every finished Whisper chunk (even if missing audio had to be rebuilt), and keeping generated outline chapters. Cancellation stops the yt-dlp or FFmpeg process and removes the job audio.

## 8. Public Page Publishing

1. `POST /api/articles/:id/publish` renders an enriched article into a self-contained HTML file with Open Graph metadata (`internal/publish`) and stores a record in `publications` with an unguessable token and configured TTL. An article has at most one publication: publishing again mints a new token, stores it, and deletes the previous page file.
2. `GET /p/:token` serves the static HTML file without authentication while valid, or `404` once expired or revoked (`DELETE /api/articles/:id/publish`).
3. A background sweeper (`RunPublicationSweeper`) periodically removes expired and orphaned HTML files from disk.

## 9. Interactive Article Q&A

1. The reader opens the Q&A sheet from the article header or from a sentence's action menu, which pre-attaches the covering sentence (or surrounding sentence fallback) as a quote.
2. In server mode (web, iOS, and connected Android), `POST /api/articles/:id/chat` resolves the active model provider, renders `settings.chat_prompt` (falling back to the built-in template), attaches the article metadata, truncated body, and recent turns, and streams incremental `delta` events over Server-Sent Events followed by a `done` event carrying the persisted `ArticleChat`.
3. In Android standalone mode, `ChatRepository` builds the same multi-turn prompt on the device and streams directly from `ChatCompletionsClient`, saving the completed user and assistant turns into Room (`article_chats`).
4. Conversation threads sync via `GET /api/config` (`chats`) using LWW on `updated_at`; clearing a thread writes an empty `messages` list with a monotonically advancing timestamp and syncs via `PUT /api/articles/:id/chat`.
