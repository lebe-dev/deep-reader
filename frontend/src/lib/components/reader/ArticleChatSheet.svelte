<script lang="ts">
	import { onDestroy, tick } from 'svelte';
	import { browser } from '$app/environment';
	import { liveQuery } from 'dexie';
	import * as Sheet from '$lib/components/ui/sheet';
	import { Button } from '$lib/components/ui/button';
	import { db } from '$lib/db';
	import { ApiError, OfflineError, streamArticleChat } from '$lib/api';
	import { clearSession } from '$lib/auth/store.svelte';
	import { enqueueClearChat } from '$lib/sync/engine';
	import { syncStatus } from '$lib/sync/store.svelte';
	import { scrollBehavior } from '$lib/a11y';
	import type { ArticleChat, ChatMessage } from '$lib/types';
	import { parseChatMarkdown, type InlineSpan } from './chat-markdown';
	import SendIcon from '@lucide/svelte/icons/send';
	import SquareIcon from '@lucide/svelte/icons/square';
	import TrashIcon from '@lucide/svelte/icons/trash';
	import XIcon from '@lucide/svelte/icons/x';
	import QuoteIcon from '@lucide/svelte/icons/quote';
	import WifiOffIcon from '@lucide/svelte/icons/wifi-off';
	import BotIcon from '@lucide/svelte/icons/bot';

	interface Props {
		open: boolean;
		articleId: string;
		articleTitle: string;
		pendingQuote: string | null;
		lang: string;
		onDismissQuote: () => void;
	}

	let {
		open = $bindable(false),
		articleId,
		articleTitle,
		pendingQuote,
		lang,
		onDismissQuote
	}: Props = $props();

	let storedMessages = $state<ChatMessage[]>([]);
	let questionDraft = $state('');
	let isStreaming = $state(false);
	let optimisticUser = $state<{ question: string; quote?: string } | null>(null);
	let streamingAnswer = $state('');
	let errorMessage = $state<string | null>(null);

	let abortController: AbortController | null = null;
	let scrollContainer = $state<HTMLElement | null>(null);
	let textareaEl = $state<HTMLTextAreaElement | null>(null);

	const latestModel = $derived.by(() => {
		for (let i = storedMessages.length - 1; i >= 0; i--) {
			if (storedMessages[i].model) return storedMessages[i].model;
		}
		return null;
	});

	const canSend = $derived(
		!isStreaming && syncStatus.online && questionDraft.trim().length > 0 && articleId !== ''
	);

	const suggestions = $derived(
		pendingQuote
			? ['Explain this sentence in context', 'Break down the grammar and vocabulary here']
			: ['Summarize the core argument', 'What are the key takeaways?']
	);

	$effect(() => {
		if (!browser || !articleId) {
			storedMessages = [];
			return;
		}
		const id = articleId;
		const sub = liveQuery(() => db.article_chats.get(id)).subscribe({
			next(chat: ArticleChat | undefined) {
				storedMessages = chat?.messages ?? [];
			},
			error(err) {
				console.error('[chat] article_chats liveQuery error', err);
			}
		});
		return () => sub.unsubscribe();
	});

	$effect(() => {
		if (!open) return;
		void tick().then(() => {
			scrollToBottom();
			textareaEl?.focus();
		});
	});

	async function scrollToBottom() {
		await tick();
		if (!scrollContainer) return;
		scrollContainer.scrollTo({
			top: scrollContainer.scrollHeight,
			behavior: scrollBehavior()
		});
	}

	function parseErrorMessage(err: unknown): string {
		if (err instanceof OfflineError) {
			return 'You are offline. Reconnect to ask questions.';
		}
		if (err instanceof ApiError) {
			if (err.status === 401) {
				void clearSession();
				return 'Your session expired. Sign in again.';
			}
			if (err.status === 429) {
				return 'Too many questions in a short period; wait a moment and try again.';
			}
			try {
				const parsed = JSON.parse(err.body) as { error?: string };
				if (parsed.error) return parsed.error;
			} catch {
				// Use raw message fallback below.
			}
			return err.body || `Request failed (${err.status}).`;
		}
		if (err instanceof Error && err.message) {
			return err.message;
		}
		return 'Could not reach the model provider; try again.';
	}

	async function submitQuestion(textOverride?: string) {
		const question = (textOverride ?? questionDraft).trim();
		if (!question || isStreaming || !syncStatus.online || !articleId) return;

		const quote = pendingQuote?.trim() || undefined;
		errorMessage = null;
		questionDraft = '';
		if (quote) onDismissQuote();

		isStreaming = true;
		optimisticUser = { question, quote };
		streamingAnswer = '';
		void scrollToBottom();

		const controller = new AbortController();
		abortController = controller;
		const targetArticleId = articleId;

		try {
			let persistedChat: ArticleChat | null = null;
			await streamArticleChat(
				targetArticleId,
				{ question, quote },
				{
					onDelta(delta) {
						streamingAnswer += delta;
						void scrollToBottom();
					},
					onDone(chat) {
						persistedChat = chat;
					}
				},
				controller.signal
			);
			if (persistedChat) {
				await db.article_chats.put(persistedChat);
			}
			optimisticUser = null;
			streamingAnswer = '';
			void scrollToBottom();
		} catch (err) {
			const aborted =
				typeof err === 'object' &&
				err !== null &&
				(err as { name?: unknown }).name === 'AbortError';
			if (!aborted) {
				errorMessage = parseErrorMessage(err);
				questionDraft = question;
			}
			optimisticUser = null;
			streamingAnswer = '';
		} finally {
			if (abortController === controller) {
				abortController = null;
			}
			isStreaming = false;
		}
	}

	function stopStream() {
		abortController?.abort();
	}

	async function handleClear() {
		if (!articleId || isStreaming) return;
		errorMessage = null;
		await enqueueClearChat(articleId);
	}

	function handleKeydown(event: KeyboardEvent) {
		if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
			event.preventDefault();
			void submitQuestion();
		}
	}

	onDestroy(() => {
		abortController?.abort();
	});
</script>

{#snippet renderSpans(spans: InlineSpan[])}
	{#each spans as span}
		{#if span.kind === 'code'}
			<code class="bg-muted rounded px-1 py-0.5 font-mono text-[0.85em]">{span.text}</code>
		{:else if span.kind === 'strong'}
			<strong class="font-semibold">{span.text}</strong>
		{:else if span.kind === 'em'}
			<em class="italic">{span.text}</em>
		{:else}
			{span.text}
		{/if}
	{/each}
{/snippet}

{#snippet renderAssistantMarkdown(text: string)}
	{@const blocks = parseChatMarkdown(text)}
	<div class="flex flex-col gap-2.5 text-sm leading-relaxed" {lang}>
		{#each blocks as block}
			{#if block.kind === 'heading'}
				<p class="font-semibold">{@render renderSpans(block.spans)}</p>
			{:else if block.kind === 'blockquote'}
				<blockquote class="border-muted-foreground/40 text-muted-foreground border-l-2 pl-3 italic">
					{@render renderSpans(block.spans)}
				</blockquote>
			{:else if block.kind === 'code'}
				<pre class="bg-muted overflow-x-auto rounded-md p-3 font-mono text-xs leading-normal"><code
						>{block.code}</code
					></pre>
			{:else if block.kind === 'list'}
				{#if block.ordered}
					<ol class="flex list-decimal flex-col gap-1 pl-5">
						{#each block.items as item}
							<li>{@render renderSpans(item)}</li>
						{/each}
					</ol>
				{:else}
					<ul class="flex list-disc flex-col gap-1 pl-5">
						{#each block.items as item}
							<li>{@render renderSpans(item)}</li>
						{/each}
					</ul>
				{/if}
			{:else}
				<p>{@render renderSpans(block.spans)}</p>
			{/if}
		{/each}
	</div>
{/snippet}

<Sheet.Root bind:open>
	<Sheet.Content
		side="bottom"
		class="flex h-[82dvh] max-h-[85dvh] flex-col gap-0 rounded-t-2xl px-0"
	>
		<Sheet.Header class="border-border shrink-0 border-b px-6 pt-4 pr-14 pb-3">
			<div class="flex items-center justify-between gap-2">
				<div class="min-w-0">
					<Sheet.Title class="truncate text-base">Ask about article</Sheet.Title>
					{#if latestModel}
						<p class="text-muted-foreground mt-0.5 flex items-center gap-1 font-mono text-xs">
							<BotIcon class="size-3 shrink-0" />
							<span class="truncate">{latestModel}</span>
						</p>
					{:else if articleTitle}
						<p class="text-muted-foreground mt-0.5 truncate text-xs">{articleTitle}</p>
					{/if}
				</div>
				{#if storedMessages.length > 0 && !isStreaming}
					<Button
						variant="ghost"
						size="sm"
						onclick={handleClear}
						class="text-muted-foreground hover:text-destructive h-8 shrink-0 gap-1.5 px-2.5 text-xs"
						title="Clear conversation"
					>
						<TrashIcon class="size-3.5" />
						Clear
					</Button>
				{/if}
			</div>
		</Sheet.Header>

		<div
			bind:this={scrollContainer}
			class="min-h-0 flex-1 overflow-y-auto px-4 py-4 sm:px-6"
			role="log"
			aria-live="polite"
		>
			<div class="mx-auto flex w-full max-w-2xl flex-col gap-4">
				{#if storedMessages.length === 0 && !optimisticUser}
					<div class="flex flex-col items-center gap-3 py-8 text-center">
						<p class="text-muted-foreground max-w-sm text-sm">
							Ask anything about this article, its arguments, vocabulary, or a specific passage.
						</p>
						{#if syncStatus.online}
							<div class="mt-1 flex flex-wrap justify-center gap-2">
								{#each suggestions as prompt}
									<button
										type="button"
										onclick={() => submitQuestion(prompt)}
										class="bg-muted/60 hover:bg-muted text-foreground rounded-full border px-3 py-1.5 text-xs transition-colors"
									>
										{prompt}
									</button>
								{/each}
							</div>
						{/if}
					</div>
				{/if}

				{#each storedMessages as msg (msg.id)}
					{#if msg.role === 'user'}
						<div class="ml-auto flex max-w-[88%] flex-col items-end gap-1.5">
							{#if msg.quote}
								<blockquote
									class="border-primary/40 bg-muted/50 text-muted-foreground rounded-md border-l-2 px-3 py-1.5 text-xs italic"
									lang="en"
								>
									{msg.quote}
								</blockquote>
							{/if}
							<div
								class="bg-primary text-primary-foreground rounded-2xl rounded-br-sm px-3.5 py-2 text-sm leading-relaxed whitespace-pre-wrap"
							>
								{msg.content}
							</div>
						</div>
					{:else}
						<div
							class="bg-muted/45 mr-auto w-full max-w-[94%] rounded-2xl rounded-bl-sm border px-4 py-3"
						>
							{@render renderAssistantMarkdown(msg.content)}
						</div>
					{/if}
				{/each}

				{#if optimisticUser}
					<div class="ml-auto flex max-w-[88%] flex-col items-end gap-1.5">
						{#if optimisticUser.quote}
							<blockquote
								class="border-primary/40 bg-muted/50 text-muted-foreground rounded-md border-l-2 px-3 py-1.5 text-xs italic"
								lang="en"
							>
								{optimisticUser.quote}
							</blockquote>
						{/if}
						<div
							class="bg-primary text-primary-foreground rounded-2xl rounded-br-sm px-3.5 py-2 text-sm leading-relaxed whitespace-pre-wrap"
						>
							{optimisticUser.question}
						</div>
					</div>
					<div
						class="bg-muted/45 mr-auto w-full max-w-[94%] rounded-2xl rounded-bl-sm border px-4 py-3"
					>
						{#if streamingAnswer}
							{@render renderAssistantMarkdown(streamingAnswer)}
						{:else}
							<p class="text-muted-foreground animate-pulse text-sm">Thinking…</p>
						{/if}
					</div>
				{/if}

				{#if errorMessage}
					<div
						class="border-destructive/40 bg-destructive/10 text-destructive rounded-lg border px-3.5 py-2.5 text-xs"
						role="alert"
					>
						{errorMessage}
					</div>
				{/if}
			</div>
		</div>

		<div
			class="border-border shrink-0 border-t px-4 pt-3 pb-[max(1rem,env(safe-area-inset-bottom))] sm:px-6"
		>
			<div class="mx-auto flex w-full max-w-2xl flex-col gap-2">
				{#if pendingQuote}
					<div
						class="bg-muted/60 flex items-start justify-between gap-2 rounded-lg border px-3 py-2 text-xs"
					>
						<div class="flex min-w-0 items-start gap-2">
							<QuoteIcon class="text-muted-foreground mt-0.5 size-3.5 shrink-0" />
							<p class="text-muted-foreground line-clamp-2 italic" lang="en">{pendingQuote}</p>
						</div>
						<button
							type="button"
							onclick={onDismissQuote}
							class="text-muted-foreground hover:text-foreground shrink-0 rounded p-0.5"
							aria-label="Remove quoted passage"
						>
							<XIcon class="size-3.5" />
						</button>
					</div>
				{/if}

				{#if !syncStatus.online}
					<div class="text-muted-foreground flex items-center gap-1.5 text-xs">
						<WifiOffIcon class="size-3.5 shrink-0" />
						<span>Offline - saved answers remain readable; reconnect to ask new questions.</span>
					</div>
				{/if}

				<form
					class="flex items-end gap-2"
					onsubmit={(e) => {
						e.preventDefault();
						void submitQuestion();
					}}
				>
					<textarea
						bind:this={textareaEl}
						bind:value={questionDraft}
						onkeydown={handleKeydown}
						rows={2}
						maxlength={2000}
						disabled={isStreaming || !syncStatus.online}
						placeholder={syncStatus.online
							? 'Ask a question about this article…'
							: 'Connect to the internet to ask a question…'}
						class="border-input bg-background ring-offset-background placeholder:text-muted-foreground focus-visible:ring-ring min-h-[2.75rem] max-h-32 flex-1 resize-none rounded-xl border px-3 py-2 text-sm focus-visible:ring-2 focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-50"
					></textarea>
					{#if isStreaming}
						<Button
							type="button"
							variant="secondary"
							size="icon"
							onclick={stopStream}
							aria-label="Stop generating"
							title="Stop generating"
							class="size-10 shrink-0 rounded-xl"
						>
							<SquareIcon class="size-4" />
						</Button>
					{:else}
						<Button
							type="submit"
							size="icon"
							disabled={!canSend}
							aria-label="Send question"
							title="Send question"
							class="size-10 shrink-0 rounded-xl"
						>
							<SendIcon class="size-4" />
						</Button>
					{/if}
				</form>
			</div>
		</div>
	</Sheet.Content>
</Sheet.Root>
