# Design

## Context

Android derives the top reading position from the first visible text row and estimates the position within tall rows. The web reader samples visible tokens across the viewport. Both clients store progress locally and use timestamp-based progress synchronization when connected to the server.

## Goals

- Resolve the visual boundary from laid-out text on both clients.
- Preserve the boundary through layout changes, offline use, and the existing progress sync flow.

## Decisions

### Measure the first fully visible line

Use the top of the unobscured reading area as the measurement line. On Android, combine visible lazy-list item bounds with Compose text layout line positions. On the web, use rendered text ranges in the first visible text blocks and account for the visible sticky header and safe area. Limit measurement to the visible area and coalesce scroll updates. Initial restoration and layout changes reproject the saved boundary. Downward reading scroll advances it, and upward scroll retains it.

### Store the boundary as a text position

Add an optional read boundary to the existing progress record. Use a UTF-8 byte offset into the article body so both clients can resolve the same source location after text reflows. Keep the resume position independently because the current web visibility checkpoints and the Android end-of-list shortcut have different semantics from the visual boundary.

Carry the optional boundary through local persistence, the progress payload, and sync. Persist it locally as it advances and batch network updates through the existing progress flow. Commit the latest local value when leaving the article. Order reset with pending writes so a delayed update cannot revive a discarded boundary. An explicit reset clears both positions and the read flag. A completed article uses the read flag to shade the whole body.

### Draw the background at the column level

Resolve the saved source offset to the line containing it and draw the background behind the article column through the top of that line. A column background covers spacing between paragraphs and keeps vocabulary marks and selections legible. Give each reader palette its own read background value.

## Compatibility

Treat an absent boundary as an existing progress record and use its resume position as a provisional estimate. Convert the token position to a source location after the body has loaded. Keep the estimate separate from measured progress so a web checkpoint cannot prevent a subsequent measured boundary from being saved. An explicit empty boundary represents a cleared position. Older clients and servers can continue exchanging the existing progress fields, with exact cross-device restoration available when both sides support the boundary.
