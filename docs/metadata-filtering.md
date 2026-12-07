# Safe metadata filtering (S3-T1, `retrieval-pre`)

`GET /search` finds the chunks closest to a question, optionally narrowed by a metadata filter. Through the
gateway the path is `/retrieval-pre/search`.

| Parameter | Required | Meaning |
| :--- | :--- | :--- |
| `q` | yes | The question. It is normalized first ([query-normalization.md](query-normalization.md)) |
| `tenant` | no | Searches this tenant's documents and the shared ones. Without it, only `_shared` |
| `filter` | no | One or more conditions, see below. Absent or blank means no filter |
| `limit` | no | Most chunks to return, 1 to 100. Default `app.retrieval.top-k`. The reranker uses it ([reranker.md](reranker.md)) |
| `version` | no | Search this version of each document instead of the latest, 1 and up ([Versions](#versions-s2-t2)) |

Any other parameter gets `400`, so a typo such as `filters=` cannot turn into an unfiltered search.

## Filter syntax

```
filter=field:operator:value
```

| Goal | Write |
| :--- | :--- |
| AND | repeat the parameter: `filter=language:eq:en&filter=page:lte:10` |
| OR | join with `\|` inside one parameter: `filter=language:eq:ro\|language:eq:en` |
| Several values | `filter=page:in:1,2,3` |
| `a AND (b OR c)` | `filter=a&filter=b\|c` |
| `(a AND b) OR c` | rewrite as `(a OR c) AND (b OR c)`: `filter=a\|c&filter=b\|c` |

In a URL, encode `|` as `%7C` (Tomcat rejects the bare character) and `\` as `%5C`. To use `|`, `,` or `\`
inside a value, put a backslash before it. A comma only needs it with `in`.

## Whitelist

| Field | Type | Operators | Values |
| :--- | :--- | :--- | :--- |
| `doc_id` | text | `eq ne in` | Lower-cased automatically, like stored ids |
| `source` | text | `eq ne in` | File name, case-sensitive |
| `doc_category` | choice | `eq ne in` | `EXTERNAL_REGULATION`, `ACCREDITATION_STANDARD`, `INTERNAL_POLICY`, `AUDIT_REPORT` |
| `language` | choice | `eq ne in` | `ro`, `en` |
| `version` | integer | `eq ne in gt gte lt lte` | 1 and up |
| `page` | integer | `eq ne in gt gte lt lte` | 1 and up |
| `is_latest` | boolean | `eq ne` | `true`, `false` |

A condition on a field that a chunk does not have never matches, including with `ne`.

## Versions (S2-T2)

Remote sources keep their old versions ([dynamic-ingestion.md](dynamic-ingestion.md#versioning-s2-t2)). Which
versions a search sees is added by the server next to the tenant scope:

| Request | Version condition added | `versions` in the response |
| :--- | :--- | :--- |
| no `version`, filter does not name `version` or `is_latest` | `is_latest == true` | `latest` |
| `version=N` | `version == N` (replaces the default) | `version N` |
| no `version`, filter names `version` or `is_latest` (anywhere, also inside an OR) | none: the filter decides | `as filtered` |

So `version=1` and `filter=version:eq:1` return the same chunks, and `filter=is_latest:eq:false` returns only
the older versions. `version` must be a whole number from 1 up and may be given once; otherwise `400`. Static
documents have only one stored version, always `is_latest=true`.

retrieval-post's `/retrieve` accepts `version` too and passes it on unchanged.

`tenant_id` cannot be filtered on. The server adds the tenant scope itself and ANDs the filter to it, with
OR groups in parentheses, so a filter can only narrow the result.

> `tenant` is **not authenticated** (authentication is outside Epic 1): any caller can name any tenant. It
> separates data by request, it does not protect it. A later login layer should set it from the user's identity.

## How a filter is kept safe

1. `MetadataFilterParser` checks every name against the whitelist and converts every value to its type.
2. The result is a `MetadataFilter` object. `FilterExpressions` builds Spring AI's `Filter.Expression` from it;
   the caller's filter string is never passed on.
3. Spring AI's pgvector converter writes each value as a JSON literal with SQL quotes doubled. Text values
   (`doc_id`, `source`) are therefore compared literally, whatever characters they contain. Keep Spring AI
   patched: earlier versions had injection flaws in these converters.

Limits: 20 conditions, 50 values per `in`, 512 characters per value, 4000 per `filter` parameter.

## Errors

An invalid filter, tenant or parameter returns `400` before anything is embedded or queried:

```json
{
  "title": "Invalid search request",
  "status": 400,
  "detail": "Field 'checksum' cannot be filtered on. Valid fields: doc_id, source, doc_category, language, version, page, is_latest",
  "validFields": { "page": { "type": "integer", "operators": ["eq", "ne", "in", "gt", "gte", "lt", "lte"] } },
  "syntax": "filter=field:operator:value; ..."
}
```

`validFields` lists every allowed field; the example is shortened. A missing, blank or over-long question is
also `400`. If the embedding model or the database fails, the answer is `503` and the cause is in the log.

## Configuration

| Property | Default | Meaning |
| :--- | :--- | :--- |
| `app.retrieval.top-k` (`APP_RETRIEVAL_TOP_K`, `.env`: `RETRIEVAL_TOP_K`) | `20` | Most chunks returned |
| `app.retrieval.similarity-threshold` (`APP_RETRIEVAL_SIMILARITY_THRESHOLD`, `.env`: `SIMILARITY_THRESHOLD`) | `0.70` | Chunks less similar than this are dropped; `0` keeps all |
| `app.retrieval.filter.allowed-fields` | the seven above | Which fields are exposed. An unknown name stops the startup |
| `app.retrieval.filter.allowed-operators` | `eq,ne,in,gt,gte,lt,lte` | Which operators are exposed |

If searches come back empty, lower the threshold first: `0.70` is strict for `text-embedding-3-small`.

With a very selective filter, pgvector's HNSW index may return fewer than `top-k` chunks even though more match,
because the index picks candidates before the filter is applied.

## Logs

Each search logs the original and normalized question, then the tenant, the validated filter and the number of
results. Rejected requests log the reason.

## Try it

Start the stack, ingest the sample set, then import `postman/edu-pulse-retrieval.postman_collection.json` and
run the collection. It needs no environment.

## Tests

`mvn -pl retrieval-pre -am test`

* `MetadataFilterParserTest`: AND/OR, typing, escaping, rejected input, limits, configuration.
* `FilterExpressionsTest`: tenant scope, grouping of OR, quoting of values.
* `SearchControllerTest`: the endpoint with a mock vector store, including the `400` and `503` answers.
* `SearchFilterIntegrationTest`: AND/OR and tenant isolation against `pgvector/pgvector:pg16`
  (**skipped when Docker is not running**).
