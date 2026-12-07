# Neighbor stitching (S4-T2)

After reranking, `retrieval-post` adds to each hit the chunks next to it and merges them, so the answer step
gets whole passages. `GET /retrieval-post/retrieve` returns this as `context`, next to the unchanged `results`.

## Rules

- Neighbors are read by `doc_id`, `tenant_id`, the same `version` and `chunk_index` ± `neighbors`. A block never
  crosses a document or version.
- Consecutive chunks become one block; hits that are close together share it.
- The repeated text between two chunks (the chunking overlap) is kept once: the longest suffix of the first that
  starts at a word and begins the second. Matches under 12 characters are ignored.
- The token budget covers the whole context, counted with JTokkit. Hits are placed first, best first; neighbors
  fill what is left, nearest first and best hit first.
- Blocks are ordered by their best hit.

## Response

| Field | Meaning |
|---|---|
| `blocks[]` | `docId`, `version`, `chunkIndexes`, `hitIds`, `tokens`, `text` |
| `tokens`, `tokenBudget` | Used and allowed |
| `droppedHitIds` | Hits that did not fit. A budget smaller than every chunk gives no blocks |
| `neighborsMissing` | `true` if the database could not be read; blocks then hold the hits only |

## Configuration

| Property | `.env` | Default |
|---|---|---|
| `app.stitch.token-budget` | `STITCH_TOKEN_BUDGET` | `2000` |
| `app.stitch.neighbors` | `STITCH_NEIGHBORS` | `1` (0 to 5) |

With chunks of up to 800 tokens, 2000 tokens hold only two or three of the five hits; raise the budget to keep
more of them.
