<script lang="ts">
	import { onMount, tick } from 'svelte';
	import { liveQuery } from 'dexie';
	import { db } from '$lib/db';
	import type { ArticleMeta } from '$lib/types';
	import { sync } from '$lib/sync/engine';
	import { syncStatus } from '$lib/sync/store.svelte';
	import { ArticleCard, AddArticleDialog } from '$lib/components/library';
	import DeleteDialog from '$lib/components/library/DeleteDialog.svelte';
	import RawResponseDialog from '$lib/components/library/RawResponseDialog.svelte';
	import * as Dialog from '$lib/components/ui/dialog';
	import {
		sortLibrary,
		readingProgressPercent,
		isDiscussion,
		isVideo,
		filterLibrary,
		type LibraryFilter
	} from '$lib/components/library/library-utils';
	import { Button } from '$lib/components/ui/button';
	import { Input } from '$lib/components/ui/input';
	import { Skeleton } from '$lib/components/ui/skeleton';
	import { toast } from 'svelte-sonner';
	import RefreshCwIcon from '@lucide/svelte/icons/refresh-cw';
	import SearchIcon from '@lucide/svelte/icons/search';
	import XIcon from '@lucide/svelte/icons/x';
	import BookOpenIcon from '@lucide/svelte/icons/book-open';
	import WifiOffIcon from '@lucide/svelte/icons/wifi-off';
	import LayoutGridIcon from '@lucide/svelte/icons/layout-grid';
	import FileTextIcon from '@lucide/svelte/icons/file-text';
	import MessagesSquareIcon from '@lucide/svelte/icons/messages-square';
	import VideoIcon from '@lucide/svelte/icons/video';

	// ---------------------------------------------------------------------------
	// Reactive data from IndexedDB via Dexie liveQuery
	// ---------------------------------------------------------------------------

	let articles = $state<ArticleMeta[]>([]);
	let readSet = $state<Set<string>>(new Set());
	let progressMap = $state<Map<string, number>>(new Map());
	let initialLoading = $state(true);
	let deleteArticle = $state<ArticleMeta | null>(null);
	let rawArticle = $state<ArticleMeta | null>(null);
	let summaryArticle = $state<ArticleMeta | null>(null);
	let deleteOpen = $state(false);
	let rawOpen = $state(false);
	let summaryOpen = $state(false);

	onMount(() => {
		try {
			const stored: unknown = JSON.parse(localStorage.getItem(searchHistoryKey) ?? '[]');
			if (Array.isArray(stored)) {
				recentSearches = stored
					.filter((entry): entry is string => typeof entry === 'string' && !!entry.trim())
					.slice(0, 3);
			}
		} catch {
			// Local storage can be unavailable.
		}

		const articlesSub = liveQuery(async () => {
			const [all, progress] = await Promise.all([
				db.articles_meta.orderBy('created_at').reverse().toArray(),
				db.progress.toArray()
			]);
			const read = new Set(progress.filter((p) => p.is_read).map((p) => p.article_id));
			const byId = new Map(all.map((a) => [a.id, a]));
			// Reading-progress percentage per article (unread only; read articles
			// show no bar). Keyed by id so the card can look it up cheaply.
			const percents = new Map<string, number>();
			for (const p of progress) {
				if (read.has(p.article_id)) continue;
				const meta = byId.get(p.article_id);
				if (!meta) continue;
				const percent = readingProgressPercent(p.position, meta.token_count);
				if (percent > 0) percents.set(p.article_id, percent);
			}
			const sorted = sortLibrary(all, read);
			return { sorted, read, percents };
		}).subscribe({
			next({ sorted, read, percents }) {
				articles = sorted;
				readSet = read;
				progressMap = percents;
				initialLoading = false;
			},
			error(err) {
				console.error('[library] articles liveQuery error', err);
				initialLoading = false;
			}
		});

		return () => {
			articlesSub.unsubscribe();
		};
	});

	// ---------------------------------------------------------------------------
	// Filter: articles vs. comment threads vs. video transcripts
	// ---------------------------------------------------------------------------

	let filter = $state<LibraryFilter>('all');
	let titleQuery = $state('');
	let searchOpen = $state(false);
	let searchInput = $state<HTMLInputElement | null>(null);
	let recentSearches = $state<string[]>([]);
	const searchHistoryKey = 'library-title-search-history';

	// A filter tab only appears once the library actually holds that kind of
	// content; until then it would be a button showing the same list.
	const hasDiscussions = $derived(articles.some(isDiscussion));
	const hasVideos = $derived(articles.some(isVideo));

	const filters = $derived.by(() => {
		const list: Array<{ value: LibraryFilter; label: string }> = [
			{ value: 'all', label: 'All' },
			{ value: 'articles', label: 'Articles' }
		];
		if (hasDiscussions) list.push({ value: 'discussions', label: 'Comments' });
		if (hasVideos) list.push({ value: 'videos', label: 'Videos' });
		return list;
	});

	// The active filter can outlive its tab (the last discussion or video
	// record was deleted), so fall back to 'all' while the tab is gone.
	const activeFilter = $derived(filters.some((option) => option.value === filter) ? filter : 'all');
	const visibleArticles = $derived(filterLibrary(articles, activeFilter, titleQuery));

	async function toggleSearch() {
		searchOpen = !searchOpen;
		if (!searchOpen) {
			titleQuery = '';
			return;
		}
		await tick();
		searchInput?.focus();
	}

	function submitSearch(value: string) {
		const query = value.trim();
		if (!query) return;
		titleQuery = query;
		recentSearches = [query, ...recentSearches].slice(0, 3);
		try {
			localStorage.setItem(searchHistoryKey, JSON.stringify(recentSearches));
		} catch {
			// Keep history for this session.
		}
	}

	// ---------------------------------------------------------------------------
	// Sync
	// ---------------------------------------------------------------------------

	let syncing = $state(false);

	async function handleSync() {
		if (syncing) return;
		syncing = true;
		try {
			await sync();
			toast('Library synced.');
		} catch {
			toast.error('Sync failed — check your connection.');
		} finally {
			syncing = false;
		}
	}
</script>

<svelte:head>
	<title>Deep Reader</title>
</svelte:head>

<div class="space-y-4">
	<!-- Header row: title + actions -->
	<div class="flex flex-wrap items-center justify-between gap-3">
		<div class="flex items-center gap-2">
			<h1 class="text-xl font-semibold">Library</h1>
			<!-- Sync status indicator -->
			<div class="text-muted-foreground flex items-center gap-1.5 text-xs">
				{#if !syncStatus.online}
					<WifiOffIcon class="size-3.5" />
					<span>Offline</span>
				{:else if syncStatus.pending > 0}
					<span class="bg-primary size-1.5 rounded-full"></span>
					<span>{syncStatus.pending} pending</span>
				{:else if syncStatus.lastSyncedAt}
					<span class="text-muted-foreground/70">Synced</span>
				{/if}
			</div>
		</div>

		<div class="flex items-center gap-2">
			<Button
				variant="ghost"
				size="icon-sm"
				onclick={handleSync}
				disabled={syncing || !syncStatus.online}
				aria-label="Sync now"
				title="Sync now"
			>
				<RefreshCwIcon class="size-4 {syncing ? 'animate-spin' : ''}" />
			</Button>
			<Button
				variant="ghost"
				size="icon-sm"
				onclick={toggleSearch}
				aria-label="Search library"
				aria-expanded={searchOpen}
				aria-controls={searchOpen ? 'library-search' : undefined}
				title="Search library"
			>
				<SearchIcon class="size-4" />
			</Button>
			<AddArticleDialog />
		</div>
	</div>

	{#if searchOpen}
		<div id="library-search" class="space-y-2">
			<form
				role="search"
				aria-label="Library"
				class="flex items-center gap-2"
				onsubmit={(event) => {
					event.preventDefault();
					submitSearch(titleQuery);
				}}
			>
				<div class="relative min-w-0 flex-1">
					<Input
						bind:ref={searchInput}
						bind:value={titleQuery}
						aria-label="Search titles"
						placeholder="Search titles"
						autocomplete="off"
						enterkeyhint="search"
						class="pr-9"
					/>
					{#if titleQuery}
						<Button
							variant="ghost"
							size="icon-sm"
							class="absolute inset-y-0 my-auto right-1"
							aria-label="Clear search"
							onclick={() => {
								titleQuery = '';
								searchInput?.focus();
							}}
						>
							<XIcon class="size-4" />
						</Button>
					{/if}
				</div>
				<Button type="submit" variant="secondary" disabled={!titleQuery.trim()}>Search</Button>
			</form>
			{#if recentSearches.length}
				<div class="flex flex-wrap gap-1" role="group" aria-label="Recent searches">
					{#each recentSearches as query, index (index)}
						<Button
							variant="outline"
							size="sm"
							class="max-w-full font-normal"
							onclick={() => submitSearch(query)}
						>
							<span class="truncate">{query}</span>
						</Button>
					{/each}
				</div>
			{/if}
		</div>
	{/if}

	{#snippet filterIcon(value: LibraryFilter)}
		{#if value === 'articles'}
			<FileTextIcon class="size-3.5" />
		{:else if value === 'discussions'}
			<MessagesSquareIcon class="size-3.5" />
		{:else if value === 'videos'}
			<VideoIcon class="size-3.5" />
		{:else}
			<LayoutGridIcon class="size-3.5" />
		{/if}
	{/snippet}

	{#if (hasDiscussions || hasVideos) && !initialLoading}
		<div class="flex items-center gap-1" role="group" aria-label="Filter the library">
			{#each filters as option (option.value)}
				<Button
					size="sm"
					variant={activeFilter === option.value ? 'secondary' : 'ghost'}
					class="h-7 gap-1.5 text-xs"
					aria-label={option.label}
					aria-pressed={activeFilter === option.value}
					title={option.label}
					onclick={() => (filter = option.value)}
				>
					{@render filterIcon(option.value)}
					<span class={activeFilter === option.value ? '' : 'hidden sm:inline'}>
						{option.label}
					</span>
				</Button>
			{/each}
		</div>
	{/if}

	{#if initialLoading}
		<div class="space-y-2">
			{#each { length: 4 } as _, i (i)}
				<div class="bg-card space-y-2 rounded-xl border px-4 py-3">
					<div class="flex items-start justify-between gap-2">
						<Skeleton class="h-4 w-3/4" />
						<Skeleton class="h-5 w-16 rounded-full" />
					</div>
					<Skeleton class="h-3 w-1/3" />
				</div>
			{/each}
		</div>
	{:else if titleQuery.trim() && visibleArticles.length === 0}
		<p class="text-muted-foreground py-12 text-center text-sm" role="status">No matching titles.</p>
	{:else if articles.length === 0}
		<div class="flex flex-col items-center justify-center gap-4 py-20 text-center">
			<div class="bg-muted rounded-full p-4">
				<BookOpenIcon class="text-muted-foreground size-8" />
			</div>
			<div class="space-y-1">
				<p class="font-medium">Your library is empty</p>
				<p class="text-muted-foreground text-sm">Add an article URL to get started.</p>
			</div>
			<AddArticleDialog />
		</div>
	{:else if visibleArticles.length === 0}
		<div class="text-muted-foreground py-12 text-center text-sm">
			Nothing here yet — try another filter.
		</div>
	{:else}
		<div class="space-y-2">
			{#each visibleArticles as article (article.id)}
				<ArticleCard
					{article}
					articleHref="/article/{article.id}"
					isRead={readSet.has(article.id)}
					progressPercent={progressMap.get(article.id) ?? 0}
					onDelete={(selected) => {
						deleteArticle = selected;
						deleteOpen = true;
					}}
					onRaw={(selected) => {
						rawArticle = selected;
						rawOpen = true;
					}}
					onSummary={(selected) => {
						summaryArticle = selected;
						summaryOpen = true;
					}}
				/>
			{/each}
		</div>
	{/if}
</div>

{#if deleteArticle}
	<DeleteDialog
		bind:open={deleteOpen}
		articleId={deleteArticle.id}
		articleTitle={deleteArticle.title}
	/>
{/if}
{#if rawArticle}
	<RawResponseDialog bind:open={rawOpen} articleId={rawArticle.id} />
{/if}
<Dialog.Root bind:open={summaryOpen}>
	<Dialog.Content class="max-w-sm">
		<Dialog.Header><Dialog.Title>Summary</Dialog.Title></Dialog.Header>
		<p class="text-muted-foreground text-sm leading-relaxed">{summaryArticle?.summary}</p>
	</Dialog.Content>
</Dialog.Root>
