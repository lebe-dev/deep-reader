<script lang="ts">
	import { onMount } from 'svelte';
	import { toast } from 'svelte-sonner';
	import * as Card from '$lib/components/ui/card';
	import { Button } from '$lib/components/ui/button';
	import { Input } from '$lib/components/ui/input';
	import { Label } from '$lib/components/ui/label';
	import { Switch } from '$lib/components/ui/switch';
	import { getAudioConfig, updateAudioConfig, testAudioConfig } from '$lib/api';
	import { syncStatus } from '$lib/sync/store.svelte';
	import type { AudioConfigView, AudioConfigPatch, AudioTestResult } from '$lib/types';

	let saved = $state<AudioConfigView | undefined>(undefined);
	let loading = $state(true);
	let busy = $state(false);
	let error = $state('');
	let result = $state<AudioTestResult | undefined>(undefined);
	let baseURL = $state('');
	let model = $state('');
	let outlineModel = $state('');
	let key = $state('');
	let language = $state('en');
	let timestamps = $state(true);
	const disabled = $derived(!syncStatus.online || busy || loading);

	onMount(() => {
		void load();
	});
	async function load() {
		loading = true;
		try {
			const config = await getAudioConfig();
			saved = config;
			baseURL = config.base_url;
			model = config.model;
			outlineModel = config.outline_model;
			language = config.language;
			timestamps = config.include_timestamps;
			error = '';
		} catch {
			error = 'Could not load audio settings.';
		} finally {
			loading = false;
		}
	}
	function preset(provider: 'openrouter' | 'openai') {
		if (provider === 'openrouter') {
			baseURL = 'https://openrouter.ai/api/v1';
			model = 'openai/gpt-transcribe';
			outlineModel = 'openai/gpt-4o-mini';
		} else {
			baseURL = 'https://api.openai.com/v1';
			model = 'whisper-1';
			outlineModel = 'gpt-4o-mini';
		}
	}
	async function save(clearKey = false) {
		busy = true;
		try {
			const patch: AudioConfigPatch = {
				base_url: baseURL,
				model,
				outline_model: outlineModel,
				language,
				include_timestamps: timestamps
			};
			if (key || clearKey) patch.api_key = clearKey ? '' : key;
			saved = await updateAudioConfig(patch);
			key = '';
			error = '';
			toast.success('Audio settings saved.');
		} catch {
			error = 'Could not save audio settings.';
		} finally {
			busy = false;
		}
	}
	async function test() {
		busy = true;
		result = undefined;
		try {
			result = await testAudioConfig({
				base_url: baseURL,
				model,
				language,
				...(key ? { api_key: key } : {})
			});
		} catch {
			result = { status: 'error', message: 'Could not run the connection test.' };
		} finally {
			busy = false;
		}
	}
</script>

{#if !syncStatus.online}<p class="text-muted-foreground text-sm">
		Connect to the server to edit audio settings.
	</p>{/if}
{#if error}<p class="text-destructive text-sm" role="alert">{error}</p>{/if}
{#if saved && (!saved.yt_dlp_available || !saved.ffmpeg_available)}
	<p class="text-amber-600 text-sm" role="status">
		Server-side YouTube transcription requires yt-dlp and ffmpeg on the server.
	</p>
{/if}

<Card.Root>
	<Card.Header
		><Card.Title>Provider</Card.Title><Card.Description
			>Configure the server transcription service.</Card.Description
		></Card.Header
	>
	<Card.Content class="space-y-4">
		<div class="flex gap-2">
			<Button variant="outline" onclick={() => preset('openrouter')} {disabled}>OpenRouter</Button
			><Button variant="outline" onclick={() => preset('openai')} {disabled}>OpenAI</Button>
		</div>
		<div class="space-y-1">
			<Label for="audio-base">Base URL</Label><Input
				id="audio-base"
				bind:value={baseURL}
				{disabled}
			/>
		</div>
		<div class="space-y-1">
			<Label for="audio-model">Transcription model</Label><Input
				id="audio-model"
				bind:value={model}
				{disabled}
			/>
		</div>
		<div class="space-y-1">
			<Label for="audio-outline">Outline model (optional)</Label><Input
				id="audio-outline"
				bind:value={outlineModel}
				{disabled}
			/>
		</div>
		<div class="space-y-1">
			<Label for="audio-key">API key</Label><Input
				id="audio-key"
				type="password"
				bind:value={key}
				{disabled}
				placeholder={saved?.has_key ? 'Leave blank to keep saved key' : 'Enter API key'}
			/>
			{#if saved?.has_key}<div class="flex items-center gap-2 text-xs">
					<span>Saved key: {saved.key_preview}</span><Button
						variant="ghost"
						size="sm"
						onclick={() => save(true)}
						{disabled}>Clear key</Button
					>
				</div>{/if}
		</div>
		<div class="flex gap-2">
			<Button onclick={test} {disabled}>Test connection</Button><Button
				onclick={() => save()}
				{disabled}>Save</Button
			>
		</div>
		{#if result}<p role="status" class="text-sm">
				{result.status === 'ok'
					? 'Connection successful.'
					: (result.message ?? 'Connection test failed.')}
			</p>{/if}
	</Card.Content>
</Card.Root>

<Card.Root>
	<Card.Header><Card.Title>Transcript options</Card.Title></Card.Header>
	<Card.Content class="space-y-4">
		<div class="space-y-1">
			<Label for="audio-language">Language</Label><Input
				id="audio-language"
				bind:value={language}
				{disabled}
				placeholder="en or auto"
			/>
		</div>
		<div class="flex items-center gap-2">
			<Switch id="audio-timestamps" bind:checked={timestamps} {disabled} /><Label
				for="audio-timestamps">Include timestamps</Label
			>
		</div>
	</Card.Content>
</Card.Root>
