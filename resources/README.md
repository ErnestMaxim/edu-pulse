# Resource folder

Static ingestion (`ingest-static`) reads PDFs from here. Layout: `<tenant>/<category>/<file>.pdf`, where the
category is one of `external_regulation`, `accreditation_standard`, `internal_policy` or `audit_report`, and
`_shared` is the tenant for documents that apply to everyone.

PDFs are not committed. Run `scripts/fetch-samples.ps1` to get the sample set; see `docs/ingestion.md`.
