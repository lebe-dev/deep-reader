<script lang="ts">
	import { tick } from 'svelte';
	import * as Dialog from '$lib/components/ui/dialog';
	import * as Tabs from '$lib/components/ui/tabs';
	import { Button } from '$lib/components/ui/button';
	import { Input } from '$lib/components/ui/input';
	import { Textarea } from '$lib/components/ui/textarea';
	import { enqueueAddArticle, enqueueAddArticleText } from '$lib/sync/engine';
	import { syncStatus } from '$lib/sync/store.svelte';
	import { isYouTubeVideoUrl } from './library-utils';
	import { toast } from 'svelte-sonner';
	import PlusIcon from '@lucide/svelte/icons/plus';
	import Loader2Icon from '@lucide/svelte/icons/loader-2';
	import SparklesIcon from '@lucide/svelte/icons/sparkles';
	import TriangleAlertIcon from '@lucide/svelte/icons/triangle-alert';

	// Internal-only open state — this dialog owns its visibility; the trigger
	// button below opens it. Not a prop: there is no parent control.
	let open = $state(false);
	// Which input the dialog is showing: a URL to fetch, or raw pasted text.
	let mode = $state<'url' | 'text'>('url');

	// markdown.new daily budget (undefined until first sync, or when disabled).
	const budget = $derived(syncStatus.markdownBudget);
	const budgetActive = $derived(!!budget?.enabled && budget.daily_limit > 0);
	const articlesLeft = $derived(budget?.articles_remaining ?? 0);
	const budgetExhausted = $derived(budgetActive && articlesLeft <= 0);

	let url = $state('');
	const youtubeVideo = $derived(isYouTubeVideoUrl(url));
	const audioReady = $derived(
		!!syncStatus.serverInfo?.audio_configured &&
			!!syncStatus.serverInfo?.yt_dlp_available &&
			!!syncStatus.serverInfo?.ffmpeg_available
	);
	let text = $state('');
	let title = $state('');
	// Optional link back to the original article, stored as metadata (text mode).
	let sourceUrl = $state('');
	let urlInput = $state<HTMLInputElement | null>(null);
	let titleInput = $state<HTMLInputElement | null>(null);
	let submitting = $state(false);
	let validationError = $state('');

	function validateUrl(value: string): string {
		const trimmed = value.trim();
		if (!trimmed) return 'URL is required.';
		try {
			const parsed = new URL(trimmed);
			if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
				return 'Only http:// and https:// URLs are allowed.';
			}
		} catch {
			return 'Please enter a valid URL.';
		}
		return '';
	}

	// validateTextMode returns the first problem with the text-mode fields: the
	// pasted text is required, the source URL is optional but must be valid when
	// present.
	function validateTextMode(): string {
		if (!text.trim()) return 'Text is required.';
		if (sourceUrl.trim()) return validateUrl(sourceUrl);
		return '';
	}

	function handleInput() {
		if (validationError) {
			validationError = mode === 'url' ? validateUrl(url) : validateTextMode();
		}
	}

	async function handleModeChange(value: string) {
		mode = value as 'url' | 'text';
		validationError = '';
		await tick();
		if (mode === 'url') {
			urlInput?.focus();
		} else {
			titleInput?.focus();
		}
	}

	async function handleSubmit(e: SubmitEvent) {
		e.preventDefault();

		if (mode === 'url') {
			const trimmed = url.trim();
			validationError = validateUrl(trimmed);
			if (validationError) return;

			submitting = true;
			try {
				await enqueueAddArticle(trimmed);
				toast('Article added — syncing in the background.');
				resetFields();
				open = false;
			} catch {
				toast.error('Failed to queue article. Try again.');
			} finally {
				submitting = false;
			}
			return;
		}

		validationError = validateTextMode();
		if (validationError) return;
		const trimmedText = text.trim();

		submitting = true;
		try {
			await enqueueAddArticleText(trimmedText, title.trim(), sourceUrl.trim());
			toast('Text added — syncing in the background.');
			resetFields();
			open = false;
		} catch {
			toast.error('Failed to queue text. Try again.');
		} finally {
			submitting = false;
		}
	}

	function resetFields() {
		url = '';
		text = '';
		title = '';
		sourceUrl = '';
	}

	function handleOpenChange(value: boolean) {
		if (!value) {
			resetFields();
			validationError = '';
			mode = 'url';
		}
		open = value;
	}

	const canSubmit = $derived(mode === 'url' ? !!url.trim() : !!text.trim());
</script>

<Button onclick={() => (open = true)} class="gap-2">
	<PlusIcon class="size-4" />
	Add
</Button>

<Dialog.Root {open} onOpenChange={handleOpenChange}>
	<!--
		This is the only dialog that autofocuses an input, so it is the only one that
		summons the mobile keyboard on open. The keyboard arrives a beat *after* the
		dialog is painted, and the browser then scrolls the visual viewport to reveal
		the focused field — a vertically centred dialog visibly jumps upwards. Pinning
		it near the top on narrow screens means there is nothing left to scroll, so
		the position it opens at is the position it stays at. Centred from `sm:` up,
		where no keyboard is involved.
	-->
	<Dialog.Content
		class="top-[calc(env(safe-area-inset-top)+1rem)] flex max-h-[calc(100dvh-env(safe-area-inset-top)-2rem)] max-w-md translate-y-0 flex-col sm:top-1/2 sm:max-h-[90vh] sm:-translate-y-1/2"
	>
		<Dialog.Header class="shrink-0">
			<Dialog.Title>Add to library</Dialog.Title>
			<Dialog.Description>
				{#if mode === 'url'}
					Paste a URL to add an article to your library. It will be processed in the background.
				{:else}
					Paste the raw text of an article. It will be processed in the background — no fetching.
				{/if}
			</Dialog.Description>
		</Dialog.Header>

		<Tabs.Root value={mode} onValueChange={handleModeChange} class="min-h-0 flex-1">
			<Tabs.List class="w-full shrink-0">
				<Tabs.Trigger value="url">Link</Tabs.Trigger>
				<Tabs.Trigger value="text">Text</Tabs.Trigger>
			</Tabs.List>

			<form onsubmit={handleSubmit} class="flex min-h-0 flex-1 flex-col">
				<Tabs.Content value="url" class="flex-1 overflow-y-auto px-1 py-1">
					<div class="space-y-4">
						<div class="space-y-1.5">
							<Input
								bind:ref={urlInput}
								type="url"
								placeholder="https://example.com/article"
								bind:value={url}
								oninput={handleInput}
								disabled={submitting}
								aria-invalid={!!validationError || undefined}
								aria-describedby={validationError ? 'add-error' : undefined}
								autofocus
							/>
							{#if validationError}
								<p id="add-error" class="text-destructive text-xs">{validationError}</p>
							{/if}
						</div>
						{#if youtubeVideo}
							{#if audioReady}
								<p class="text-muted-foreground text-xs">
									YouTube audio will be transcribed on the server.
								</p>
							{:else}
								<p class="text-amber-600 text-xs" role="status">
									YouTube transcription is not set up on the server. <a
										href="/settings?tab=audio"
										class="underline">Open Audio settings</a
									>
								</p>
							{/if}
						{/if}

						{#if budgetActive}
							{#if budgetExhausted}
								<div
									class="bg-muted text-muted-foreground flex items-start gap-2 rounded-md p-2.5 text-xs"
									role="status"
								>
									<TriangleAlertIcon class="mt-0.5 size-3.5 shrink-0 text-amber-500" />
									<span>
										markdown.new daily limit reached ({budget!.daily_limit} units). New articles will
										use the built-in extractor until it resets (UTC midnight).
									</span>
								</div>
							{:else}
								<div class="text-muted-foreground flex items-center gap-1.5 text-xs">
									<SparklesIcon class="size-3.5 shrink-0" />
									<span>
										~{articlesLeft}
										{articlesLeft === 1 ? 'conversion' : 'conversions'} left today via markdown.new
										<span class="text-muted-foreground/60"
											>({budget!.units_remaining}/{budget!.daily_limit} units)</span
										>
									</span>
								</div>
							{/if}
						{/if}
					</div>
				</Tabs.Content>
				<Tabs.Content value="text" class="flex-1 overflow-y-auto px-1 py-1">
					<div class="space-y-3">
						<Input
							bind:ref={titleInput}
							type="text"
							placeholder="Title (optional)"
							bind:value={title}
							disabled={submitting}
							autofocus
						/>
						<Input
							type="url"
							placeholder="Original article URL (optional)"
							bind:value={sourceUrl}
							oninput={handleInput}
							disabled={submitting}
						/>
						<Textarea
							placeholder="Paste the article text here…"
							bind:value={text}
							oninput={handleInput}
							disabled={submitting}
							aria-invalid={!!validationError || undefined}
							aria-describedby={validationError ? 'add-error' : undefined}
							class="max-h-60 min-h-40 resize-none"
						/>
						{#if validationError}
							<p id="add-error" class="text-destructive text-xs">{validationError}</p>
						{/if}
					</div>
				</Tabs.Content>

				<Dialog.Footer class="shrink-0 pt-4">
					<Button
						type="button"
						variant="outline"
						onclick={() => handleOpenChange(false)}
						disabled={submitting}
					>
						Cancel
					</Button>
					<Button type="submit" disabled={submitting || !canSubmit}>
						{#if submitting}
							<Loader2Icon class="size-4 animate-spin" />
						{/if}
						Add
					</Button>
				</Dialog.Footer>
			</form>
		</Tabs.Root>
	</Dialog.Content>
</Dialog.Root>
