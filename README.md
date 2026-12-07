# EduPulse AI — Compliance & Audit Assistant for Higher Education

**EduPulse AI** is a multi-tenant compliance and internal-audit assistant. Its reference domain is
**Higher Education**. Each university is a tenant. A tenant's knowledge base holds the external
regulations it must follow, the accreditation standards it is evaluated against, its own internal
policies and its past audit and quality reports. Staff ask questions in plain language and get answers
grounded in those documents, with references to the exact document, section and page.

The platform is built as a **Retrieval-Augmented Generation (RAG)** pipeline on Spring Boot and Spring AI,
split into one microservice per story of the *Epic 1 – RAG* milestone.

---

## Tenants and users

| Role | Who | What they do with EduPulse |
| :--- | :--- | :--- |
| **Compliance & QA Officer** (admin) | University quality-assurance office | Loads updated laws and accreditation standards, manages the tenant's policies, runs pre-inspection checks |
| **Internal Auditor** (power user) | Internal audit department | Checks grant, HR and financial procedures against regulations and collects cited evidence |
| **Dean / Department Head** (standard user) | Faculties and departments | Checks curriculum changes, grading rules and workflows against university regulations |
| **External Accreditor** (read-only guest) | Accreditation agency reviewers | Time-limited access to trace answers back to source documents |

A **tenant** is one university, college or multi-campus system. Documents that apply to every tenant
(EU and national law, public accreditation standards) live in a shared space, `_shared`. Retrieval
always scopes a tenant to its own documents plus the shared ones.

> Authentication and RBAC are not part of Epic 1. Epic 1 stores `tenant_id` on every chunk, so tenant
> scoping can be enforced in retrieval without re-indexing.

---

## Document sources

| Category (`doc_category`) | Examples | Sample sources |
| :--- | :--- | :--- |
| `EXTERNAL_REGULATION` | GDPR, EU AI Act, national education law, Erasmus+ Charter | EUR-Lex, Ministry of Education portals |
| `ACCREDITATION_STANDARD` | Quality-assurance methodologies, programme evaluation criteria | ENQA (ESG 2015), ARACIS, ABET, HLC public guidelines |
| `INTERNAL_POLICY` | University Charter, Code of Ethics, exam and grading rules, data-retention SOPs | Public university regulation repositories (*Regulamente*) |
| `AUDIT_REPORT` | Annual Rector quality reports, past internal audit findings | Public institutional transparency portals |

Documents are in English and Romanian.

### Resource folder layout

Static ingestion (Story 1) reads PDFs from a folder the user manages, mounted at `/data/resources`.
The folder structure encodes the tenant and the category:

```
resources/
├── _shared/                         # applies to every tenant
│   ├── external_regulation/gdpr.pdf
│   └── accreditation_standard/esg-2015.pdf
└── upt/                             # tenant id (lower case, a-z 0-9 - _)
    ├── internal_policy/regulament-examene.pdf
    └── audit_report/raport-calitate-2024.pdf
```

`doc_id` is the normalized relative path, for example `upt/internal_policy/regulament-examene.pdf`. It
stays the same when the file content changes. Files outside this layout are rejected with a clear error.
`scripts/fetch-samples.ps1` downloads a public sample set; see [docs/ingestion.md](docs/ingestion.md).

---

## Architecture

```text
                    ┌──────────────────────────────┐
  client ──HTTP──▶  │ api-gateway (Spring Cloud GW) │  routes /<service>/** via Eureka
                    └──────────────┬───────────────┘
        ┌──────────────┬───────────┴──────┬────────────────┐
        ▼              ▼                  ▼                ▼
 ┌─────────────┐ ┌──────────────┐ ┌──────────────┐ ┌───────────────┐
 │ingest-static│ │ingest-dynamic│ │ retrieval-pre│ │ retrieval-post│
 │  Story 1    │ │   Story 2    │ │   Story 3    │ │    Story 4    │
 │ PDFs from   │ │ web pages,   │ │ safe filters,│ │ reranking,    │
 │ resources/  │ │ remote PDFs, │ │ query        │ │ neighbour     │
 │ parse, chunk│ │ versioning   │ │ normalization│ │ stitching,    │
 │ embed, store│ │              │ │              │ │ citations     │
 └──────┬──────┘ └──────┬───────┘ └──────┬───────┘ └───────┬───────┘
        └───────────────┴────────┬───────┴─────────────────┘
                                 ▼
              PostgreSQL 16 + pgvector (vector_store, HNSW, cosine)
                                 ▲
                  eureka-server (service discovery)
```

### Tech stack

* **Java 21**, **Spring Boot 4**, **Spring AI 2.0**, **Spring Cloud 2025.1** (Eureka, Gateway)
* **PostgreSQL 16 + pgvector** via Spring AI's `PgVectorStore`
* **Embeddings and chat** through any OpenAI-compatible API (default `text-embedding-3-small`, `gpt-4o-mini`)
* **PDF parsing** with Spring AI's PDF reader (PDFBox), plus column detection and a structure-aware chunker, shared by both ingestion services through the `ingest-core` library module
* **Web pages** cleaned with Jsoup, **Markdown** parsed with commonmark-java
* **Docker Compose**, one container per service

---

## Chunk metadata schema

Every chunk in `vector_store` carries:

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `doc_id` | string | Normalized relative path (or, for a remote source, the canonical URL), stable across content changes |
| `version` | int | Document version, starting at 1 |
| `source` | string | File name, for example `gdpr.pdf` (last URL segment for a remote source) |
| `page` | int | Page where the chunk starts (1-based) |
| `page_end` | int | Page where the chunk ends |
| `chunk_index` | int | Position of the chunk in the document (0-based) |
| `checksum` | string | SHA-256 of the file (of the extracted text for web pages and Markdown) |
| `tenant_id` | string | Tenant from the folder, or `_shared` |
| `doc_category` | string | `EXTERNAL_REGULATION`, `ACCREDITATION_STANDARD`, `INTERNAL_POLICY` or `AUDIT_REPORT` |
| `title` | string | PDF title, or the file name |
| `section_path` | string | Heading trail, for example `CHAPTER III > Article 17` |
| `language` | string | `ro` or `en` (detected heuristically) |
| `embedding_model` | string | Model used for the embedding |
| `ingested_at` | string | ISO-8601 timestamp |

Chunks from the Internet (S2-T1) also carry:

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `source_url` | string | URL the content came from |
| `fetch_date` | string | When it was downloaded, ISO-8601 UTC |

S2-T2 adds `is_latest` and `valid_from`. See [docs/dynamic-ingestion.md](docs/dynamic-ingestion.md).

---

## Roadmap — Epic 1: RAG

| Story | Task | Service |
| :--- | :--- | :--- |
| 1 Static ingestion | S1-T1 PDF ingestion: parse, chunk with overlap, embed, store | `ingest-static` |
| | S1-T2 Update process: checksum detection and atomic replacement | `ingest-static` |
| 2 Dynamic ingestion | S2-T1 Internet ingestion with boilerplate cleanup (EUR-Lex, ministry portals) | `ingest-dynamic` |
| | S2-T2 Versioning: keep old versions, default to latest | `ingest-dynamic` |
| 3 Pre-retrieval | S3-T1 Safe metadata filtering (whitelisted fields, typed values) | `retrieval-pre` |
| | S3-T2 Query normalization (ordered, precompiled, ReDoS-safe) | `retrieval-pre` |
| 4 Post-retrieval | S4-T1 Reranker (cross-encoder) | `retrieval-post` |
| | S4-T2 Neighbour stitching by `chunk_index` | `retrieval-post` |

---

## Running locally

```powershell
Copy-Item file-exemples/_.env.example .env   # then set LLM_API_KEY, POSTGRES_PASSWORD and VENDOR_WEBHOOK_SECRET
docker compose up --build -d
Invoke-RestMethod -Method Post http://localhost:8080/ingest-static/ingest
```

Configuration for each service is in its `src/main/resources/application.yml`. The ingestion settings
(chunk size, overlap, embedding model) are documented in [docs/ingestion.md](docs/ingestion.md). Query
normalization (S3-T2) is described in [docs/query-normalization.md](docs/query-normalization.md), and the
search endpoint with safe metadata filtering (S3-T1) in [docs/metadata-filtering.md](docs/metadata-filtering.md).

```powershell
Invoke-RestMethod "http://localhost:8080/retrieval-pre/search?q=data%20protection&filter=language:eq:en"
```

`retrieval-post` retrieves a wider set and reranks it with a pinned cross-encoder (S4-T1); the configuration,
fallback behaviour and measurements are in [docs/reranker.md](docs/reranker.md).

```powershell
Invoke-RestMethod "http://localhost:8080/retrieval-post/retrieve?q=data%20protection"
java scripts/RerankEval.java   # compares with and without reranking on eval/mini-golden.json
```

The reranked results are then stitched with their neighbor chunks within a token budget (S4-T2), see
[docs/stitching.md](docs/stitching.md).
