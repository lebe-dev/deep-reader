package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

// GetArticleChat returns the stored Q&A conversation for articleID. If the
// article exists without a chat row yet, an empty conversation is returned.
func (s *SQLite) GetArticleChat(ctx context.Context, articleID string) (model.ArticleChat, error) {
	var messagesJSON, updatedAtStr string
	err := s.db.QueryRowContext(ctx,
		`SELECT messages, updated_at FROM article_chats WHERE article_id=?`, articleID,
	).Scan(&messagesJSON, &updatedAtStr)
	if errors.Is(err, sql.ErrNoRows) {
		var exists int
		if checkErr := s.db.QueryRowContext(ctx, `SELECT 1 FROM articles WHERE id=?`, articleID).Scan(&exists); checkErr != nil {
			if errors.Is(checkErr, sql.ErrNoRows) {
				return model.ArticleChat{}, ports.ErrNotFound
			}
			return model.ArticleChat{}, fmt.Errorf("store: GetArticleChat check article: %w", checkErr)
		}
		return model.ArticleChat{
			ArticleID: articleID,
			Messages:  []model.ChatMessage{},
		}, nil
	}
	if err != nil {
		return model.ArticleChat{}, fmt.Errorf("store: GetArticleChat: %w", err)
	}

	var messages []model.ChatMessage
	if err := json.Unmarshal([]byte(messagesJSON), &messages); err != nil {
		return model.ArticleChat{}, fmt.Errorf("store: GetArticleChat unmarshal %s: %w", articleID, err)
	}
	if messages == nil {
		messages = []model.ChatMessage{}
	}
	updatedAt, err := parseTime(updatedAtStr)
	if err != nil {
		return model.ArticleChat{}, err
	}
	return model.ArticleChat{
		ArticleID: articleID,
		Messages:  messages,
		UpdatedAt: updatedAt,
	}, nil
}

// AppendArticleChat appends msgs to an article's Q&A conversation, trims the
// oldest messages when exceeding model.MaxStoredChatMessages, and guarantees a
// strictly increasing UpdatedAt timestamp so same-second writes never lose LWW.
func (s *SQLite) AppendArticleChat(ctx context.Context, articleID string, msgs ...model.ChatMessage) (model.ArticleChat, error) {
	s.wmu.Lock()
	defer s.wmu.Unlock()

	var existingJSON, existingUpdatedAtStr string
	var existing []model.ChatMessage
	var existingUpdatedAt time.Time

	err := s.write.QueryRowContext(ctx,
		`SELECT messages, updated_at FROM article_chats WHERE article_id=?`, articleID,
	).Scan(&existingJSON, &existingUpdatedAtStr)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return model.ArticleChat{}, fmt.Errorf("store: AppendArticleChat read: %w", err)
	}
	if err == nil {
		if unmarshalErr := json.Unmarshal([]byte(existingJSON), &existing); unmarshalErr != nil {
			return model.ArticleChat{}, fmt.Errorf("store: AppendArticleChat unmarshal %s: %w", articleID, unmarshalErr)
		}
		existingUpdatedAt, err = parseTime(existingUpdatedAtStr)
		if err != nil {
			return model.ArticleChat{}, err
		}
	}

	stamp := now()
	if !existingUpdatedAt.IsZero() && !stamp.After(existingUpdatedAt) {
		stamp = existingUpdatedAt.Add(time.Second)
	}

	combined := make([]model.ChatMessage, 0, len(existing)+len(msgs))
	combined = append(combined, existing...)
	for _, m := range msgs {
		if m.ID == "" {
			m.ID = newID()
		}
		if m.CreatedAt.IsZero() {
			m.CreatedAt = stamp
		} else {
			m.CreatedAt = m.CreatedAt.UTC().Truncate(time.Second)
		}
		combined = append(combined, m)
	}
	if len(combined) > model.MaxStoredChatMessages {
		combined = combined[len(combined)-model.MaxStoredChatMessages:]
	}

	payload, err := json.Marshal(combined)
	if err != nil {
		return model.ArticleChat{}, fmt.Errorf("store: AppendArticleChat marshal: %w", err)
	}

	const q = `INSERT INTO article_chats (article_id, messages, updated_at)
               VALUES (?,?,?)
               ON CONFLICT(article_id) DO UPDATE SET
                   messages=excluded.messages,
                   updated_at=excluded.updated_at`
	if _, err := s.write.ExecContext(ctx, q, articleID, string(payload), fmtTime(stamp)); err != nil {
		if isSQLiteForeignKey(err) {
			return model.ArticleChat{}, ports.ErrNotFound
		}
		return model.ArticleChat{}, fmt.Errorf("store: AppendArticleChat write: %w", err)
	}

	return model.ArticleChat{
		ArticleID: articleID,
		Messages:  combined,
		UpdatedAt: stamp,
	}, nil
}

// UpsertArticleChat stores the full Q&A conversation of an article with LWW
// semantics on UpdatedAt. Returns ErrNotFound when the article does not exist.
func (s *SQLite) UpsertArticleChat(ctx context.Context, chat model.ArticleChat) (bool, error) {
	messages := chat.Messages
	if messages == nil {
		messages = []model.ChatMessage{}
	}
	if len(messages) > model.MaxStoredChatMessages {
		messages = messages[len(messages)-model.MaxStoredChatMessages:]
	}
	for i := range messages {
		if messages[i].ID == "" {
			messages[i].ID = newID()
		}
		messages[i].CreatedAt = messages[i].CreatedAt.UTC().Truncate(time.Second)
	}

	payload, err := json.Marshal(messages)
	if err != nil {
		return false, fmt.Errorf("store: UpsertArticleChat marshal: %w", err)
	}

	s.wmu.Lock()
	defer s.wmu.Unlock()

	var existingUpdatedAtStr string
	err = s.write.QueryRowContext(ctx,
		`SELECT updated_at FROM article_chats WHERE article_id=?`, chat.ArticleID,
	).Scan(&existingUpdatedAtStr)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return false, fmt.Errorf("store: UpsertArticleChat read: %w", err)
	}
	if err == nil {
		existing, parseErr := parseTime(existingUpdatedAtStr)
		if parseErr != nil {
			return false, parseErr
		}
		if !existing.IsZero() && !chat.UpdatedAt.After(existing) {
			slog.Debug("store: article chat upsert rejected by LWW",
				"article_id", chat.ArticleID,
				"incoming_updated_at", chat.UpdatedAt,
				"existing_updated_at", existing,
			)
			return false, nil
		}
	}

	const q = `INSERT INTO article_chats (article_id, messages, updated_at)
               VALUES (?,?,?)
               ON CONFLICT(article_id) DO UPDATE SET
                   messages=excluded.messages,
                   updated_at=excluded.updated_at`
	if _, err := s.write.ExecContext(ctx, q, chat.ArticleID, string(payload), fmtTime(chat.UpdatedAt)); err != nil {
		if isSQLiteForeignKey(err) {
			return false, ports.ErrNotFound
		}
		return false, fmt.Errorf("store: UpsertArticleChat write: %w", err)
	}
	return true, nil
}

// ListArticleChats returns Q&A threads whose updated_at is >= since. On a full
// sync (zero since), cleared empty rows are omitted; on a delta sync they are
// included so conversation clears propagate across devices.
func (s *SQLite) ListArticleChats(ctx context.Context, since time.Time) ([]model.ArticleChat, error) {
	var (
		rows *sql.Rows
		err  error
	)
	if since.IsZero() {
		rows, err = s.db.QueryContext(ctx,
			`SELECT article_id, messages, updated_at FROM article_chats WHERE messages != '[]'`)
	} else {
		rows, err = s.db.QueryContext(ctx,
			`SELECT article_id, messages, updated_at FROM article_chats WHERE updated_at >= ?`,
			fmtTime(since))
	}
	if err != nil {
		return nil, fmt.Errorf("store: ListArticleChats: %w", err)
	}
	defer func() { _ = rows.Close() }()

	out := make([]model.ArticleChat, 0, 8)
	for rows.Next() {
		var chat model.ArticleChat
		var messagesJSON, updatedAtStr string
		if err := rows.Scan(&chat.ArticleID, &messagesJSON, &updatedAtStr); err != nil {
			return nil, fmt.Errorf("store: ListArticleChats scan: %w", err)
		}
		if err := json.Unmarshal([]byte(messagesJSON), &chat.Messages); err != nil {
			return nil, fmt.Errorf("store: ListArticleChats unmarshal %s: %w", chat.ArticleID, err)
		}
		if chat.Messages == nil {
			chat.Messages = []model.ChatMessage{}
		}
		if chat.UpdatedAt, err = parseTime(updatedAtStr); err != nil {
			return nil, err
		}
		out = append(out, chat)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("store: ListArticleChats rows: %w", err)
	}
	return out, nil
}
