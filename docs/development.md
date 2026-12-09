# Development guide

This guide is for people who build, change or release the FHIR Data Type. For using the data type in a channel, see the [README](../README.md); for the script snippets, see [code-templates.md](code-templates.md).

## Contents

- [Repository layout](#repository-layout)
- [Building](#building)
- [How the plugin is put together](#how-the-plugin-is-put-together)
- [Message flow](#message-flow)
- [The isolated FHIR engine](#the-isolated-fhir-engine)
- [Validation](#validation)
- [Properties and saved channels](#properties-and-saved-channels)
- [Batch processing and responses](#batch-processing-and-responses)
- [Code templates and the web administrator](#code-templates-and-the-web-administrator)
- [Dependencies](#dependencies)
- [Testing](#testing)
- [Trying it in OIE](#trying-it-in-oie)
- [Common changes](#common-changes)
- [Releasing](#releasing)
- [Conventions](#conventions)

## Repository layout

| Path | What it is |
| --- | --- |
| `src/main/java/.../fhir/` | Shared classes: serializer, properties, the `FhirEngine` interface and its loader, and the pure-Java JSON/XML handling. Goes into `datatype-fhir-shared.jar`. |
| `src/main/java/.../fhir/server/` | Server-only classes: server plugin, batch adaptor, auto responder. `datatype-fhir-server.jar`. |
| `src/main/java/.../fhir/client/` | Administrator classes: client plugin and the code templates. `datatype-fhir-client.jar`. |
| `src/main/java/.../fhir/engine/` | `HapiFhirEngine`, the only code that touches HAPI FHIR. `lib/datatype-fhir-engine.jar`. |
| `src/main/resources/plugin.xml` | The extension descriptor the engine reads. |
| `src/test/` | JUnit 4 tests, plus a test profile in `resources/profiles/`. |
| `webadmin/` | The properties panel for the OIE web administrator (`plugin.json`, `web/plugin.js`). |
| `examples/` | Test messages and the generated code template library for the web administrator. |
| `docs/` | This guide and the code template reference. |
| `assembly.xml` | How the extension zip is laid out. |
| `oie.json` | The manifest for the OIE Community Store catalog. |
| `.github/` | Workflows: build, test and smoke test on every push (`build.yml`), the catalog pull request and the Jira issue sync; their scripts in `.github/scripts/`, the smoke test channel in `.github/smoke/`, and Dependabot (`dependabot.yml`). |

`...` is `com/mirth/connect/plugins/datatypes`. The package name follows the engine's own data types, so the plugin looks like a built-in one.

## Building

### Prerequisites

- **JDK 17.** The plugin jars target Java 11, the engine jar Java 17 (see [Two Java levels](#two-java-levels)); one JDK 17 builds both.
- **Maven 3.8** or later.
- **The OIE 4.6.0 engine jars** in your local Maven repository. They are not published to Maven Central. `bash .github/scripts/install-oie-jars.sh 4.6.0` downloads the engine release from GitHub, checks its SHA-256 and installs them (CI does the same); or install them once from an OIE 4.6.0 installation:

| Maven artifact (`com.mirth.connect`, version `4.6.0`) | File in the OIE installation |
| --- | --- |
| `server-api` | `server-lib/mirth-server.jar` |
| `donkey-server` | `server-lib/donkey/donkey-server.jar` |
| `donkey-model` | `server-lib/donkey/donkey-model.jar` |
| `client` | `client-lib/mirth-client.jar` |
| `client-core` | `server-lib/mirth-client-core.jar` |

```bash
OIE_HOME="/opt/openintegrationengine"   # or "C:/Program Files/OpenIntegrationEngine"
install() {
  mvn install:install-file -Dfile="$OIE_HOME/$2" -DgroupId=com.mirth.connect -DartifactId="$1" -Dversion=4.6.0 -Dpackaging=jar
}
install server-api    server-lib/mirth-server.jar
install donkey-server server-lib/donkey/donkey-server.jar
install donkey-model  server-lib/donkey/donkey-model.jar
install client        client-lib/mirth-client.jar
install client-core   server-lib/mirth-client-core.jar
```

### Build

```bash
mvn clean package
```

The result is `target/datatype-fhir-<version>.zip`, about 117 MB. Always use `clean`: `target/lib` keeps jars from an earlier build, and a dependency you excluded would otherwise still end up in the zip.

`mvn package` runs the tests first. Add `-DskipTests` to skip them, or `-o` to build offline once everything is downloaded.

### Two Java levels

`pom.xml` compiles in two passes:

| Execution | Java | What |
| --- | --- | --- |
| `default-compile` | 11 | Everything except the `engine` package: the jars the engine and the Administrator load. |
| `engine-compile` | 17 | The `engine` package, because HAPI FHIR 8 needs Java 17. |
| `default-testCompile` | 17 | The tests. |

The Administrator can therefore still run on Java 11, while the server, which OIE ships with Java 17, runs the engine.

### Signing

Some Administrator launchers refuse extension jars that are not signed, so releases sign the shared, server and client jars (`maven-jarsigner-plugin`, just before the zip is made) with the X Connections code-signing key: a self-signed certificate, timestamped by DigiCert so the signature stays valid after the certificate expires. The engine jar and the libraries in `lib/` stay on the server and are not signed.

The Mirth Connect Administrator Launcher (MCAL, NextGen, not open source) refuses self-signed jars unless it runs with `-Dallow-self-signed` in its `launcher.vmoptions`; the OIE and BridgeLink launchers don't check signatures. See *Administrator launchers* in the README.

Signing is off unless a keystore is given:

```bash
mvn clean package -Dsign.keystore=/path/to/codesign.p12 -Dsign.storepass=...
```

or with `sign.skip=false`, `sign.keystore` and `sign.storepass` in a profile of `~/.m2/settings.xml`. The alias is `x-connections` (`-Dsign.alias` to change it). The build verifies the signatures and fails if one is missing. Check a zip by hand with `jarsigner -verify -certs datatype-fhir-client.jar`.

On GitHub the key comes from the repository secrets `SIGNING_KEYSTORE_BASE64` (the PKCS12 file in base64) and `SIGNING_STOREPASS`. Pull requests from forks get no secrets and build unsigned; a version tag without the secrets fails, so every release is signed. The keystore itself is never committed.

### What is in the zip

`maven-jar-plugin` makes four jars out of one source tree, by package; `assembly.xml` puts them in the zip:

```
datatype-fhir/
├── plugin.xml
├── datatype-fhir-shared.jar     fhir/*.class
├── datatype-fhir-server.jar     fhir/server/**
├── datatype-fhir-client.jar     fhir/client/**
├── lib/
│   ├── datatype-fhir-engine.jar fhir/engine/**
│   └── *.jar                    HAPI FHIR and its dependencies, unmodified
└── webadmin/                    the web administrator panel
```

The folder name `datatype-fhir` must equal the `path` attribute in `plugin.xml`: the engine and the web administrator build URLs from it.

## How the plugin is put together

OIE knows a data type through a few plugin points. This plugin implements them as follows:

| Plugin point | Class | Purpose |
| --- | --- | --- |
| `DataTypeDelegate` | `FhirDataTypeDelegate` | Name (`FHIR`), serializer, default properties; the transformer works on XML. |
| `DataTypeServerPlugin` | `server.FhirDataTypeServerPlugin` | Registers the data type on the server, plus the batch adaptor and the auto responder. |
| `DataTypeClientPlugin` | `client.FhirDataTypeClientPlugin` | Registers the data type in the Swing Administrator. |
| `DataTypeCodeTemplatePlugin` | `client.FhirDataTypeCodeTemplatePlugin` | The *FHIR Functions* reference list (`templateClassName` in `plugin.xml`). |
| `IMessageSerializer` | `FhirSerializer` | Inbound, transformer and outbound conversion, and validation. |
| `DataTypeProperties` | `FhirDataTypeProperties` | Holds `FhirSerializationProperties` and `FhirBatchProperties`. |

The other shared classes:

| Class | Role |
| --- | --- |
| `FhirXml` | Format detection, FHIR JSON to FHIR XML, namespace stripping and restoring, DOCTYPE check. Pure Java. |
| `FhirJson` | A small JSON reader and writer that keeps property order and the exact text of numbers (`1.50` stays `1.50`). Pure Java. |
| `FhirOperationOutcome` | Builds OperationOutcome JSON without HAPI. |
| `FhirValidation` | The result of one validation: issues, valid or not, summary. |
| `FhirBundleSplitter` | Splits a Bundle into one message per entry. Pure Java. |
| `FhirResourceTypes` | The *Resource Types* check: the type of the message and of its Bundle entries against the list. Pure Java. |
| `FhirTools` | Static functions for channel scripts. |
| `FhirEngine`, `FhirEngineLoader` | The boundary to HAPI FHIR; see [The isolated FHIR engine](#the-isolated-fhir-engine). |
| `FhirVocabulary` | Required by the engine; adds no descriptions. |

"Pure Java" matters: those classes have no dependencies, so they also run in the Administrator, where HAPI FHIR is not available.

## Message flow

```
inbound message (FHIR JSON or XML)
   │
   ├─ populateMetaData()              resource type, version, Resource Types check, inbound validation
   │                                  → connector map fhirValid, fhirIssueCount, fhirIssues, fhirOperationOutcome
   │
   ├─ with filter/transformer steps, Transformer Format XML:
   │     toXML()                      refuse DOCTYPE, reject if invalid, JSON→XML (FhirXml), strip namespace
   │        ↓ transformer (E4X on msg)
   │     fromXML()                    refuse DOCTYPE, add namespace, encode(fromTransformer = true)
   │
   ├─ with filter/transformer steps, Transformer Format JSON:
   │     toJSON()                     refuse DOCTYPE, reject if invalid, JSON unchanged / XML→JSON (HAPI)
   │        ↓ transformer (msg = JSON.parse(...), JSON.stringify(msg) afterwards)
   │     fromXML() → fromJSON()       encode(fromTransformer = true)
   │
   └─ without steps:
         transformWithoutSerializing()  refuse DOCTYPE, reject if invalid, encode(fromTransformer = false)

encode():  apply the profile (Declare Profile / Fill In Fixed Values, only on the server)
           outbound validation (optional, always rejects)
           XML  → JSON  HAPI toJson
           JSON → XML   HAPI toXml
           XML  → XML   HAPI reorderXml, only after a transformer and only on the server
           JSON → JSON  HAPI reorderJson, only after a transformer and only on the server
           otherwise    unchanged
```

**Profiles on outbound messages (1.7.0, issue #24).** When *Declare Profile* or *Fill In Fixed Values* is set, `encode()` first calls `FhirEngine.applyProfile`, which parses the message with HAPI (strict), fills in values and adds `meta.profile`, and writes it in the same format; validation and conversion follow as before. It runs before outbound validation, so *Validate Outbound* checks the declared profile. `isSerializationRequired(false)` is true with either property, like with *Validate Outbound*.

- The profile for fixed values is read from the support chain of the validator for the connector's options (`CachedValidator.chain`), so *Profile Packages* and the specification are found the same way as for validation, and `usesValidator()` keeps that validator during deploy (`FhirChannelOptions`) and warms it up. The values are read once per profile and validator (`CachedValidator.profileValues`).
- A profile without a snapshot gets one from `generateSnapshot` on a **copy** of the StructureDefinition: generating from the shared instance made the validator fail afterwards with *"has no snapshot"*.
- `ProfileValues` reads `fixed[x]` / `pattern[x]` from the snapshot by reflection (`getSnapshot`, `getElement`, `getFixed`, ...), so the R4, R4B and R5 model classes all work, and fills them with HAPI's runtime definitions. It skips elements with `:` in their id (slices), the root element (the resource itself) and elements below a `[x]` element, never overwrites (the child accessor returns a value), and creates no parents (it only visits `terser.getValues(parentPath)`). A primitive is created as the target element's type from its text, because a profile's `fixedCode` is a `CodeType` and the element may be an `Enumeration`.
- `FhirEngine.applyProfile` is a default method that throws, so other implementations of the interface still compile.
- **Templates (`FhirTools.template`, `FhirEngine.profileTemplate`, item 3 of #24).** `ProfileTemplate` reads the snapshot (same lookup and cache as above, `CachedValidator.snapshots`) into a parent-id → children map and builds a resource with HAPI's runtime definitions, so the parser writes JSON or XML in the right order and with the right choice names. Per element: skipped when `max = 0`, in `SKIP_ELEMENTS` (`id`, `meta`, `text`, `contained`, ...) or a `contentReference`; one repetition per slice with `min ≥ 1`; otherwise the element itself when `min ≥ 1` or it has a fixed/pattern value. A value is the fixed/pattern copy, or a new instance with a placeholder (`placeholder`, the first enum code for `Enumeration`s) or, for a composite, its own children plus `USUAL_PARTS` (or its first primitive part when empty), because HAPI drops empty elements. Extensions get their url from the slice's type profile and their content from that extension's own snapshot (looked up with the same function), else their first value type or first sub-extension: an extension with only a url is dropped by HAPI too. Constraints in data type profiles (e.g. nl-core-NameInformation on `name`) are not followed; depth is capped at 12.
- **Message trees in the web administrator.** The Swing Administrator builds the tree on the client, where `FhirEngineLoader.isServer()` is false and nothing is validated. The web administrator asks the Web Support plugin (`POST /datatypes/_serialize`), which calls `toXML` on the server, without `populateMetaData`. `forMessageTree()` sees the `org.openintegrationengine.plugins.websupport.` caller on the stack and skips the inbound check there; otherwise a template with placeholders, or with a `meta.profile` the channel does not load, gave "Could not build the message tree". Response transformers also call `toXML` without `populateMetaData`, so "no populateMetaData first" cannot be the signal.

**Transformer Format JSON.** OIE normally fixes a data type's transformer format (`DataTypeDelegate.getDefaultSerializationType`), but `DataTypeFactory` first asks `SerializationProperties.getSerializationType()` of the inbound properties, which `FhirSerializationProperties` overrides. The engine then calls `toJSON`, and its `JavaScriptBuilder` wraps the steps in `msg = JSON.parse(...)` and `JSON.stringify(msg)`. For the outbound side the engine asks `DeserializationProperties`, which this data type does not have, so it stays XML and calls `fromXML` with the JSON: `fromXML` detects that and hands it to `fromJSON`. On outbound properties `getSerializationType()` only decides the template (`tmp`), as `DataTypeFactory` uses the serialization properties for the template type.

Points worth knowing:

- **Validation runs once per message.** The engine calls `populateMetaData` first for every message, with or without a transformer. The result is kept in a `ThreadLocal` keyed on the properties object and the message text, and `toXML` / `transformWithoutSerializing` reuse it.
- **`populateMetaData` never throws.** A failure there would be lost; `toXML` raises it on the message instead.
- **JSON to transformer XML is pure Java** (`FhirXml.jsonToXml`), so the transformer sees exactly what came in: property order kept, nothing added or dropped. The way back uses HAPI with a `StrictErrorHandler`, so an element that is not in the specification is refused instead of silently dropped.
- **XML after a transformer is written again** (`reorderXml`) because E4X appends elements at the end, and FHIR XML requires the order of the specification.
- **In the Administrator** (`FhirEngineLoader.isServer()` is false) validation is skipped and HAPI is never loaded.
- **Resource Types comes before validation.** `inboundValidation` first checks the list (`FhirResourceTypes.check`). A refused message gets one error issue per resource of a wrong type, wrapped in a `FhirValidation`, and is not validated further. Because it is a `FhirValidation`, *Invalid Messages*, the connector map and the auto responder treat it like any validation error. With a list set, `isSerializationRequired(true)` is true also when *Validate Inbound* is off, so the engine still calls the serializer. Like validation, the check is skipped in the Administrator.
- **Resource Types comes before validation.** `inboundValidation` first checks the list (`FhirResourceTypes.check`); a refused message gets one error issue per wrong resource, wrapped in a `FhirValidation`, and is not validated further. Because it is a `FhirValidation`, *Invalid Messages*, the connector map and the auto responder treat it like any validation error. With a list set, `isSerializationRequired(true)` is true also when *Validate Inbound* is off, so the engine calls the serializer. Like validation, it is skipped in the Administrator.

## The isolated FHIR engine

HAPI FHIR brings Jackson, Guava, commons-* and more, often in other versions than the engine's own `server-lib`. To avoid conflicts, HAPI never touches the engine's classpath.

- **`FhirEngine`** is the interface the data type uses. Only JDK types (`String`, `Map`, `List`) cross it.
- **`HapiFhirEngine`** implements it, in `lib/datatype-fhir-engine.jar`. It is not listed in `plugin.xml`, so the engine never loads it.
- **`FhirEngineLoader`** finds `lib/` next to the shared jar, creates a child-first `URLClassLoader` over all jars in it, and instantiates `HapiFhirEngine` once.

The class loader looks in `lib/` first, except for these prefixes, which always come from the parent:

| Prefix | Why |
| --- | --- |
| `java.`, `javax.xml.`, `jdk.`, `sun.`, `com.sun.`, `org.w3c.`, `org.xml.` | The JDK. |
| `org.apache.logging.log4j.` | The engine's Log4j, so HAPI's logging ends up in the server log. |
| `FhirEngine` | The interface itself, otherwise the cast fails. |

`getResources` returns the engine's own resources first (the FHIR specification, `META-INF/services` files) and does not consult the parent for service files.

HAPI looks up its parsers through the thread's context class loader, so every `HapiFhirEngine` method runs inside `withEngineClassLoader`.

If the engine cannot be loaded, the error is remembered and every call throws `IllegalStateException: The FHIR engine is not available (...)`; the serializer turns that into a message error such as *Cannot validate FHIR*.

System properties for development:

| Property | Effect |
| --- | --- |
| `fhir.engine.direct=true` | Load `HapiFhirEngine` from the normal classpath instead of `lib/`. The tests use this. |
| `fhir.engine.lib=<folder>` | Load the engine jars from another folder. |

## Validation

`HapiFhirEngine.build` creates a `FhirValidator` with this support chain, in this order:

1. `PrePopulatedValidationSupport` with the profiles from *Profile Packages*: `.tgz` NPM packages and single conformance resources (StructureDefinition, ValueSet, CodeSystem, ConceptMap, NamingSystem) in JSON or XML. Other resources in a package are skipped.
2. `LazySpecificationSupport`: the specification of the chosen FHIR version (R4, R4B or R5), with the terminology read on demand (see *Memory* below). Before 1.5.1 this was HAPI's `DefaultProfileValidationSupport`.
3. `CommonCodeSystemsTerminologyService`, `InMemoryTerminologyServerValidationSupport`, `SnapshotGeneratingValidationSupport`.
4. `RemoteTerminologyServiceValidationSupport`, only when a terminology server is set. Its client asks for JSON only (`HapiFhirEngine.JsonOnly`): HAPI's client accepts XML and JSON equally, and tx.fhir.org then answers in XML, which it serves only with an API token (HTTP 401 without one).
5. `UnknownCodeSystemWarningValidationSupport` with the *Unknown Code Systems* severity.

The instance validator refuses unknown profiles, accepts unknown extensions when the property says so, and ignores best-practice warnings (such as dom-6, "should have narrative"), which would flag nearly every message.

Building a validator takes seconds, so validators are cached per combination of options. The required profile is passed per call and is not part of the cache key. *Resource Types* is not an engine option either: it does not change what the validator loads, so channels with different lists share one validator. Issue #25 proposed loading only the StructureDefinitions of the listed types, but the validator asks for all StructureDefinitions at once (`fetchAllStructureDefinitions`) and terminology is already read on demand since 1.5.1, so a list would hardly save memory and a missing data type or profile would give confusing errors (see [lazy-loading-measurement.md](lazy-loading-measurement.md)). `FhirSerializer` starts building in a background thread (`warmUp`) when a channel with validation is deployed, so the first message does not wait as long.

**The specification (`LazySpecificationSupport`).** The heap goes to the specification, not to the validators. HAPI's `DefaultProfileValidationSupport` parses all of it up front and keeps it in a static map per FHIR version (`ourImplementations`): R4 190 MB, R5 520 MB with HAPI 8.12.1. The validator asks for all StructureDefinitions at once, but for ValueSets and CodeSystems one URL at a time. Since 1.5.1, `LazySpecificationSupport` takes the place of HAPI's support: it parses the StructureDefinitions, keeps ValueSets and CodeSystems as gzipped JSON (a few MB), and parses one the first time the validator asks for it. It reads the same files in the same order as HAPI (`DefaultProfileValidationSupportBundleStrategy` for R4 and R4B, which also uses the v2 and v3 tables of R4; the three packages of `DefaultProfileValidationSupportNpmStrategy` for R5), a later resource with the same URL replacing an earlier one. It does not override `isValueSetSupported` / `isCodeSystemSupported`, just like HAPI's support; doing so changes how the chain routes code validation. Result: R5 300 MB, R4 130 MB. `LazySpecificationTest` checks that R4, R4B and R5 give exactly the same issues as HAPI's own support for 40 messages; the measurement is in [lazy-loading-measurement.md](lazy-loading-measurement.md).

There is one `LazySpecificationSupport` per version, shared by all validators of that version, and it is also the context's own support (`FhirContext.setValidationSupport`), so HAPI never builds its static copy behind our back. The plugin drops the cached validators and the specification of a version that is no longer used:

- `server.FhirChannelPlugin`, a `ChannelPlugin` registered in `plugin.xml`, gives `FhirValidatorUsage` the options of every FHIR data type with validation in the deployed channels (`FhirChannelOptions`, read from `ChannelController.getDeployedChannelById`). After every deploy and undeploy (the global hooks, which run once all channels of the action are done) it calls `FhirEngine.retainValidators` with those options and no idle time: everything else goes at once, including validators used only from scripts, which are built again when needed.
- Once the engine has validated, a daemon thread checks every minute with an idle time of 15 minutes (`IDLE_MILLIS`), so validators used only by `FhirTools` are released also when nothing is deployed or undeployed. It does not depend on garbage collection: an idle server hardly collects, which is why tracking serializers in a weak map did not work.
- When no validator of a version is left, `HapiFhirEngine` drops its context and specification for that version. It also removes the version from `ourImplementations` by reflection, in case anything filled it after all; the map belongs to this plugin alone, because HAPI is loaded in the plugin's class loader.

Validators use a context of their own (`FhirContext.forVersion`), not the static `forCached` one, which only parses and encodes.

Released heap is only reused or returned to the operating system after a garbage collection, and an idle JVM hardly collects. Measured with Java 17 (G1, `-Xmx1g`), R4 and R5 released: without options the heap stayed at 860 MB used for two minutes; with `-XX:G1PeriodicGCInterval=10000` it was 230 MB used after one minute and the committed heap went from 1024 to 734 MB after two. The README advises `-XX:G1PeriodicGCInterval=60000`.

Profile files are read when the validator is built. Each cached validator remembers the files it was built from (`HapiFhirEngine.profileFiles`: path, size and modification time of every file `loadProfiles` reads, plus the paths that were missing). The files are compared again on every deploy (`warmUp`, which the serializer calls when a channel with validation is deployed) and otherwise at most once a minute (`profileCheckMillis`) when the validator is used. When they differ, the cached validator is dropped and built again; messages that arrive meanwhile wait for the new one. The comparison only lists the folders, so it costs next to nothing. The old validator, with its snapshots and fixed values, goes with it; validators of profile sets that no deployed channel uses are released as described above (issue #4).

`loadProfiles` checks that profiles match the *FHIR Version* (`checkVersion`, on major.minor): the `fhirVersions` in a package's `package.json` and the `fhirVersion` of a single StructureDefinition. A mismatch fails the build of the validator, so every message gets the error, instead of HAPI silently validating against profiles of another version.

## Properties and saved channels

Channels are stored with XStream, which **does not run constructors**. A property added in a new version is therefore `null` in a channel saved by an older version. The rules that follow from this:

- Properties that default to `true` are `Boolean`, not `boolean`; the getter returns the default when the field is `null`.
- Enum and String getters do the same (`getFhirVersion()` returns R4 when null).
- `FhirDataTypeProperties.getBatchProperties()` creates the batch properties for channels saved before 1.3.0.

### Adding a property

1. Add the field with its default to `FhirSerializationProperties` (or `FhirBatchProperties`), with a null-safe getter.
2. Add it to `getPropertyDescriptors()` (label and tooltip in the Swing Administrator) and `setProperties()`.
3. If the engine needs it, add an option key to `FhirEngine` and put it in `engineOptions()`. It then automatically becomes part of the validator cache key. Leave out what does not change the validator (such as *Required Profile* and *Resource Types*): every distinct set of options builds and keeps a validator of its own.
4. Add it to `webadmin/web/plugin.js`, with the same key, label, default and tooltip.
5. Document it in the README's property table.
6. Test that a channel saved with the previous version still deploys.

## Batch processing and responses

**Batch.** With *Process Batch* on, the engine asks `FhirDataTypeServerPlugin.getBatchAdaptorFactory` for an adaptor. `FhirBatchAdaptor` either splits with `FhirBundleSplitter` (*Bundle Entry*) or runs the user's split script (*JavaScript*, modelled on the engine's other batch adaptors). The source map variables (`fhirBundleType`, `fhirEntryIndex`, ...) are set in an overridden `getMessage()`, because the source connector copies the batch message's source map right after that call while `getNextMessage` already reads ahead.

**Responses.** For *Auto-generate* source responses, `FhirAutoResponder` returns an OperationOutcome in the format of the incoming message, and puts `fhirHttpStatus` (200, 400, 500) and `fhirContentType` in the channel map and the source map for the HTTP Listener. The source map is needed ([#33](https://github.com/matthydehoog/fhir-datatype-Eclipse-OIE/issues/33)): the listener resolves `${...}` from `Message.getMergedConnectorMessage()`, which the engine builds once and caches when the postprocessor runs, before the response is generated. That merged message has a *copy* of the channel map, but the source connector message's own source map. The engine gives the source connector a read-only view of that map (`Collections.unmodifiableMap`), so `FhirAutoResponder.writable` writes to the map behind it by reflection. That needs `java.util` opened to the plugin, which OIE's launcher does (`--add-opens=java.base/java.util=ALL-UNNAMED` in `conf/default_modules.vmoptions`; Surefire gets the same option in `pom.xml`). Without it the listener falls back to 200, or 500 for an error. The smoke test checks it on every engine version.

## Code templates and the web administrator

The *FHIR Functions* templates are defined in `FhirDataTypeCodeTemplatePlugin.fhirTemplates()`. Each template and the library get a fixed id derived from their name, so importing a newer library replaces the templates instead of adding copies.

The web administrator has no plugin hook for reference items, so the same templates are shipped as a code template library: `examples/fhir-functions-code-templates.xml`, generated from `fhirLibrary()` with the engine's `ObjectXMLSerializer`. A test fails when the file is out of date. After changing a template:

```bash
mvn test -DupdateExamples=true
```

and commit the regenerated file. The tests also compile every snippet in Rhino 1.7.13 with E4X, so a syntax error in a template fails the build.

The web administrator's properties panel is `webadmin/web/plugin.js`. It is a static description of the same fields as `getPropertyDescriptors()`: keep both in sync by hand.

## Dependencies

HAPI FHIR pulls in far more than validating needs. `pom.xml` excludes what was found unnecessary. The comments in `pom.xml` list what was tried:

- **Per FHIR version:** `hapi-fhir-structures-<version>` and `hapi-fhir-validation-resources-<version>` for R4, R4B and R5. `hapi-fhir-structures-r5` gets the same exclusions as `hapi-fhir-validation`, otherwise it brings PlantUML and JGit back.
- **Excluded:** dstu2, dstu2016may, PlantUML, JGit, SQLite, Saxon, OGNL, xmlsec, commonmark, Apache httpclient (from `hapi-fhir-validation`), OkHttp/Okio/Kotlin.
- **Tried and needed:** dstu3 and the convertors (profiles are converted internally), Thymeleaf, ICU4J, nimbus-jose-jwt (Bundle validation), `hapi-fhir-client` with its HTTP client (terminology server).

When you change an exclusion, run all tests **and** validate a Bundle, a resource against a Nictiz package and a code against a terminology server in a real OIE: a missing class often only shows on one path.

Versions that must match the engine:

| Dependency | Rule |
| --- | --- |
| `log4j-slf4j2-impl` (`log4j.version`) | Equal to the engine's `server-lib/log4j`. It routes HAPI's SLF4J logging to the engine's Log4j; `log4j-api` and `log4j-core` are excluded and come from the engine. |
| `commons-lang3` (provided) | The engine's version, 3.20.0. HAPI's terminology client needs 3.18 or later. |
| Engine jars (`oie.version`) | The engine version you compile against. |

**R4B needs the R4 resources.** `LazySpecificationSupport`, like HAPI, takes the v2 and v3 code tables for R4B from `hapi-fhir-validation-resources-r4`. Keep that library, also if R4 itself were ever dropped.

**Updating HAPI FHIR:** change `hapi.version`, run `mvn clean package`, and check the security advisories for HAPI FHIR and `org.hl7.fhir.core` (see the README's XXE section, which names the versions). The pom pins some libraries HAPI brings in (`jackson.version`, `guava.version`, `opentelemetry.version`), because the versions HAPI asks for had advisories; Dependabot does not see HAPI's own dependencies. Check every jar that ends up in `target/lib` against [OSV](https://osv.dev) (for example with `mvn dependency:list -DincludeScope=runtime` and the OSV batch API), raise a pin when needed, and remove a pin once HAPI asks for a newer version itself. `LazySpecificationSupport` copies the file lists of HAPI's `DefaultProfileValidationSupportBundleStrategy` (R4, R4B) and `DefaultProfileValidationSupportNpmStrategy` (R5): compare them with the new HAPI version (the package names contain versions, such as `hl7.terminology-5.1.0.tgz`). `LazySpecificationTest` fails when the results drift apart, and `LazySpecificationSupport.load` refuses to start when a file is missing altogether.

**Security pins:** `jackson.version`, `guava.version` and `opentelemetry.version` in `pom.xml` override the versions HAPI brings, because those had known vulnerabilities (Jackson 2.21.6, Guava 33.2.1, OpenTelemetry 1.62.0; `osv-scanner scan source -r <unpacked zip> --x-plugins java/archive` reads the jars in `lib/`). When updating HAPI, check the versions it brings (`mvn dependency:tree -Dincludes=com.google.guava,com.fasterxml.jackson.core,io.opentelemetry`) and drop a pin once HAPI brings the same or a newer version; scan the zip again afterwards.

## Testing

```bash
mvn test
```

There are 98 tests (JUnit 4). They run without OIE: the engine jars are on the test classpath, and the tests that need HAPI set `fhir.engine.direct=true`, so HAPI is loaded from the Maven classpath instead of `lib/`.

| Test | Covers |
| --- | --- |
| `FhirSerializerTest` | Inbound and outbound conversion, validation, reject and accept, element order, DOCTYPE refusal. |
| `FhirResourceTypesTest` | *Resource Types*: the list, root and Bundle entry checks in JSON and XML, reject and accept, without validation, the auto response, channels saved without the property, and that the validator cache key is unchanged. |
| `FhirXmlTest` | Format detection, JSON to XML, namespaces, `hasDoctype`. |
| `FhirToolsTest` | The script functions. |
| `FhirTransformerJsonTest` | Transformer Format JSON: the transformer script run in Rhino as the engine builds it, XML and JSON in and out, misspelled elements. |
| `FhirVersionTest` | R4B and R5: version-only elements and resources, conversion, `FhirTools` with a version, profile files and packages of another version. |
| `FhirValidatorUsageTest`, `server/FhirChannelOptionsTest`, `engine/HapiFhirEngineRetainTest` | Releasing validators and specifications that are no longer used. |
| `engine/LazySpecificationTest` | The lazy specification gives the same issues as HAPI's own for R4, R4B and R5 (40 messages, including the build.fhir.org examples), and HAPI's static copy stays empty. |
| `FhirBundleSplitterTest`, `server/FhirBatchAdaptorTest` | Batch splitting and source map variables, using `examples/observation-bundle.json`. |
| `server/FhirAutoResponderTest` | OperationOutcome responses and HTTP status. |
| `client/FhirDataTypeCodeTemplatePluginTest` | Templates, their contexts, the snippets in Rhino, and the example library. |
| `TerminologyServerTest` | The terminology server option against `https://tx.fhir.org/r4`. Skipped when there is no network. |

Run tests from the repository root: some read files from `examples/`.

### On GitHub (CI)

`.github/workflows/build.yml` runs on every push to `main`, every pull request and every version tag:

| Job | What it does |
| --- | --- |
| Build | `mvn package` against the engine jars of every OIE version in `<mirthVersion>`: 4.6.0 on Java 17 (this build's zip is kept as the artifact `datatype-fhir`), 4.7.0 on Java 17 and 21. The jars come from the engine's GitHub release (`install-oie-jars.sh`, checked against its `sha256sums`) and are cached. The 4.6.0 job also runs `check-versions.sh`: the four version numbers must agree, and match the tag on a tag build. |
| Smoke test | Installs the artifact zip in a real engine, 4.6.0 on Java 17 and 4.7.0 on Java 21, with 1 GB of heap (`smoke-test.sh`). It checks that the engine loads the extension, deploys the channel of `.github/smoke/SmokeChannel.java` (HTTP Listener, *Resource Types* `Patient`, auto-generated responses, XML out) and posts a valid JSON and XML Patient, an invalid Patient and an Observation. On failure the server log, the responses and the channel are kept as an artifact. |
| Release | Only on a `v*` tag; see [Releasing](#releasing). |

The smoke test also runs locally, with Git Bash on Windows too; use other ports if an engine is already running:

```bash
mvn package
SMOKE_HTTP_PORT=18080 SMOKE_HTTPS_PORT=18443 SMOKE_LISTENER_PORT=18090 \
  bash .github/scripts/smoke-test.sh 4.7.0 target/datatype-fhir-<version>.zip
```

It downloads the engine (about 240 MB, kept in `~/.cache/oie` or `OIE_DOWNLOADS`), unpacks it in a temporary folder (`SMOKE_DIR`) and stops it afterwards. It never touches an installed engine.

**Dependabot** (`.github/dependabot.yml`) opens weekly pull requests for Maven dependencies and monthly ones for the GitHub Actions. HAPI FHIR and `org.hl7.fhir.core` come as one group; follow *Updating HAPI FHIR* under [Dependencies](#dependencies) before merging. The engine jars and the libraries the engine already ships (Log4j, commons-lang3, Rhino, XStream) are ignored: they must match the engine, not the newest version.

**A new OIE version:** add it to `<mirthVersion>` (see [Releasing](#releasing)) and to both matrices in `build.yml`.

## Trying it in OIE

1. `mvn clean package`.
2. Install `target/datatype-fhir-<version>.zip` on a **test** server (*Settings > Extensions*), or unzip it into `<OIE_HOME>/extensions/`, and restart the service.
3. Give the server at least 1 GB of heap (`-Xmx1g` in `conf/custom.vmoptions`).
4. Use the messages in `examples/`; the 27 build.fhir.org Patient examples are a quick regression set (25 valid against R4, 2 rejected for R6-only elements).

The server log shows HAPI's warnings and errors. *The FHIR engine is not available* means `lib/` is missing or incomplete, usually an extension that was copied without its `lib` folder.

## Common changes

### Supporting another FHIR version (R6)

R4B and R5 were added this way (1.5.0); a next version, once HAPI FHIR supports it, follows the same steps:

1. Add the version to `FhirSerializationProperties.FhirVersion` (saved channels keep R4) and to the error texts that list the versions (`FhirTools`, `HapiFhirEngine.context()`).
2. Add `hapi-fhir-structures-<version>` and `hapi-fhir-validation-resources-<version>` to `pom.xml`, with the exclusions `hapi-fhir-validation` has, and check the dependency tree for new libraries.
3. Map the version in `HapiFhirEngine.context()`.
4. Tell `LazySpecificationSupport.load` where HAPI keeps the specification of that version (the file list of HAPI's strategy for it), and add the version to `LazySpecificationTest`.
5. Add a test with an element or resource that only exists in the new version (see `FhirVersionTest`).
6. `FhirOperationOutcome` writes one structure for all versions; check that it is the same in the new version.
7. Add the option to `webadmin/web/plugin.js` and the README.

### Changing what goes into a message

Keep the pure-Java paths (`FhirXml`, `FhirJson`) faithful: they must not reorder, add or drop anything, because users rely on the transformer seeing the message as it came in. Changes in order or content belong in the HAPI paths of `encode()`.

## Releasing

1. **Branch.** Work on a branch and open a pull request; reference the issue (`Closes #n`).
2. **Version.** Set the new version in all four places:
   - `pom.xml` (`<version>`)
   - `src/main/resources/plugin.xml` (`<pluginVersion>`)
   - `oie.json` (`"version"`)
   - `webadmin/plugin.json` (`"version"`)
3. **Engine versions.** `<mirthVersion>` in `plugin.xml` lists every OIE version the extension may load on, comma-separated (now `4.6.0,4.7.0`). OIE only loads an extension whose list contains its **exact** version, so a new OIE release needs a new plugin release. `minEngineVersion` in `oie.json` is the lowest supported version for the catalog.
4. **Build and test.** The pull request's checks must be green (build and smoke test on every OIE version). Test what the smoke test does not cover in OIE: the zip is the `datatype-fhir` artifact of the pull request's build, or `mvn clean package`.
5. **Merge** the pull request.
6. **Release.** Either push a tag, and CI builds, smoke-tests and creates the release with the zip and a `.sha256` file and generated notes (edit the notes afterwards):

   ```bash
   git tag v1.8.0 origin/main && git push origin v1.8.0
   ```

   Or create the release by hand with the zip you tested and its SHA-256 in the notes. CI then builds the tag too, but `release.sh` leaves a release that already has the zip alone, because a new build is a different file with another checksum:

   ```bash
   sha256sum target/datatype-fhir-1.4.2.zip
   gh release create v1.4.2 target/datatype-fhir-1.4.2.zip --target main \
     --title "1.4.2: also accepts OIE 4.7.0" --notes-file notes.md
   ```

   Release notes describe what changed for the user, how to upgrade (replace the extension, restart; channel settings are kept), and the SHA-256.
7. **Catalog.** Publishing the release triggers `catalog-pr.yml` (a release created by CI calls it from `build.yml`, because a release made with `GITHUB_TOKEN` fires no event), which files a pull request to the [OIE Community Store catalog](https://github.com/gibson9583/oie-community-catalog) from the fork `<owner>/oie-community-catalog`, using `oie.json` at the tag. It needs the repository secret `CATALOG_TOKEN` (a classic PAT with `public_repo`); without it the job is skipped. Close earlier catalog pull requests of this plugin that are still open.
8. **Issues.** New GitHub issues get a Jira issue through `jira-issue.yml` (variables `JIRA_BASE_URL`, `JIRA_EMAIL`, `JIRA_PROJECT_KEY`, secret `JIRA_API_TOKEN`). Closing the GitHub issue does not close the Jira issue: set it to *Done* yourself.
9. **Documentation.** Update the README, `docs/`, and the [online course](https://eclipse-oie.moodiy.cloud/course/view.php?id=9) when behaviour changes.

## Conventions

- Every file in `src/main` starts with the MPL 2.0 header.
- Only JDK types cross the `FhirEngine` boundary; nothing outside `engine/` imports HAPI.
- Shared, server and client code stays at Java 11; only `engine/` may use Java 17.
- Error messages are written for the person running the channel: say what is wrong and what to do, for example *"FHIR XML must not contain a DOCTYPE (DTD) declaration."*
- Comments explain *why*, not *what*; keep them short.
- Every change comes with a test; run `mvn clean package` before you push.
