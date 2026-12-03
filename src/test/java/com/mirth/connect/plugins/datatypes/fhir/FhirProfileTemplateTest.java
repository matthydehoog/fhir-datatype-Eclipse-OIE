package com.mirth.connect.plugins.datatypes.fhir;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;

import org.junit.BeforeClass;
import org.junit.Test;

import com.mirth.connect.model.datatype.SerializerProperties;

/** Issue #24, item 3: a transformer template from a profile. */
public class FhirProfileTemplateTest {

    private static final String PROFILES = new File("src/test/resources/profiles").getAbsolutePath();
    private static final String TEMPLATE_PROFILE = "http://example.org/fhir/StructureDefinition/patient-template";
    private static final String FIXED_PROFILE = "http://example.org/fhir/StructureDefinition/patient-with-fixed-values";

    @BeforeClass
    public static void directEngine() {
        System.setProperty("fhir.engine.direct", "true");
    }

    private static String compact(String json) {
        return json.replaceAll("\\s+", "");
    }

    @Test
    public void requiredElementsSlicesAndExtensions() throws Exception {
        String t = compact(FhirTools.template(TEMPLATE_PROFILE, PROFILES));
        assertTrue(t, t.startsWith("{\"resourceType\":\"Patient\",\"meta\":{\"profile\":[\"" + TEMPLATE_PROFILE + "\"]}"));
        // required slice with its pattern and its required value; the optional slice is left out
        assertTrue(t, t.contains("\"identifier\":[{\"system\":\"http://fhir.nl/fhir/NamingSystem/bsn\",\"value\":\"value\"}]"));
        assertFalse(t, t.contains("http://example.org/local"));
        // required extension, filled from its own definition (a complex extension: its first sub-extension)
        assertTrue(t, t.contains("\"extension\":[{\"url\":\"http://hl7.org/fhir/StructureDefinition/patient-nationality\",\"extension\":[{\"url\":\"code\",\"valueCodeableConcept\""));
        // placeholders of the right type
        assertTrue(t, t.contains("\"name\":[{\"family\":\"family\"}]"));
        assertTrue(t, t.contains("\"gender\":\"male\"")); // first code of a required code list
        assertTrue(t, t.contains("\"birthDate\":\"2000-01-01\""));
        assertTrue(t, t.contains("\"deceasedBoolean\":true")); // choice with its only type
        // a required backbone element with its required parts, and the usual parts of their types
        assertTrue(t, t.contains("\"contact\":[{\"relationship\":[{\"coding\":[{\"system\":\"http://example.org/system\",\"code\":\"code\"}]}],"
                + "\"telecom\":[{\"system\":\"phone\",\"value\":\"value\"}]}]"));
        // nothing that is optional in the profile
        assertFalse(t, t.contains("address"));
        assertFalse(t, t.contains("\"text\""));
    }

    @Test
    public void fixedAndPatternValuesAndValidAgainstTheProfile() throws Exception {
        String t = FhirTools.template(FIXED_PROFILE, PROFILES);
        String c = compact(t);
        assertEquals("{\"resourceType\":\"Patient\",\"meta\":{\"profile\":[\"" + FIXED_PROFILE + "\"]},"
                + "\"identifier\":[{\"use\":\"official\",\"system\":\"http://example.org/fhir/NamingSystem/mrn\",\"value\":\"value\"}],"
                + "\"maritalStatus\":{\"coding\":[{\"system\":\"http://terminology.hl7.org/CodeSystem/v3-NullFlavor\",\"code\":\"UNK\"}]}}", c);
        FhirValidation validation = FhirTools.validate(t, "", PROFILES);
        assertTrue(validation.summary(), validation.isValid());
    }

    @Test
    public void xml() throws Exception {
        String t = compact(FhirTools.template(FIXED_PROFILE, PROFILES, "R4", "xml"));
        assertTrue(t, t.startsWith("<Patientxmlns=\"http://hl7.org/fhir\"><meta><profilevalue=\"" + FIXED_PROFILE + "\"/></meta>"));
        assertTrue(t, t.contains("<identifier><usevalue=\"official\"/><systemvalue=\"http://example.org/fhir/NamingSystem/mrn\"/><valuevalue=\"value\"/></identifier>"));
    }

    @Test
    public void aProfileOfTheSpecificationInR4AndR5() throws Exception {
        for (String version : new String[] { "R4", "R5" }) {
            String t = compact(FhirTools.template("http://hl7.org/fhir/StructureDefinition/bodyweight", "", version));
            assertTrue(version + t, t.startsWith("{\"resourceType\":\"Observation\""));
            assertTrue(version + t, t.contains("\"code\":\"vital-signs\"")); // required category slice
            assertTrue(version + t, t.contains("\"system\":\"http://loinc.org\",\"code\":\"29463-7\"")); // required code slice
            assertTrue(version + t, t.contains("\"status\":\"registered\""));
            assertTrue(version + t, t.contains("\"effectiveDateTime\":\"2000-01-01T00:00:00+00:00\""));
        }
    }

    @Test
    public void theTemplateWorksAsTransformerTemplate() throws Exception {
        // With Strip Namespaces, as the Administrator turns a template into the message tree. The
        // Administrator does not validate; the placeholders (a BSN "value") would not pass.
        FhirSerializationProperties p = new FhirSerializationProperties();
        p.setValidateInbound(false);
        FhirSerializer s = new FhirSerializer(new SerializerProperties(p, null, null));
        String xml = s.toXML(FhirTools.template(TEMPLATE_PROFILE, PROFILES));
        assertTrue(xml, xml.startsWith("<Patient>"));
        assertTrue(xml, xml.contains("<system value=\"http://fhir.nl/fhir/NamingSystem/bsn\"/>"));
    }

    @Test
    public void anUnknownProfileIsAClearError() throws Exception {
        try {
            FhirTools.template("http://example.org/fhir/StructureDefinition/does-not-exist", PROFILES);
            fail("expected an error");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("does-not-exist was not found"));
        }
    }

    @Test
    public void anUnknownFormatIsAClearError() throws Exception {
        try {
            FhirTools.template(FIXED_PROFILE, PROFILES, "R4", "yaml");
            fail("expected an error");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Use json or xml"));
        }
    }

    @Test
    public void theWebAdministratorBuildsTheMessageTreeWithoutValidating() throws Exception {
        // Validate Inbound is on and the channel does not load the profile: a real message is
        // rejected, but the web administrator's message tree (through Web Support) gets the XML.
        FhirSerializer s = new FhirSerializer(new SerializerProperties(new FhirSerializationProperties(), null, null));
        String template = FhirTools.template(TEMPLATE_PROFILE, PROFILES);
        try {
            s.toXML(template);
            fail("expected the template to be rejected as a message");
        } catch (com.mirth.connect.donkey.model.message.MessageSerializerException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("The FHIR message is invalid"));
        }
        String xml = org.openintegrationengine.plugins.websupport.WebSupportCaller.toXML(s, template);
        assertTrue(xml, xml.startsWith("<Patient>"));
    }
}
