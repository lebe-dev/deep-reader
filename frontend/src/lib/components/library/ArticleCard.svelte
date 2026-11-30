<script lang="ts">
	import { Badge } from '$lib/components/ui/badge';
	import { Button } from '$lib/components/ui/button';
	import * as DropdownMenu from '$lib/components/ui/dropdown-menu';
	import * as Dialog from '$lib/components/ui/dialog';
	import type { ArticleMeta } from '$lib/types';
	import DeleteDialog from '$lib/components/library/DeleteDialog.svelte';
	import RawResponseDialog from '$lib/components/library/RawResponseDialog.svelte';
	import { enqueueRetry, enqueuePin, enqueueSetRead, enqueueResetProgress } from '$lib/sync/engine';
	import { isVideo, isDiscussion } from '$lib/components/library/library-utils';
	import { toast } from 'svelte-sonner';
	import RefreshCwIcon from '@lucide/svelte/icons/refresh-cw';
	import FileTextIcon from '@lucide/svelte/icons/file-text';
	import TrashIcon from '@lucide/svelte/icons/trash-2';
	import ExternalLinkIcon from '@lucide/svelte/icons/external-link';
	import GlobeIcon from '@lucide/svelte/icons/globe';
	import MessagesSquareIcon from '@lucide/svelte/icons/messages-square';
	import VideoIcon from '@lucide/svelte/icons/video';
	import PinIcon from '@lucide/svelte/icons/pin';
	import EllipsisVerticalIcon from '@lucide/svelte/icons/ellipsis-vertical';
	import AlignLeftIcon from '@lucide/svelte/icons/align-left';
	import LoaderCircleIcon from '@lucide/svelte/icons/loader-circle';
	import CheckCheckIcon from '@lucide/svelte/icons/check-check';
	import CircleIcon from '@lucide/svelte/icons/circle';
	import RotateCcwIcon from '@lucide/svelte/icons/rotate-ccw';

	interface Props {
		article: ArticleMeta;
		articleHref: string;
		isRead?: boolean;
		/** Reading-progress percentage [0,100]; 0 hides the progress bar. */
		progressPercent?: number;
	}

	let { article, articleHref, isRead = false, progressPercent = 0 }: Props = $props();

	let deleteOpen = $state(false);
	let rawOpen = $state(false);
	let summaryOpen = $state(false);

	const isFailed = $derived(
		article.status === 'fetch_failed' ||
			article.status === 'enrich_failed' ||
			article.status === 'blocked'
	);

	// A raw LLM response is only captured for enrichment-stage decode failures.
	const canViewRaw = $derived(article.status === 'enrich_failed');

	const statusVariant = $derived.by(() => {
		if (article.status === 'enriched') return 'default' as const;
		if (isFailed) return 'destructive' as const;
		return 'secondary' as const;
	});

	const statusLabel = $derived.by(() => {
		switch (article.status) {
			case 'queued':
				return 'Queued';
			case 'fetching':
				return 'Fetching…';
			case 'fetched':
				return 'Content fetched';
			case 'enriching':
				return 'Processing…';
			case 'enriched':
				return 'Ready';
			case 'fetch_failed':
				return 'Fetch failed';
			case 'enrich_failed':
				return 'Process failed';
			case 'blocked':
				return 'Blocked';
		}
	});

	// In-flight pipeline states (everything between ingestion and the terminal
	// enriched/failed states). For these the card shows live processing info.
	const isProcessing = $derived(
		article.status === 'queued' ||
			article.status === 'fetching' ||
			article.status === 'fetched' ||
			article.status === 'enriching'
	);

	// Prefer the worker's fine-grained stage label ("Translating (3/5)") over the
	// generic status label ("Processing…") when one is set.
	const processingLabel = $derived(article.progress_stage?.trim() || statusLabel);

	const failedMessage = $derived.by(() => {
		switch (article.status) {
			case 'fetch_failed':
				return 'Could not fetch the original content.';
			case 'blocked':
				return 'The site returned a bot-verification / captcha page instead of the article.';
			default:
				return 'Could not process the article.';
		}
	});

	const safeSourceUrl = $derived(
		article.source_url && /^https?:\/\//i.test(article.source_url) ? article.source_url : null
	);

	function formatDate(iso: string): string {
		return new Date(iso).toLocaleDateString(undefined, {
			month: 'short',
			day: 'numeric',
			year: 'numeric'
		});
	}

	async function handleRetry(e: MouseEvent) {
		e.stopPropagation();
		try {
			await enqueueRetry(article.id);
			toast('Retry queued.');
		} catch {
			toast.error('Failed to queue retry.');
		}
	}

	async function handleTogglePin(e: MouseEvent) {
		e.stopPropagation();
		const next = !article.pinned;
		try {
			await enqueuePin(article.id, next);
			toast(next ? 'Pinned to top.' : 'Unpinned.');
		} catch {
			toast.error('Failed to update pin.');
		}
	}

	async function handleToggleRead() {
		const next = !isRead;
		try {
			await enqueueSetRead(article.id, next);
			toast(next ? 'Marked as read.' : 'Marked as unread.');
		} catch {
			toast.error('Failed to update read status.');
		}
	}

	async function handleResetProgress() {
		try {
			await enqueueResetProgress(article.id);
			toast('Reading progress reset.');
		} catch {
			toast.error('Failed to reset progress.');
		}
	}

	// Show the reading-progress bar only for partially-read, not-yet-finished
	// articles (an unread article the user has started). Read articles show none.
	const showProgress = $derived(!isRead && progressPercent > 0 && progressPercent < 100);

	// A comment thread reads very differently from an article, so the card says
	// so at a glance instead of leaving the domain as the only hint.
	const discussion = $derived(isDiscussion(article));

	// Video transcripts look like articles but come from spoken content, so the
	// card marks them with a video icon.
	const video = $derived(isVideo(article));
</script>

<div
	class="bg-card group relative rounded-xl px-4 pt-2 pb-3 {isProcessing
		? 'card-processing'
		: article.pinned
			? 'border-primary/40 border'
			: 'border-border border'}"
>
	<div class="flex items-center justify-between gap-3">
		<div class="min-w-0 flex-1">
			{#if article.status === 'enriched'}
				<a
					href={articleHref}
					class="line-clamp-2 text-base leading-snug font-medium transition-colors
						{isRead ? 'text-muted-foreground hover:text-foreground' : 'hover:text-primary'}"
				>
					{article.title || 'Untitled'}
				</a>
			{:else}
				<span class="text-muted-foreground line-clamp-2 text-base leading-snug font-medium">
					{article.title || 'Untitled'}
				</span>
			{/if}
			{#if article.author}
				<p class="text-muted-foreground mt-0.5 truncate text-xs">{article.author}</p>
			{/if}
		</div>
		<div class="flex shrink-0 items-center gap-1">
			{#if article.status !== 'enriched'}
				<Badge variant={statusVariant} class="gap-1 rounded-md">
					{#if isProcessing}
						<LoaderCircleIcon class="size-3 animate-spin" />
					{/if}
					{processingLabel}
				</Badge>
			{/if}
			<!-- Actions menu: always visible (touch devices have no hover, so a
			     hover-revealed trigger would be unreachable). -->
			<DropdownMenu.Root>
				<DropdownMenu.Trigger>
					{#snippet child({ props })}
						<Button
							{...props}
							size="icon-sm"
							variant="ghost"
							onclick={(e: MouseEvent) => e.stopPropagation()}
							class="text-muted-foreground"
							aria-label="Article actions"
						>
							<EllipsisVerticalIcon class="size-4" />
						</Button>
					{/snippet}
				</DropdownMenu.Trigger>
				<DropdownMenu.Content align="end" class="min-w-44">
					<DropdownMenu.Item onclick={handleTogglePin} class="gap-2">
						<PinIcon class="size-4" fill={article.pinned ? 'currentColor' : 'none'} />
						{article.pinned ? 'Unpin' : 'Pin to top'}
					</DropdownMenu.Item>
					{#if article.status === 'enriched'}
						<DropdownMenu.Item onclick={handleToggleRead} class="gap-2">
							{#if isRead}
								<CircleIcon class="size-4" />
								Mark as unread
							{:else}
								<CheckCheckIcon class="size-4" />
								Mark as read
							{/if}
						</DropdownMenu.Item>
						{#if progressPercent > 0}
							<DropdownMenu.Item onclick={handleResetProgress} class="gap-2">
								<RotateCcwIcon class="size-4" />
								Reset reading progress
							</DropdownMenu.Item>
						{/if}
					{/if}
					{#if article.summary}
						<DropdownMenu.Item onclick={() => (summaryOpen = true)} class="gap-2">
							<AlignLeftIcon class="size-4" />
							Summary
						</DropdownMenu.Item>
					{/if}
					<DropdownMenu.Separator />
					<DropdownMenu.Item
						onclick={() => (deleteOpen = true)}
						class="text-destructive focus:text-destructive gap-2"
					>
						<TrashIcon class="size-4" />
						Delete
					</DropdownMenu.Item>
				</DropdownMenu.Content>
			</DropdownMenu.Root>

			<!-- Pin indicator pinned to the edge, shown only for pinned articles (a
			     quick-unpin shortcut). Pinning is done via the actions menu. -->
			{#if article.pinned}
				<Button
					size="icon-sm"
					variant="ghost"
					onclick={handleTogglePin}
					aria-label="Unpin article"
					title="Unpin"
					class="text-primary"
				>
					<PinIcon class="size-3.5" fill="currentColor" />
				</Button>
			{/if}
		</div>
	</div>

	{#if isFailed}
		<div class="bg-destructive/10 text-destructive mt-2 rounded-md px-3 py-2 text-xs">
			{#if article.error}
				<span class="line-clamp-2">{article.error}</span>
			{:else}
				{failedMessage}
			{/if}
		</div>
	{/if}

	<div class="text-muted-foreground mt-1.5 flex items-center gap-2 text-xs">
		{#if article.public_url}
			<!-- The article is published: the globe both signals that and opens the
				 public page. target="_blank" is what the source-domain link above
				 already uses — on the desktop it opens a tab, and in the Capacitor
				 app it hands the URL to the system browser. -->
			<a
				href={article.public_url}
				target="_blank"
				rel="noopener noreferrer"
				onclick={(e: MouseEvent) => e.stopPropagation()}
				class="hover:text-foreground shrink-0 transition-colors"
				title="Open the public page"
				aria-label="Open the public page"
			>
				<GlobeIcon class="size-3.5" />
			</a>
		{/if}
		<!-- One icon per content kind, so the card says what it holds without
		     relying on the domain alone. -->
		{#if discussion}
			<span
				class="text-muted-foreground/80 shrink-0"
				title="Comment thread"
				aria-label="Comment thread"
			>
				<MessagesSquareIcon class="size-3.5" />
			</span>
		{:else if video}
			<span
				class="text-muted-foreground/80 shrink-0"
				title="Video transcript"
				aria-label="Video transcript"
			>
				<VideoIcon class="size-3.5" />
			</span>
		{:else}
			<span class="text-muted-foreground/80 shrink-0" title="Article" aria-label="Article">
				<FileTextIcon class="size-3.5" />
			</span>
		{/if}
		{#if article.source_domain && safeSourceUrl}
			<a
				href={safeSourceUrl}
				target="_blank"
				rel="noopener noreferrer"
				class="hover:text-foreground flex items-center gap-1 truncate transition-colors"
			>
				{article.source_domain}
				<ExternalLinkIcon class="size-3 shrink-0" />
			</a>
		{:else if article.source_domain}
			<span class="truncate">{article.source_domain}</span>
		{/if}
		<span class="shrink-0">{formatDate(article.created_at)}</span>

		{#if canViewRaw || isFailed}
			<div class="ml-auto flex items-center gap-1">
				{#if canViewRaw}
					<Button
						size="sm"
						variant="ghost"
						onclick={(e: MouseEvent) => {
							e.stopPropagation();
							rawOpen = true;
						}}
						class="h-6 text-xs"
						title="View the raw LLM response"
					>
						<FileTextIcon class="size-3" />
						Raw
					</Button>
				{/if}
				{#if isFailed}
					<Button size="sm" variant="secondary" onclick={handleRetry} class="h-6 text-xs">
						<RefreshCwIcon class="size-3" />
						Retry
					</Button>
				{/if}
			</div>
		{/if}
	</div>

	{#if showProgress}
		<!-- Reading-progress bar: how far the reader got before stopping. -->
		<div
			class="bg-muted mt-2.5 h-1 w-full overflow-hidden rounded-full"
			role="progressbar"
			aria-valuenow={progressPercent}
			aria-valuemin={0}
			aria-valuemax={100}
			aria-label="Reading progress"
		>
			<div class="bg-primary/60 h-full rounded-full" style="width: {progressPercent}%"></div>
		</div>
	{/if}
</div>

<DeleteDialog bind:open={deleteOpen} articleId={article.id} articleTitle={article.title} />

{#if canViewRaw}
	<RawResponseDialog bind:open={rawOpen} articleId={article.id} />
{/if}

{#if article.summary}
	<Dialog.Root bind:open={summaryOpen}>
		<Dialog.Content class="max-w-sm">
			<Dialog.Header>
				<Dialog.Title>Summary</Dialog.Title>
			</Dialog.Header>
			<p class="text-muted-foreground text-sm leading-relaxed">{article.summary}</p>
		</Dialog.Content>
	</Dialog.Root>
{/if}

<style>
	.card-processing {
		border: 2px solid transparent;
		background:
			linear-gradient(var(--card), var(--card)) padding-box,
			linear-gradient(
					90deg,
					oklch(0.5 0.1 242) 0%,
					oklch(0.58 0.13 280) 40%,
					oklch(0.54 0.11 220) 60%,
					oklch(0.5 0.1 242) 100%
				)
				border-box;
		background-size:
			100% 100%,
			200% 100%;
		animation: card-border-shimmer 3s linear infinite;
	}

	@keyframes card-border-shimmer {
		from {
			background-position:
				0 0,
				200% center;
		}
		to {
			background-position:
				0 0,
				-200% center;
		}
	}
</style>
