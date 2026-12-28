# Changelog

All notable changes to the EzClassify Java SDK are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0-rc.0]

`com.ezclassify:ezclassify-rest-client` is the Java client for the EzClassify REST
API. It needs Java 17 or newer.

With it an application can validate a marking, combine several markings into
one, scan text with a guide, translate between schemes, and check whether a
person may read marked content.

```xml
<dependency>
  <groupId>com.ezclassify</groupId>
  <artifactId>ezclassify-rest-client</artifactId>
  <version>1.0.0-rc.0</version>
</dependency>
```

To try it, start the Developer Runtime. It needs no license file and serves
built-in sample rules:

```sh
docker run --rm -p 127.0.0.1:3000:8080 ghcr.io/ezclassify/dev:1.0.0-rc.0
```

Documentation: [Java Client](https://ezclassify.com/docs/sdk-clients/java)

Things to know:

- The client contains no engine. It needs a running EzClassify Runtime.
- An access check on a marking that is not valid throws an exception instead of
  returning a decision. Withhold the content when it does.

## [1.0.0]

The first official release. The Java client for the EzClassify REST API: wire
types and the HTTP client, including recording a person's decision on a guide
finding with `document().decide`. It does not contain the EzClassify engine or
enterprise scheme content.
