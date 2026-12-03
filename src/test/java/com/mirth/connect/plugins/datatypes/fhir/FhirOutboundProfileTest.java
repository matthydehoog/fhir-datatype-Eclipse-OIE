package com.mirth.connect.plugins.datatypes.fhir;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.BeforeClass;
import org.junit.Test;

import com.mirth.connect.donkey.model.message.MessageSerializerException;
import com.mirth.connect.model.datatype.SerializerProperties;
import com.mirth.connect.plugins.datatypes.fhir.FhirSerializationProperties.OutputFormat;

/** Issue #24: Declare Profile and Fill In Fixed Values on outbound messages. */
public class FhirOutboundProfileTest {

    private static final String PROFILE = "http://example.org/fhir/StructureDefinition/patient-with-fixed-values";
    private static final String MRN = "http://example.org/fhir/NamingSystem/mrn";

    @BeforeClass
    public static void directEngine() {
        System.setProperty("fhir.engine.direct", "true");
    }

    private static FhirSerializationProperties properties(boolean fill) {
        FhirSerializationProperties p = new FhirSerializationProperties();
        p.setProfiles(new File("src/test/resources/profiles").getAbsolutePath());
        p.setDeclareProfile(PROFILE);
        p.setFillFixedValues(fill);
        p.setPrettyPrint(false);
        return p;
    }

    private static FhirSerializer serializer(FhirSerializationProperties p) {
        return new FhirSerializer(new SerializerProperties(p, null, null));
    }

    private static int count(String text, String part) {
        Matcher m = Pattern.compile(Pattern.quote(part)).matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    @Test
    public void declaresTheProfileOnceAndPassesOutboundValidation() throws Exception {
        FhirSerializationProperties p = properties(true);
        p.setValidateOutbound(true);
        String out = serializer(p).fromJSON("{\"resourceType\":\"Patient\",\"identifier\":[{\"value\":\"123\"}]}");
        assertEquals(out, 1, count(out, PROFILE));
        assertTrue(out, out.contains("\"meta\":{\"profile\":[\"" + PROFILE + "\"]}"));
        assertTrue(out, out.contains("\"identifier\":[{\"use\":\"official\",\"system\":\"" + MRN + "\",\"value\":\"123\"}]"));
        assertTrue(out, out.contains("\"maritalStatus\":{\"coding\":[{\"system\":\"http://terminology.hl7.org/CodeSystem/v3-NullFlavor\",\"code\":\"UNK\"}]}"));
    }

    @Test
    public void aProfileAlreadyInMetaIsNotAddedTwice() throws Exception {
        String in = "{\"resourceType\":\"Patient\",\"meta\":{\"profile\":[\"http://example.org/other\",\"" + PROFILE + "\"]},\"active\":true}";
        String out = serializer(properties(false)).fromJSON(in);
        assertEquals(out, 1, count(out, PROFILE));
        assertTrue(out, out.contains("\"profile\":[\"http://example.org/other\",\"" + PROFILE + "\"]"));
    }

    @Test
    public void declareProfileAloneChangesNothingElse() throws Exception {
        String out = serializer(properties(false)).fromJSON("{\"resourceType\":\"Patient\",\"identifier\":[{\"value\":\"123\"}]}");
        assertEquals("{\"resourceType\":\"Patient\",\"meta\":{\"profile\":[\"" + PROFILE + "\"]},\"identifier\":[{\"value\":\"123\"}]}", out);
    }

    @Test
    public void neverOverwritesWhatTheTransformerSet() throws Exception {
        String in = "{\"resourceType\":\"Patient\",\"identifier\":[{\"system\":\"http://example.org/other\",\"value\":\"1\"},{\"value\":\"2\"}],"
                + "\"maritalStatus\":{\"text\":\"married\"}}";
        String out = serializer(properties(true)).fromJSON(in);
        assertTrue(out, out.contains("{\"use\":\"official\",\"system\":\"http://example.org/other\",\"value\":\"1\"}"));
        assertTrue(out, out.contains("{\"use\":\"official\",\"system\":\"" + MRN + "\",\"value\":\"2\"}"));
        assertTrue(out, out.contains("\"maritalStatus\":{\"text\":\"married\"}"));
    }

    @Test
    public void createsNoParentsAndSkipsSlices() throws Exception {
        String in = "{\"resourceType\":\"Patient\",\"telecom\":[{\"value\":\"0612345678\"}]}";
        String out = serializer(properties(true)).fromJSON(in);
        assertFalse(out, out.contains("identifier"));
        assertTrue(out, out.contains("\"telecom\":[{\"value\":\"0612345678\"}]"));
    }

    @Test
    public void fillsXmlFromTheTransformerAndWritesXml() throws Exception {
        FhirSerializationProperties p = properties(true);
        p.setOutputFormat(OutputFormat.XML);
        p.setValidateOutbound(true);
        // As the transformer leaves it with Strip Namespaces: no namespace, elements appended in any order.
        String out = serializer(p).fromXML("<Patient><identifier><value value=\"123\"/></identifier></Patient>");
        assertTrue(out, out.startsWith("<Patient xmlns=\"http://hl7.org/fhir\"><meta><profile value=\"" + PROFILE + "\"/></meta>"));
        assertTrue(out, out.contains("<identifier><use value=\"official\"/><system value=\"" + MRN + "\"/><value value=\"123\"/></identifier>"));
        assertEquals(out, 1, count(out, PROFILE));
    }

    @Test
    public void xmlInJsonOut() throws Exception {
        String out = serializer(properties(true)).fromXML("<Patient><identifier><value value=\"123\"/></identifier></Patient>");
        assertTrue(out, out.contains("\"system\":\"" + MRN + "\""));
        assertTrue(out, out.contains("\"profile\":[\"" + PROFILE + "\"]"));
    }

    @Test
    public void withoutATransformerToo() throws Exception {
        FhirSerializationProperties inbound = new FhirSerializationProperties();
        inbound.setValidateInbound(false);
        String out = serializer(inbound).transformWithoutSerializing("{\"resourceType\":\"Patient\",\"identifier\":[{\"value\":\"9\"}]}",
                serializer(properties(true)));
        assertTrue(out, out.contains("\"system\":\"" + MRN + "\""));
        assertTrue(out, out.contains(PROFILE));
    }

    @Test
    public void fillsFromTheRequiredProfileWhenNothingIsDeclared() throws Exception {
        FhirSerializationProperties p = properties(true);
        p.setDeclareProfile("");
        p.setRequiredProfile(PROFILE);
        String out = serializer(p).fromJSON("{\"resourceType\":\"Patient\",\"identifier\":[{\"value\":\"123\"}]}");
        assertTrue(out, out.contains("\"system\":\"" + MRN + "\""));
        assertFalse(out, out.contains("meta"));
    }

    @Test
    public void anUnknownProfileIsAClearError() throws Exception {
        FhirSerializationProperties p = properties(true);
        p.setDeclareProfile("http://example.org/fhir/StructureDefinition/does-not-exist");
        try {
            serializer(p).fromJSON("{\"resourceType\":\"Patient\"}");
            fail("expected an error");
        } catch (MessageSerializerException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("Cannot apply the profile"));
            assertTrue(e.getMessage(), e.getMessage().contains("does-not-exist was not found"));
        }
    }

    @Test
    public void aProfileForAnotherTypeIsAClearError() throws Exception {
        try {
            serializer(properties(true)).fromJSON("{\"resourceType\":\"Observation\",\"status\":\"final\",\"code\":{\"text\":\"x\"}}");
            fail("expected an error");
        } catch (MessageSerializerException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("is for Patient resources, but the message is a Observation"));
        }
    }

    @Test
    public void fillsFixedValuesOfASpecificationProfileWithoutPackages() throws Exception {
        // A profile from the specification itself, which comes with a snapshot: vital signs fix
        // Observation.category's coding system via a slice only, so nothing outside slices is filled.
        FhirSerializationProperties p = new FhirSerializationProperties();
        p.setDeclareProfile("http://hl7.org/fhir/StructureDefinition/bodyweight");
        p.setFillFixedValues(true);
        p.setPrettyPrint(false);
        String out = serializer(p).fromJSON("{\"resourceType\":\"Observation\",\"status\":\"final\",\"code\":{\"text\":\"weight\"}}");
        assertTrue(out, out.contains("\"profile\":[\"http://hl7.org/fhir/StructureDefinition/bodyweight\"]"));
    }

    @Test
    public void savedChannelsWithoutTheNewPropertiesDoNothing() {
        FhirSerializationProperties p = new FhirSerializationProperties();
        p.setDeclareProfile(null);
        assertFalse(p.appliesProfile());
        assertEquals("", p.getFixedValuesProfile());
        p.setFillFixedValues(true);
        assertFalse("nothing to fill from", p.appliesProfile());
    }
}
