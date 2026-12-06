# Query normalization (S3-T2, `retrieval-pre`)

`QueryNormalizer` cleans a question before it is embedded. The original text is kept next to the result and
written to the log.

## Rules, in order

| # | Rule | What it does |
| :--- | :--- | :--- |
| 1 | `remove-invisible` | Drops control and format characters, such as zero-width spaces |
| 2 | `unicode-nfc` | Composes accented letters |
| 3 | `collapse-whitespace` | Turns any run of white space into one space and trims the ends |
| 4 | `strip-polite-prefixes` | Removes English and Romanian openers, including stacked ones |
| 5 | `trim-question-marks` | Removes trailing question marks |

Normalizing twice gives the same result as once. Rules 4 and 5 are skipped when they would leave nothing to
search for, so `please` and `???` stay as they are.

## What counts as a polite prefix

| Kind | Examples |
| :--- | :--- |
| Greeting followed by punctuation | `Hello,` `Hi!` `Salut,` `Bună,` |
| Long greeting | `Hi there` `Bună ziua` `Bună seara` |
| English | `please`, `kindly`, `tell me`, `can you tell me`, `could you please`, `I would like to know` |
| Romanian, with or without diacritics | `te rog`, `vă rog`, `poți să-mi spui`, `îmi poți spune`, `spune-mi`, `aș dori să știu` |

The list is deliberately narrow. `Can you retake an exam twice` and `Bună practică în evaluare` are left
unchanged. To add a phrase, edit the patterns in `QueryNormalizer` and add a row to the table in
`QueryNormalizerTest`. Keep literal single spaces, and do not repeat a group that contains a repetition.

## Configuration

| Property | Default | Meaning |
| :--- | :--- | :--- |
| `app.query.max-length` (`APP_QUERY_MAX_LENGTH`) | `2000` | Longer questions get `400` before any pattern runs |
| `app.query.normalization.strip-polite-prefixes` | `true` | Turns rule 4 on or off |
| `app.query.normalization.trim-question-mark` | `true` | Turns rule 5 on or off |

`docker-compose.yml` does not pass these through; the defaults in `application.yml` apply.

## Try it

With the stack running:

```powershell
Invoke-RestMethod "http://localhost:8080/retrieval-pre/query/normalize?q=Please%2C%20what%20is%20GDPR%3F"
```

The response has `original` and `normalized` (`what is GDPR`). A blank or over-long question returns `400`.
The service log shows:

```
Query normalized: original="Please, what is GDPR?" normalized="what is GDPR"
```

Line breaks, quotes and control characters are escaped in the log, so a question cannot forge a log line.
Questions are logged in full, so treat these logs as potentially containing personal data.

The endpoint is for checking and demonstrating the rules. The search endpoint ([metadata-filtering.md](metadata-filtering.md))
uses the same class.

## Tests

`mvn -pl retrieval-pre -am test`

* `QueryNormalizerTest`: a table of 20 prefix and question-mark cases, text that must stay unchanged,
  idempotency, rule order, switches and rejected input.
* `QueryNormalizerRedosTest`: adversarial inputs of about 100,000 characters, each under 2 seconds.
* `QueryNormalizerLoggingTest`: the original query is logged and cannot forge a log line.
* `QueryControllerTest`: one success response and the `400` responses.
