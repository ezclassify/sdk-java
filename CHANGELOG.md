# Changelog

All notable changes to the EzClassify Java SDK are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0-rc.1]

Release candidate of the EzClassify Java SDK, the HTTP client and models for the
EzClassify REST API.

- `Assertion.refused()` is true on every assertion in the result for a marking that
  was not valid or was not read completely. Pass assertions on unchanged so the
  mark stays with them. An access check given one throws an exception instead of
  returning a decision.
- `AggregateExplanation.leftOut()` lists the concepts that were left out of a
  combined marking.
- `FormatView.phrases()` lists the values a format writes together under a name or
  written form of their own, as `FormatPhrase` records.

Three record constructors take one more argument. Update code that calls them, and
pass `null` when there is no value:

- `Assertion` takes `refused` last.
- `AggregateExplanation` takes `leftOut` last.
- `FormatView` takes `phrases` between `headers` and `syntax`.

## [1.0.0-rc.0]

First release candidate of the Java SDK. It provides the EzClassify REST
HTTP client and generated request and response models.

## [1.0.0]

The first public release. The Java client for the EzClassify REST API: wire
types and the HTTP client, including recording a person's decision on a guide
finding with `document().decide`. It does not contain the EzClassify engine or
enterprise scheme content.
