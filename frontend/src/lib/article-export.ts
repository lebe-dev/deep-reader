// Copy formats for the reader: the article as a Markdown document, and a JSON
// bundle with the article's metadata and enrichment for an agent.

import type { ArticleMeta, ArticlePayload, Progress } from '$lib/types';
import { normalizeEnrichment } from '$lib/components/reader/reader-utils';

const SCHEMA = 'deep-reader/article';
const SCHEMA_VERSION = 1;
const HTTP_URL_RE = /^https?:\/\//i;

/**
 * The article as a Markdown document: title, author/source byline, then the
 * original text. Plain-text articles stay plain; they are still valid Markdown.
 */
export function articleMarkdown(meta: ArticleMeta | undefined, payload: ArticlePayload): string {
	const blocks: string[] = [];
	const title = meta?.title?.trim();
	if (title) blocks.push(`# ${title}`);
	const byline = articleByline(meta);
	if (byline) blocks.push(`> ${byline}`);
	const body = payload.original_text.trim();
	if (body) blocks.push(body);
	return blocks.join('\n\n') + '\n';
}

/**
 * A self-contained JSON bundle for an agent: article metadata, the Markdown
 * body, the full enrichment (including the glossary), and the reading state.
 */
export function articleAgentJson(
	meta: ArticleMeta | undefined,
	payload: ArticlePayload,
	progress?: Progress
): string {
	const article: Record<string, unknown> = {
		id: meta?.id ?? payload.id,
		title: meta?.title ?? '',
		author: meta?.author ?? '',
		source_url: meta?.source_url ?? '',
		source_domain: meta?.source_domain ?? '',
		language: meta?.lang ?? '',
		source_type: payload.source_type ?? meta?.source_type ?? 'article',
		content_format: payload.content_format ?? 'plain',
		status: payload.status,
		summary: payload.summary ?? meta?.summary ?? '',
		llm_model: payload.llm_model ?? meta?.llm_model ?? '',
		created_at: meta?.created_at ?? '',
		enriched_at: meta?.enriched_at,
		token_count: meta?.token_count ?? payload.tokens.length,
		enrichment_coverage: payload.enrichment_coverage
	};
	const bundle: Record<string, unknown> = {
		schema: SCHEMA,
		schema_version: SCHEMA_VERSION,
		article,
		content: { markdown: payload.original_text },
		enrichment: normalizeEnrichment(payload.enrichment)
	};
	if (progress) {
		bundle.reading = { position: progress.position, is_read: progress.is_read };
	}
	return JSON.stringify(bundle, null, 2);
}

/** Author and source domain as one Markdown-safe line, or an empty string. */
function articleByline(meta: ArticleMeta | undefined): string {
	const author = meta?.author?.trim() ?? '';
	const domain = meta?.source_domain?.trim() ?? '';
	const url = meta?.source_url?.trim() ?? '';
	const source = sourceLink(domain, url);
	return [author, source].filter(Boolean).join(' · ');
}

/** The source as a link when it is http(s), else its bare domain. */
function sourceLink(domain: string, url: string): string {
	if (!domain) return HTTP_URL_RE.test(url) ? url : '';
	return HTTP_URL_RE.test(url) ? `[${domain}](${url})` : domain;
}
