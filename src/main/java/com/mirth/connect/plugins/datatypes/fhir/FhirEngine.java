/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * https://mozilla.org/MPL/2.0/.
 */

package com.mirth.connect.plugins.datatypes.fhir;

import java.util.List;
import java.util.Map;

/**
 * What the data type needs from HAPI FHIR. Implemented in the isolated engine (see
 * {@link FhirEngineLoader}); only JDK types cross this boundary.
 */
public interface FhirEngine {

    /** Option keys; all values are strings. */
    String FHIR_VERSION = "fhirVersion";
    /** Files and folders with profiles: StructureDefinition/ValueSet/CodeSystem files and NPM packages (.tgz), separated by ';'. */
    String PROFILES = "profiles";
    /** Canonical URL of a profile every resource must conform to, in addition to its meta.profile. */
    String REQUIRED_PROFILE = "requiredProfile";
    /** Severity for codes from code systems the validator does not know: error, warning or information. */
    String UNKNOWN_CODE_SYSTEMS = "unknownCodeSystems";
    /** "true" or "false": whether extensions without a known definition are accepted. */
    String ANY_EXTENSIONS_ALLOWED = "anyExtensionsAllowed";
    /** Base URL of a FHIR terminology server for codes the validator cannot check itself, or empty. */
    String TERMINOLOGY_SERVER = "terminologyServer";

    /** Issue keys. */
    String SEVERITY = "severity";
    String LOCATION = "location";
    String LINE = "line";
    String COLUMN = "column";
    String MESSAGE = "message";
    String MESSAGE_ID = "messageId";

    /**
     * Validates a resource (JSON or XML). Returns the issues, each a map with severity (fatal, error,
     * warning or information), location, line, column, message and messageId.
     */
    List<Map<String, String>> validate(String resource, Map<String, String> options) throws Exception;

    /** FHIR XML (with namespace) to FHIR JSON. Fails on elements that are not in the specification. */
    String toJson(String xml, String fhirVersion, boolean pretty) throws Exception;

    /** FHIR JSON to FHIR XML in the order of the specification. Fails on properties that are not in the specification. */
    String toXml(String json, String fhirVersion, boolean pretty) throws Exception;

    /** FHIR XML (with namespace) written again in the order of the specification. Fails on elements that are not in the specification. */
    String reorderXml(String xml, String fhirVersion, boolean pretty) throws Exception;

    /** FHIR JSON written again in the order of the specification. Fails on properties that are not in the specification. */
    String reorderJson(String json, String fhirVersion, boolean pretty) throws Exception;

    /**
     * A resource (JSON or XML with namespace, returned in the same format) with a profile applied.
     * With {@code fixedValuesProfile}, the fixed and pattern values of that profile (outside slices)
     * are filled in where they are missing and their parent exists; present elements are never
     * changed. The profile is looked up in the Profile Packages of {@code options} and the
     * specification, through the validator of these options. With {@code declareProfile}, that URL
     * is added to meta.profile unless it is there already. Either may be empty.
     *
     * @throws IllegalStateException when the profile is not found or is for another resource type
     */
    default String applyProfile(String resource, String declareProfile, String fixedValuesProfile, Map<String, String> options, boolean pretty) throws Exception {
        throw new UnsupportedOperationException("applyProfile"); // added in 1.7.0; a default so other implementations still compile
    }

    /**
     * A skeleton resource of a profile, to use as a transformer template: its required elements
     * (min 1 or more), fixed and pattern values, and required slices, with a placeholder value
     * where the profile does not prescribe one, and the profile in meta.profile. The profile is
     * looked up as for {@link #applyProfile}.
     *
     * @throws IllegalStateException when the profile is not found
     */
    default String profileTemplate(String profile, Map<String, String> options, boolean xml, boolean pretty) throws Exception {
        throw new UnsupportedOperationException("profileTemplate"); // added in 1.7.0
    }

    /**
     * Builds the validator for these options ahead of the first message; loading the specification
     * takes a few seconds. Called when a channel is deployed: a validator built before is built
     * again when its profile files changed since (outside a deploy, they are compared at most once
     * a minute).
     */
    void warmUp(Map<String, String> options);

    /**
     * Drops the validators whose options are not in {@code inUse} and that were not used for
     * {@code idleMillis}, and the specification of a FHIR version once no validator needs it.
     */
    void retainValidators(List<Map<String, String>> inUse, long idleMillis);
}
