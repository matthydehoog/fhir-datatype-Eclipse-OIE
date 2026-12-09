/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * https://mozilla.org/MPL/2.0/.
 */

package com.mirth.connect.plugins.datatypes.fhir.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.mirth.connect.plugins.datatypes.fhir.FhirEngine;
import com.mirth.connect.plugins.datatypes.fhir.FhirSerializationProperties;

/** Profile files that change while the server runs are read again (issue #4). */
public class HapiFhirEngineProfileReloadTest {

    private static final String URL = "http://example.org/fhir/StructureDefinition/reloaded-patient";

    /** Has a gender, no birth date. */
    private static final String PATIENT = "{\"resourceType\":\"Patient\",\"gender\":\"male\"}";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /** A profile on Patient with one required element. */
    private static String profile(String requiredElement) {
        return "{\"resourceType\":\"StructureDefinition\",\"id\":\"reloaded-patient\",\"url\":\"" + URL + "\",\"name\":\"ReloadedPatient\","
                + "\"status\":\"active\",\"fhirVersion\":\"4.0.1\",\"kind\":\"resource\",\"abstract\":false,\"type\":\"Patient\","
                + "\"baseDefinition\":\"http://hl7.org/fhir/StructureDefinition/Patient\",\"derivation\":\"constraint\","
                + "\"differential\":{\"element\":[{\"id\":\"Patient\",\"path\":\"Patient\"},"
                + "{\"id\":\"Patient." + requiredElement + "\",\"path\":\"Patient." + requiredElement + "\",\"min\":1}]}}";
    }

    /** Writes the file with a modification time that differs from the previous one, whatever the file system's resolution. */
    private static void write(File file, String content) throws Exception {
        long previous = file.exists() ? file.lastModified() : 0;
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        file.setLastModified(Math.max(System.currentTimeMillis(), previous + 2000));
    }

    private Map<String, String> options(File profiles) {
        FhirSerializationProperties p = new FhirSerializationProperties();
        p.setProfiles(profiles.getAbsolutePath());
        p.setRequiredProfile(URL);
        return p.engineOptions();
    }

    private static boolean hasErrors(List<Map<String, String>> issues) {
        return issues.stream().anyMatch(i -> "error".equals(i.get(FhirEngine.SEVERITY)) || "fatal".equals(i.get(FhirEngine.SEVERITY)));
    }

    @Test
    public void aDeployReadsReplacedProfilesAgain() throws Exception {
        File dir = folder.newFolder("profiles");
        File file = new File(dir, "patient.json");
        write(file, profile("birthDate"));
        Map<String, String> options = options(dir);

        HapiFhirEngine engine = new HapiFhirEngine();
        assertTrue("birthDate is required", hasErrors(engine.validate(PATIENT, options)));

        // Replaced on disk: within the check interval the cached validator is used.
        write(file, profile("gender"));
        assertTrue(hasErrors(engine.validate(PATIENT, options)));

        // Redeploying the channel (the serializer warms up its validator) picks up the new profile.
        engine.warmUp(options);
        assertEquals(List.of(), engine.validate(PATIENT, options).stream().filter(i -> !"information".equals(i.get(FhirEngine.SEVERITY))).toList());
        assertEquals("still one validator for these options", 1, engine.validatorKeys().size());
    }

    @Test
    public void runningChannelsSeeChangesAfterTheCheckInterval() throws Exception {
        File dir = folder.newFolder("profiles");
        File file = new File(dir, "patient.json");
        write(file, profile("gender"));
        Map<String, String> options = options(dir);

        HapiFhirEngine engine = new HapiFhirEngine();
        engine.profileCheckMillis = 0;
        assertTrue(!hasErrors(engine.validate(PATIENT, options)));

        write(file, profile("birthDate"));
        assertTrue("checked again without a deploy", hasErrors(engine.validate(PATIENT, options)));
    }

    @Test
    public void profileFilesChangeWithAddedRemovedAndReplacedFiles() throws Exception {
        File dir = folder.newFolder("profiles");
        File a = new File(dir, "a.json");
        write(a, profile("gender"));
        String before = HapiFhirEngine.profileFiles(dir.getAbsolutePath());
        assertEquals(before, HapiFhirEngine.profileFiles(dir.getAbsolutePath()));

        write(a, profile("birthDate"));
        String replaced = HapiFhirEngine.profileFiles(dir.getAbsolutePath());
        assertNotEquals(before, replaced);

        File b = new File(dir, "sub/b.json");
        b.getParentFile().mkdirs();
        write(b, profile("gender"));
        String added = HapiFhirEngine.profileFiles(dir.getAbsolutePath());
        assertNotEquals(replaced, added);

        Files.delete(b.toPath());
        assertEquals(replaced, HapiFhirEngine.profileFiles(dir.getAbsolutePath()));

        // Other files in the folder are not read, so they do not count.
        write(new File(dir, "readme.txt"), "notes");
        assertEquals(replaced, HapiFhirEngine.profileFiles(dir.getAbsolutePath()));

        // A path that does not exist (yet) does not throw; the validator build reports it.
        String missing = new File(dir, "nope").getAbsolutePath();
        assertTrue(HapiFhirEngine.profileFiles(missing).startsWith("missing "));
        assertEquals("", HapiFhirEngine.profileFiles(""));
    }

    @Test
    public void theValidatorOfAnUndeployedProfileSetIsReleased() throws Exception {
        File dir = folder.newFolder("profiles");
        write(new File(dir, "patient.json"), profile("gender"));
        Map<String, String> withProfiles = options(dir);
        Map<String, String> plain = new FhirSerializationProperties().engineOptions();

        HapiFhirEngine engine = new HapiFhirEngine();
        engine.validate(PATIENT, withProfiles);
        engine.validate(PATIENT, plain);
        assertEquals(2, engine.validatorKeys().size());

        // After an undeploy only the channel without profiles is still deployed.
        engine.retainValidators(List.of(plain), 0);
        assertEquals(Set.of(HapiFhirEngine.key(plain)), engine.validatorKeys());
    }
}
