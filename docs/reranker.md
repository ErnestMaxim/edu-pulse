# Reranker (S4-T1)

`retrieval-post` takes a wide set of candidates from the vector search, lets a cross-encoder score each one
against the question, and keeps the best few.

```
GET /retrieval-post/retrieve?q=...&tenant=...&filter=...
        |
        |-- retrieval-pre /search?limit=<top-N>   normalize, filter, tenant scope
        |-- reranker /rerank                      one score per candidate
        '-- best <top-k>
```

## Endpoint

| Parameter | Required | Meaning |
|---|---|---|
| `q` | yes | The question |
| `tenant` | no | See [metadata-filtering.md](metadata-filtering.md) |
| `filter` | no | See [metadata-filtering.md](metadata-filtering.md) |
| `rerank` | no | `true` (default) or `false`, to see the order of the vector search |

```
curl "http://localhost:8080/retrieval-post/retrieve?q=Who+must+appoint+a+data+protection+officer&tenant=_shared"
```

The answer says whether it was reranked (`reranked`), with which `model`, how many `candidates` there were, how
long the reranker took (`rerankMillis`), and for each result its `vectorScore`, `rerankScore` and
`originalRank`.

A request that retrieval-pre refuses (bad filter, empty question) is answered with its status and message. If
retrieval-pre cannot be reached, the answer is 503.

## Configuration

| Property | Environment (service) | `.env` (compose) | Default |
|---|---|---|---|
| `app.rerank.enabled` | `APP_RERANK_ENABLED` | `RERANK_ENABLED` | `true` |
| `app.rerank.top-n` | `APP_RERANK_TOP_N` | `RERANK_TOP_N` | `20` |
| `app.rerank.top-k` | `APP_RERANK_TOP_K` | `RERANK_TOP_K` | `5` |
| `app.rerank.timeout` | `APP_RERANK_TIMEOUT` | `RERANK_TIMEOUT` | `10s` |
| `app.rerank.url` | `APP_RERANK_URL` | set in compose | `http://localhost:8090` |
| `app.rerank.model` | `APP_RERANK_MODEL` | `RERANK_MODEL` | `cross-encoder/mmarco-mMiniLMv2-L12-H384-v1` |
| `app.rerank.revision` | `APP_RERANK_REVISION` | `RERANK_REVISION` | `1427fd652930e4ba29e8149678df786c240d8825` |
| `app.retrieval.url` | `APP_RETRIEVAL_URL` | set in compose | `http://localhost:8081` |
| `app.retrieval.timeout` | `APP_RETRIEVAL_TIMEOUT` | - | `15s` |

`1 <= top-k <= top-n <= 100`, otherwise the service does not start. Outside compose, every service listens on
8080 by default, so start retrieval-pre with `SERVER_PORT=8081`.

## Model and provider

- Model: [cross-encoder/mmarco-mMiniLMv2-L12-H384-v1](https://huggingface.co/cross-encoder/mmarco-mMiniLMv2-L12-H384-v1)
  (Apache-2.0), a small multilingual cross-encoder, pinned to a commit.
- It runs in the `reranker` container
  ([Text Embeddings Inference](https://github.com/huggingface/text-embeddings-inference) `cpu-1.10`). No API key
  is needed and no text leaves the machine. The first start downloads the model into the `rerank-models` volume.
- The container loads what `RERANK_MODEL` and `RERANK_REVISION` say. The same two values are reported by the
  service, so change them in one place (`.env`).
- To use another provider (for example a hosted rerank API), implement the `Reranker` interface and change the
  bean in `RetrieveConfig`.

## When the reranker fails

An error, a timeout or an answer that does not match the candidates never fails the request: the order of the
vector search is kept, cut to top-k, `reranked` is `false`, and a warning with the reason is logged. While the
model is still downloading, requests behave this way too.

To try it: `docker compose stop reranker`, repeat the request, then `docker compose start reranker`.

## Measuring

[`eval/mini-golden.json`](../eval/mini-golden.json) holds 15 questions on the public sample set
([ingestion.md](ingestion.md)). Each entry:

```json
{"id": "gdpr-01", "question": "...", "tenant": "_shared",
 "expected": [{"doc_id": "_shared/external_regulation/gdpr-ro.pdf", "contains": ["dreptul de a fi uitat"]}]}
```

A chunk matches an expected entry if it has that `doc_id` and its text contains one of the phrases (ignoring
case, diacritics and spacing). Phrases are used instead of chunk ids because ids change when a document or the
chunking changes.

To measure:

1. Put the sample PDFs in `resources/` (`scripts/fetch-samples.ps1`, plus the two EUR-Lex files it lists).
2. In `.env`, set `SIMILARITY_THRESHOLD=0`, so the reranker gets a full top-N.
3. `docker compose up --build -d`, wait until the reranker has loaded (`docker compose logs -f reranker`).
4. Ingest: `curl -X POST http://localhost:8080/ingest-static/ingest`
5. `java scripts/RerankEval.java`

The script compares `rerank=false` with `rerank=true` and replaces the block below with the numbers. Latency
depends on the machine, so note which one it ran on. If a question's expected chunk is never among the
candidates, check its phrase against the PDF before trusting the totals.

- **recall@k**: share of expected chunks found in the first k results.
- **MRR@k**: mean of 1 / rank of the first expected chunk (0 if it is not in the first k).

## Results

<!-- results:start -->
Not measured yet. Run `java scripts/RerankEval.java`.
<!-- results:end -->

## Limitations

- The model reads about 512 tokens of question and chunk together, while chunks have up to 800 tokens. The end
  of a long chunk is cut off and does not affect its score.
- Romanian is not named among the model's listed languages. The GDPR questions in the golden set show how it
  does.
- `SIMILARITY_THRESHOLD=0.70` (the default) can leave fewer than top-N candidates, sometimes none. The reranker
  can only reorder what the search returns.
- 15 questions are a small sample: one question moves recall by almost 7 points. S4-T4 extends the set.
