package store_test

import (
	"context"
	"errors"
	"testing"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

func TestArticleChatRoundTripAndCascade(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/chat-article")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	empty, err := s.GetArticleChat(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticleChat initial: %v", err)
	}
	if len(empty.Messages) != 0 {
		t.Fatalf("initial messages = %d, want 0", len(empty.Messages))
	}

	if _, err := s.GetArticleChat(ctx, "missing-id"); !errors.Is(err, ports.ErrNotFound) {
		t.Fatalf("GetArticleChat missing err = %v, want ErrNotFound", err)
	}

	saved, err := s.AppendArticleChat(ctx, a.ID,
		model.ChatMessage{Role: model.ChatRoleUser, Content: "What is the point?", Quote: "Key claim"},
		model.ChatMessage{Role: model.ChatRoleAssistant, Content: "It explains caching.", Model: "gpt-4o-mini"},
	)
	if err != nil {
		t.Fatalf("AppendArticleChat: %v", err)
	}
	if len(saved.Messages) != 2 || saved.Messages[0].ID == "" || saved.Messages[1].Model != "gpt-4o-mini" {
		t.Fatalf("saved = %+v", saved)
	}

	saved2, err := s.AppendArticleChat(ctx, a.ID,
		model.ChatMessage{Role: model.ChatRoleUser, Content: "Follow-up"},
	)
	if err != nil {
		t.Fatalf("AppendArticleChat second: %v", err)
	}
	if !saved2.UpdatedAt.After(saved.UpdatedAt) {
		t.Fatalf("expected strictly advancing UpdatedAt: %v <= %v", saved2.UpdatedAt, saved.UpdatedAt)
	}
	if len(saved2.Messages) != 3 {
		t.Fatalf("messages = %d, want 3", len(saved2.Messages))
	}

	// LWW: older timestamp is rejected, newer empty slice clears the conversation.
	applied, err := s.UpsertArticleChat(ctx, model.ArticleChat{
		ArticleID: a.ID,
		Messages:  []model.ChatMessage{},
		UpdatedAt: saved2.UpdatedAt.Add(-time.Second),
	})
	if err != nil {
		t.Fatalf("UpsertArticleChat stale: %v", err)
	}
	if applied {
		t.Fatalf("expected stale UpsertArticleChat to be rejected")
	}

	clearStamp := saved2.UpdatedAt.Add(5 * time.Second)
	applied, err = s.UpsertArticleChat(ctx, model.ArticleChat{
		ArticleID: a.ID,
		Messages:  []model.ChatMessage{},
		UpdatedAt: clearStamp,
	})
	if err != nil || !applied {
		t.Fatalf("UpsertArticleChat clear: applied=%v err=%v", applied, err)
	}

	// Full sync omits cleared empty chats; delta sync includes them so clears propagate.
	fullChats, err := s.ListArticleChats(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleChats full: %v", err)
	}
	if len(fullChats) != 0 {
		t.Fatalf("full sync returned %d cleared chats, want 0", len(fullChats))
	}

	deltaChats, err := s.ListArticleChats(ctx, clearStamp)
	if err != nil {
		t.Fatalf("ListArticleChats delta: %v", err)
	}
	if len(deltaChats) != 1 || len(deltaChats[0].Messages) != 0 {
		t.Fatalf("delta sync chats = %+v, want 1 empty record", deltaChats)
	}

	// Deleting the article cascades to article_chats.
	if err := s.DeleteArticle(ctx, a.ID); err != nil {
		t.Fatalf("DeleteArticle: %v", err)
	}
	if _, err := s.GetArticleChat(ctx, a.ID); !errors.Is(err, ports.ErrNotFound) {
		t.Fatalf("after DeleteArticle err = %v, want ErrNotFound", err)
	}
}

func TestSettingsChatPromptPatch(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	custom := "Custom Q&A prompt for {{target_language}}"
	updated, err := s.UpdateSettings(ctx, model.SettingsPatch{ChatPrompt: &custom})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if updated.ChatPrompt != custom {
		t.Fatalf("ChatPrompt = %q, want %q", updated.ChatPrompt, custom)
	}

	got, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings: %v", err)
	}
	if got.ChatPrompt != custom {
		t.Fatalf("persisted ChatPrompt = %q, want %q", got.ChatPrompt, custom)
	}
}
