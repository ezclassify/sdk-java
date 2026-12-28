# Changelog

All notable changes to the EzClassify Java SDK are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0-rc.0]

The EzClassify Java SDK is the HTTP client for the EzClassify REST API, with
generated request and response models. It contains no engine: the server makes
every marking and access decision.

- Pass assertions on unchanged. `Assertion.refused()` is true on every assertion in
  the result for a marking that was not valid or was not read completely. An access
  check given one throws an exception instead of returning a decision.
- `AggregateExplanation.leftOut()` lists the concepts that were left out of a
  combined marking.
- `FormatView.phrases()` lists, as `FormatPhrase` records, the values a format
  writes together under a name or written form of their own.

`refused()`, `leftOut()` and `phrases()` return `null` when the server sends no
value.

## [1.0.0]

The first official release. The Java client for the EzClassify REST API: wire
types and the HTTP client, including recording a person's decision on a guide
finding with `document().decide`. It does not contain the EzClassify engine or
enterprise scheme content.
